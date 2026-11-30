package org.linlinjava.litemall.goods.application.search;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import org.linlinjava.litemall.goods.application.search.CatalogKeywordCandidateSource.Candidate;
import org.linlinjava.litemall.goods.application.search.CatalogKeywordCandidateSource.Kind;
import org.linlinjava.litemall.goods.application.search.KeywordFitChecker.Fit;
import org.linlinjava.litemall.goods.application.search.KeywordFitChecker.Verdict;
import org.linlinjava.litemall.db.dao.LitemallSearchStatMapper;
import org.linlinjava.litemall.db.domain.LitemallKeyword;
import org.linlinjava.litemall.db.service.LitemallKeywordService;
import org.linlinjava.litemall.goods.infrastructure.configuration.LitemallSearchStatsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Refresh of the storefront hot keywords in the curated {@code litemall_keyword} table (the
 * {@code /srv/search/index} source). Three passes, run nightly after the search-stat rollup
 * and on demand from the admin insight endpoint:
 * <ol>
 *   <li><b>Demand</b> (Wave 22): the top-N queries by searches over the trending window. A
 *       matching existing row is only marked hot; a missing one is added in the
 *       {@link #AUTO_SORT_ORDER} band; stale rows of that band leave the hot set.</li>
 *   <li><b>Catalogue</b>: terms from what the store sells
 *       ({@link CatalogKeywordCandidateSource}), ranked by how many on-sale products stand behind them,
 *       written in the {@link #CATALOG_SORT_ORDER} band. This is the supply that works with
 *       no search traffic at all.</li>
 *   <li><b>Fit guard</b>: every hot row of ANY origin — admin-curated ones included — is run
 *       against the index and un-hotted, with the reason reported, when it no longer returns
 *       a real result page.</li>
 * </ol>
 * The table has no origin column; {@code sort_order} carries origin by convention (admin 100,
 * demand 999, catalogue 1000 — increasing band, decreasing trust, and the served order stays
 * honest). Decay is band-isolated: the demand pass never un-hots a catalogue row and vice
 * versa. Nothing is ever deleted, and an unreachable index changes nothing.
 */
@Service
public class SearchTrendingService {

    private static final Logger log = LoggerFactory.getLogger(SearchTrendingService.class);

    /** Origin band of demand-derived rows. */
    public static final int AUTO_SORT_ORDER = 999;

    /** Origin band of catalogue-derived rows. */
    public static final int CATALOG_SORT_ORDER = 1000;

    /** How many existing keyword rows the refresh scans (well above any curated set's size). */
    private static final int EXISTING_SCAN_LIMIT = 1000;

    /** Ranking headroom: fetch extra rows so the filters still fill top-N. */
    private static final int RANKING_HEADROOM = 5;

    private final LitemallSearchStatMapper statMapper;
    private final LitemallKeywordService keywordService;
    private final LitemallSearchStatsProperties properties;
    private final CatalogKeywordCandidateSource candidateSource;
    private final KeywordFitChecker fitChecker;

    /** One refresh at a time — the nightly run and an admin's button must not interleave writes. */
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Instant startedAt;
    private volatile Instant lastFinishedAt;
    private volatile Map<String, Object> lastSummary;

    /** Runs the admin-triggered refresh off the request thread. Replaced in tests. */
    Executor backgroundExecutor = task -> {
        Thread thread = new Thread(task, "trending-refresh");
        thread.setDaemon(true);
        thread.start();
    };

    public SearchTrendingService(LitemallSearchStatMapper statMapper,
                                 LitemallKeywordService keywordService,
                                 LitemallSearchStatsProperties properties,
                                 CatalogKeywordCandidateSource candidateSource,
                                 KeywordFitChecker fitChecker) {
        this.statMapper = statMapper;
        this.keywordService = keywordService;
        this.properties = properties;
        this.candidateSource = candidateSource;
        this.fitChecker = fitChecker;
    }

    /** One refresh's working state: the table as read, plus what this run has changed so far. */
    private final class Run {
        final List<LitemallKeyword> existing;
        final Map<String, LitemallKeyword> byText = new HashMap<>();
        final Set<Integer> hotIds = new LinkedHashSet<>();
        final Map<String, Fit> fits = new HashMap<>();
        int rejectedQuality;
        int addedRows;

        Run(List<LitemallKeyword> existing) {
            this.existing = existing;
            for (LitemallKeyword row : existing) {
                String text = SearchStatRollupTask.normalizeKeyword(row.getKeyword());
                // First row wins per normalized text — duplicates resolve stably.
                if (text != null) {
                    byText.putIfAbsent(text, row);
                }
                if (Boolean.TRUE.equals(row.getIsHot()) && row.getId() != null) {
                    hotIds.add(row.getId());
                }
            }
        }

        Fit fit(String text) {
            return fits.computeIfAbsent(text, fitChecker::check);
        }

        boolean isHot(LitemallKeyword row) {
            return row.getId() != null && hotIds.contains(row.getId());
        }

        void setHot(LitemallKeyword row, boolean hot) {
            LitemallKeyword patch = new LitemallKeyword();
            patch.setId(row.getId());
            patch.setIsHot(hot);
            keywordService.updateById(patch);
            if (hot) {
                hotIds.add(row.getId());
            } else {
                hotIds.remove(row.getId());
            }
        }

        void add(String text, int band) {
            LitemallKeyword auto = new LitemallKeyword();
            auto.setKeyword(text);
            auto.setUrl("");
            auto.setIsHot(true);
            auto.setIsDefault(false);
            auto.setSortOrder(band);
            keywordService.add(auto);
            addedRows++;
            // Visible to the later passes of this run (text match only — it has no id yet).
            byText.putIfAbsent(text, auto);
        }
    }

    /**
     * Recompute the hot set and return its summary. Exclusive: a call made while another
     * refresh is running changes nothing and says so ({@code skipped}). Kill-switch and a dead
     * index refuse honestly.
     */
    public Map<String, Object> refresh() {
        if (!running.compareAndSet(false, true)) {
            Map<String, Object> skipped = new LinkedHashMap<>();
            skipped.put("enabled", properties.isEnabled());
            skipped.put("skipped", "a refresh is already running");
            return skipped;
        }
        startedAt = Instant.now();
        try {
            Map<String, Object> summary = doRefresh();
            lastSummary = summary;
            lastFinishedAt = Instant.now();
            return summary;
        } finally {
            running.set(false);
        }
    }

    /**
     * Start a refresh without waiting for it. The refresh reads every on-sale title and runs
     * a few hundred searches — minutes on the live catalogue, longer than the edge allows one
     * request (the admin button answered 524 on 2026-11-30 while the refresh itself finished).
     * Returns at once with a {@code message}; the outcome is readable through {@link #lastRun()}.
     */
    public Map<String, Object> refreshInBackground() {
        Map<String, Object> answer = new LinkedHashMap<>();
        if (!properties.isEnabled()) {
            answer.put("started", false);
            answer.put("message", "Search stats are switched off (LITEMALL_SEARCHSTATS_ENABLED=false); hot keywords were not touched.");
            return answer;
        }
        if (running.get()) {
            answer.put("started", false);
            answer.put("message", "A refresh is already running (started " + clock(startedAt)
                    + " UTC). It takes a few minutes. " + lastRunSentence());
            return answer;
        }
        String before = lastRunSentence();
        backgroundExecutor.execute(() -> {
            try {
                refresh();
            } catch (RuntimeException e) {
                log.warn("search-stats trending: background refresh failed", e);
                Map<String, Object> failed = new LinkedHashMap<>();
                failed.put("enabled", true);
                failed.put("error", e.toString());
                lastSummary = failed;
                lastFinishedAt = Instant.now();
            }
        });
        answer.put("started", true);
        answer.put("message", "Refresh started. It takes a few minutes; the storefront's trending keywords update when it finishes. "
                + before);
        return answer;
    }

    /** {running, startedAt?, finishedAt?, summary?} of the most recent refresh since this service started. */
    public Map<String, Object> lastRun() {
        Map<String, Object> out = new LinkedHashMap<>();
        boolean isRunning = running.get();
        out.put("running", isRunning);
        if (isRunning && startedAt != null) {
            out.put("startedAt", startedAt.toString());
        }
        out.put("finishedAt", lastFinishedAt == null ? null : lastFinishedAt.toString());
        out.put("summary", lastSummary);
        return out;
    }

    private String lastRunSentence() {
        Map<String, Object> summary = lastSummary;
        if (summary == null || lastFinishedAt == null) {
            return "No refresh has finished since the service last started.";
        }
        Object catalog = summary.get("catalog");
        Object catalogTop = catalog instanceof Map<?, ?> map ? map.get("top") : null;
        return "Last finished " + clock(lastFinishedAt) + " UTC: from searches " + summary.get("top")
                + ", from the catalogue " + catalogTop + ", removed as thin " + thinKeywords(summary) + ".";
    }

    private static List<Object> thinKeywords(Map<String, Object> summary) {
        List<Object> out = new ArrayList<>();
        if (summary.get("unhottedThin") instanceof List<?> rows) {
            for (Object row : rows) {
                if (row instanceof Map<?, ?> map) {
                    out.add(map.get("keyword"));
                }
            }
        }
        return out;
    }

    private static String clock(Instant instant) {
        return instant == null ? "?" : instant.truncatedTo(ChronoUnit.SECONDS).toString().replace("T", " ").replace("Z", "");
    }

    private Map<String, Object> doRefresh() {
        Map<String, Object> summary = new LinkedHashMap<>();
        if (!properties.isEnabled()) {
            log.info("search-stats trending: disabled by kill-switch — hot keywords untouched");
            summary.put("enabled", false);
            return summary;
        }
        summary.put("enabled", true);
        if (!fitChecker.indexHealthy()) {
            log.warn("search-stats trending: search index unreachable or empty — hot keywords untouched");
            summary.put("indexAvailable", false);
            return summary;
        }
        summary.put("indexAvailable", true);

        List<LitemallKeyword> existing =
                keywordService.querySelective(null, null, 1, EXISTING_SCAN_LIMIT, "id", "asc");
        Run run = new Run(existing == null ? List.of() : existing);

        Set<String> demandTop = demandPass(run, summary);
        Set<String> catalogTop = catalogPass(run, demandTop, summary);
        summary.put("rejectedQuality", run.rejectedQuality);
        summary.put("unhottedThin", fitGuard(run));
        // Rows added this run have no id yet, so they are counted separately.
        int served = run.hotIds.size() + run.addedRows;
        summary.put("served", served);
        log.info("search-stats trending: demand top {}, catalogue top {}, {} hot rows served",
                demandTop, catalogTop, served);
        return summary;
    }

    // ---- demand ---------------------------------------------------------------------------------

    private Set<String> demandPass(Run run, Map<String, Object> summary) {
        LocalDate to = LocalDate.now();
        LocalDate from = to.minusDays(Math.max(0, properties.getTrendingWindowDays() - 1));
        Set<String> unknown = new LinkedHashSet<>();
        int[] skippedThin = new int[1];
        Set<String> top = topDemand(run, from, to, unknown, skippedThin);
        int[] counts = promote(run, top, AUTO_SORT_ORDER);
        int unhotted = decay(run, AUTO_SORT_ORDER, top, unknown);
        summary.put("from", from.toString());
        summary.put("to", to.toString());
        summary.put("top", new ArrayList<>(top));
        summary.put("added", counts[0]);
        summary.put("markedHot", counts[1]);
        summary.put("alreadyHot", counts[2]);
        summary.put("unhotted", unhotted);
        summary.put("skippedThin", skippedThin[0]);
        return top;
    }

    /**
     * Top-N normalized demand queries: enough searches, not predominantly zero-result, a
     * plausible shopping phrase, and a real result page on the index today.
     */
    private Set<String> topDemand(Run run, LocalDate from, LocalDate to, Set<String> unknown, int[] skippedThin) {
        int top = Math.max(0, properties.getTrendingTop());
        Set<String> keywords = new LinkedHashSet<>();
        if (top == 0) {
            return keywords;
        }
        List<Map<String, Object>> rows = statMapper.selectRange(from, to, top * RANKING_HEADROOM);
        for (Map<String, Object> row : rows == null ? List.<Map<String, Object>>of() : rows) {
            if (keywords.size() >= top) {
                break;
            }
            String keyword = SearchStatRollupTask.normalizeKeyword(row.get("keyword"));
            long searches = asLong(row.get("searches"));
            long zeroResults = asLong(row.get("zeroResults"));
            if (keyword == null || searches < properties.getTrendingMinSearches()) {
                continue;
            }
            // A query whose results are mostly empty must not become a storefront hot link.
            if (zeroResults * 2 >= searches) {
                continue;
            }
            if (!KeywordQualityFilter.acceptable(keyword)) {
                run.rejectedQuality++;
                continue;
            }
            Fit fit = run.fit(keyword);
            if (fit.verdict() == Verdict.UNKNOWN) {
                unknown.add(keyword);
                continue;
            }
            if (!fit.isFit()) {
                skippedThin[0]++;
                continue;
            }
            keywords.add(keyword);
        }
        return keywords;
    }

    // ---- catalogue ------------------------------------------------------------------------------

    private Set<String> catalogPass(Run run, Set<String> demandTop, Map<String, Object> summary) {
        Map<String, Object> catalog = new LinkedHashMap<>();
        summary.put("catalog", catalog);
        Set<String> selected = new LinkedHashSet<>();
        if (!properties.isCatalogEnabled()) {
            // Existing catalogue rows stay as they are; the fit guard still judges them.
            catalog.put("enabled", false);
            return selected;
        }
        catalog.put("enabled", true);
        List<Candidate> candidates;
        try {
            candidates = candidateSource.candidates();
        } catch (Exception e) {
            log.warn("search-stats trending: catalogue candidates unavailable — catalogue rows untouched", e);
            catalog.put("error", e.toString());
            return selected;
        }
        if (candidates == null) {
            candidates = List.of();
        }
        Set<String> unknown = new LinkedHashSet<>();
        List<Candidate> fitting = new ArrayList<>();
        int thin = 0;
        for (Candidate raw : candidates) {
            String text = SearchStatRollupTask.normalizeKeyword(raw.text());
            if (text == null) {
                continue;
            }
            if (!KeywordQualityFilter.acceptable(text)) {
                run.rejectedQuality++;
                continue;
            }
            Fit fit = run.fit(text);
            if (fit.verdict() == Verdict.UNKNOWN) {
                unknown.add(text);
            } else if (fit.isFit()) {
                fitting.add(new Candidate(text, raw.supply(), raw.kind()));
            } else {
                thin++;
            }
        }
        // A category name or a phrase is a better chip than a bare title word ("string lights"
        // over "lights"), so those rank first; within each group the term with more on-sale
        // products behind it wins. The index is the GATE (fit), never the ranking signal.
        fitting.sort(Comparator
                .<Candidate>comparingInt(c -> c.kind() == Kind.WORD ? 1 : 0)
                .thenComparingLong(c -> -c.supply()));
        int top = Math.max(0, properties.getCatalogTop());
        // Category names repeat the navigation; they may fill at most half of the chips.
        int categoryCap = (top + 1) / 2;
        int categories = 0;
        List<String> taken = new ArrayList<>(demandTop);
        for (Candidate candidate : fitting) {
            if (selected.size() >= top) {
                break;
            }
            if (candidate.kind() == Kind.CATEGORY && categories >= categoryCap) {
                continue;
            }
            // One chip per idea: "storage box" after "storage bag", or "garden" after "garden
            // tools", adds nothing — and a term demand already promoted is not repeated.
            if (taken.stream().anyMatch(other -> overlaps(candidate.text(), other))) {
                continue;
            }
            selected.add(candidate.text());
            taken.add(candidate.text());
            if (candidate.kind() == Kind.CATEGORY) {
                categories++;
            }
        }
        int[] counts = promote(run, selected, CATALOG_SORT_ORDER);
        int unhotted = decay(run, CATALOG_SORT_ORDER, selected, unknown);
        catalog.put("candidates", candidates.size());
        catalog.put("fit", fitting.size());
        catalog.put("thin", thin);
        catalog.put("unknown", unknown.size());
        catalog.put("top", new ArrayList<>(selected));
        catalog.put("added", counts[0]);
        catalog.put("markedHot", counts[1]);
        catalog.put("alreadyHot", counts[2]);
        catalog.put("unhotted", unhotted);
        return selected;
    }

    // ---- fit guard ------------------------------------------------------------------------------

    /**
     * Every keyword still hot after both passes must return a real result page, whoever wrote
     * it. A thin row is un-hotted and REPORTED (never deleted, text and band untouched), so an
     * administrator can see why a curated keyword left the storefront. Unknown fit ⇒ untouched.
     */
    private List<Map<String, Object>> fitGuard(Run run) {
        List<Map<String, Object>> unhottedThin = new ArrayList<>();
        for (LitemallKeyword row : run.existing) {
            if (!run.isHot(row)) {
                continue;
            }
            String text = SearchStatRollupTask.normalizeKeyword(row.getKeyword());
            if (text == null) {
                continue;
            }
            Fit fit = run.fit(text);
            if (fit.verdict() != Verdict.THIN) {
                continue;
            }
            run.setHot(row, false);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", row.getId());
            entry.put("keyword", row.getKeyword());
            entry.put("total", fit.total());
            entry.put("relaxed", fit.relaxed());
            unhottedThin.add(entry);
            log.warn("search-stats trending: hot keyword #{} '{}' un-hotted — it no longer returns a real result page "
                    + "(total {}, relaxed {})", row.getId(), row.getKeyword(), fit.total(), fit.relaxed());
        }
        return unhottedThin;
    }

    // ---- shared ---------------------------------------------------------------------------------

    /** Marks the chosen terms hot. An existing row keeps its text, url and band. → {added, markedHot, alreadyHot}. */
    private int[] promote(Run run, Set<String> chosen, int band) {
        int[] counts = new int[3];
        for (String keyword : chosen) {
            LitemallKeyword row = run.byText.get(keyword);
            if (row == null) {
                run.add(keyword, band);
                counts[0]++;
            } else if (row.getId() != null && !run.isHot(row)) {
                run.setHot(row, true);
                counts[1]++;
            } else {
                counts[2]++;
            }
        }
        return counts;
    }

    /** Un-hots stale rows of ONE band. A term whose fit could not be measured is left alone. */
    private int decay(Run run, int band, Set<String> keep, Set<String> unknown) {
        int unhotted = 0;
        for (LitemallKeyword row : run.existing) {
            if (row.getSortOrder() == null || row.getSortOrder() != band || !run.isHot(row)) {
                continue;
            }
            String text = SearchStatRollupTask.normalizeKeyword(row.getKeyword());
            if (text == null || keep.contains(text) || unknown.contains(text)) {
                continue;
            }
            run.setHot(row, false);
            unhotted++;
        }
        return unhotted;
    }

    /** True when the two phrases share a word (plural-insensitive) — they are the same idea. */
    static boolean overlaps(String a, String b) {
        Set<String> words = stems(a);
        for (String word : stems(b)) {
            if (words.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> stems(String phrase) {
        Set<String> out = new LinkedHashSet<>();
        for (String word : phrase.trim().split("[ -]+")) {
            if (!word.isEmpty()) {
                out.add(word.length() > 3 && word.endsWith("s") ? word.substring(0, word.length() - 1) : word);
            }
        }
        return out;
    }

    private static long asLong(Object value) {
        return value instanceof Number ? ((Number) value).longValue() : 0L;
    }
}
