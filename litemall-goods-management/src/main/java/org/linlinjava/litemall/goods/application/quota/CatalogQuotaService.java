package org.linlinjava.litemall.goods.application.quota;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.linlinjava.litemall.db.dao.CatalogQuotaMapper;
import org.linlinjava.litemall.db.dao.LitemallRetireCandidateMapper;
import org.linlinjava.litemall.db.domain.LitemallCatalogQuota;
import org.linlinjava.litemall.db.domain.LitemallCategory;
import org.linlinjava.litemall.db.domain.LitemallRetireCandidate;
import org.linlinjava.litemall.db.service.LitemallCategoryService;
import org.linlinjava.litemall.goods.application.inventoryflow.CategoryInsightCache;
import org.linlinjava.litemall.goods.application.pricing.CategoryMarginResolver;
import org.linlinjava.litemall.goods.application.search.SearchReindexService;
import org.linlinjava.litemall.goods.application.seo.SitemapService;
import org.linlinjava.litemall.goods.domain.deliverability.Deliverability;
import org.linlinjava.litemall.goods.domain.deliverability.DeliverabilityPolicy;
import org.linlinjava.litemall.goods.domain.quota.QuotaPlan;
import org.linlinjava.litemall.goods.domain.quota.QuotaRanking;
import org.linlinjava.litemall.goods.infrastructure.configuration.DeliverabilityProperties;
import org.linlinjava.litemall.goods.infrastructure.configuration.InventoryFlowProperties;
import org.linlinjava.litemall.goods.infrastructure.configuration.LitemallGoodsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Category quota model (V66): the on-sale catalogue held to a cap and split across segments.
 *
 * <ul>
 *   <li>{@link #status()} — where every segment stands against its target. Read-only.</li>
 *   <li>{@link #update} — edit a segment (share, margin, categories, title terms, on/off).</li>
 *   <li>{@link #fill} — put the best off-sale goods of a segment on sale, up to its room.</li>
 *   <li>{@link #revertFill} — take one fill batch off sale again, driven by its audit rows.</li>
 *   <li>{@link #trim} — stage the worst on-sale goods of a segment for off-sale, down to a
 *       number, through the existing retirement executor.</li>
 * </ul>
 *
 * <p>Fill and trim are dry runs unless told otherwise, and both are admin calls: nothing here
 * changes what a customer sees on its own. Every count in a response is what was measured, and
 * every good left out is counted under the reason it was left out.
 *
 * <p>No CJ call is made anywhere in this class.
 */
@Service
public class CatalogQuotaService {

    private static final Logger log = LoggerFactory.getLogger(CatalogQuotaService.class);

    /** Written into retirement reasons; the fill query treats a row carrying it as reversible. */
    public static final String REASON_MARKER = "quota:";
    /** Pseudo segment key for on-sale goods that belong to no segment. */
    public static final String UNASSIGNED = "unassigned";

    private static final int ROW_LIMIT = 200_000;
    private static final int BATCH = 500;
    private static final BigDecimal MARGIN_MIN = new BigDecimal("1.05");
    private static final BigDecimal MARGIN_MAX = new BigDecimal("3.0");
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Outcome of an admin call: data, or an errno + message. */
    public record Result(Map<String, Object> data, Integer errno, String error) {
        static Result ok(Map<String, Object> data) {
            return new Result(data, null, null);
        }

        static Result fail(int errno, String error) {
            return new Result(null, errno, error);
        }
    }

    /** Body of a segment edit; only non-null fields change. */
    public static class SegmentPatch {
        public String name;
        public BigDecimal sharePct;
        public BigDecimal margin;
        public List<Integer> categoryIds;
        public List<Integer> excludeCategoryIds;
        public List<String> excludeTitleTerms;
        public List<String> keepTitleTerms;
        public Boolean enabled;
    }

    private final CatalogQuotaMapper quotaMapper;
    private final LitemallRetireCandidateMapper retireMapper;
    private final LitemallCategoryService categoryService;
    private final QuotaSegments segments;
    private final QuotaAdmission admission;
    private final CategoryMarginResolver marginResolver;
    private final InventoryFlowProperties flowProperties;
    private final LitemallGoodsProperties goodsProperties;
    private final DeliverabilityProperties deliverabilityProperties;
    private final SearchReindexService reindexService;
    private final SitemapService sitemapService;
    private final CategoryInsightCache insightCache;

    private final ExecutorService background = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "quota-reindex");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean reindexRunning = new AtomicBoolean(false);
    private volatile String lastReindex = "never run";

    public CatalogQuotaService(CatalogQuotaMapper quotaMapper,
                               LitemallRetireCandidateMapper retireMapper,
                               LitemallCategoryService categoryService,
                               QuotaSegments segments,
                               QuotaAdmission admission,
                               CategoryMarginResolver marginResolver,
                               InventoryFlowProperties flowProperties,
                               LitemallGoodsProperties goodsProperties,
                               DeliverabilityProperties deliverabilityProperties,
                               SearchReindexService reindexService,
                               SitemapService sitemapService,
                               CategoryInsightCache insightCache) {
        this.quotaMapper = quotaMapper;
        this.retireMapper = retireMapper;
        this.categoryService = categoryService;
        this.segments = segments;
        this.admission = admission;
        this.marginResolver = marginResolver;
        this.flowProperties = flowProperties;
        this.goodsProperties = goodsProperties;
        this.deliverabilityProperties = deliverabilityProperties;
        this.reindexService = reindexService;
        this.sitemapService = sitemapService;
        this.insightCache = insightCache;
    }

    // ------------------------------------------------------------------------------- status

    /** The plan as measured now: counts per enabled segment and what belongs to none. */
    public QuotaPlan plan() {
        return plan(counts());
    }

    public Map<String, Object> status() {
        Counts counts = counts();
        QuotaPlan plan = plan(counts);
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal shareSum = BigDecimal.ZERO;
        for (QuotaSegments.Segment s : segments.all()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", s.key());
            row.put("name", s.name());
            row.put("enabled", s.enabled());
            row.put("sharePct", s.sharePct());
            row.put("margin", s.margin());
            row.put("effectiveMargin", effectiveMargin(s));
            row.put("categoryIds", s.nodeIds());
            row.put("excludeCategoryIds", s.excludedNodeIds());
            row.put("categoryCount", s.categories().size());
            row.put("excludeTitleTerms", s.excludeTitleTerms());
            row.put("keepTitleTerms", s.keepTitleTerms());
            row.put("mirrored", counts.mirrored.getOrDefault(s.key(), 0L));
            row.put("onSale", counts.onSale.getOrDefault(s.key(), 0L));
            QuotaPlan.Line line = s.enabled() ? plan.line(s.key()) : null;
            if (line != null) {
                shareSum = shareSum.add(s.sharePct() == null ? BigDecimal.ZERO : s.sharePct());
                row.put("target", line.target());
                row.put("low", line.low());
                row.put("high", line.high());
                row.put("status", line.status().key());
                row.put("excess", line.excess());
                row.put("trim", line.trim());
                row.put("room", line.room());
                row.put("roomWithBorrowing", plan.headroom());
            }
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", flowProperties.isQuotaEnabled());
        out.put("active", segments.active());
        out.put("cap", plan.cap());
        out.put("band", flowProperties.getQuotaBand());
        out.put("onSale", plan.totalOnSale());
        out.put("headroom", plan.headroom());
        out.put("overCap", plan.overCap());
        out.put("sharePctAssigned", shareSum);
        out.put("reservePct", new BigDecimal("100").subtract(shareSum));
        out.put("unassignedOnSale", plan.unassignedOnSale());
        out.put("unassignedMirrored", counts.unassignedMirrored);
        out.put("reindex", reindexRunning.get() ? "running" : lastReindex);
        out.put("segments", rows);
        return out;
    }

    // ------------------------------------------------------------------------------- update

    public Result update(String key, SegmentPatch patch) {
        LitemallCatalogQuota existing = quotaMapper.selectByKey(key);
        if (existing == null) {
            return Result.fail(402, "no quota segment '" + key + "'");
        }
        if (patch == null) {
            return Result.fail(402, "nothing to change");
        }
        LitemallCatalogQuota change = new LitemallCatalogQuota();
        change.setSegKey(key);
        if (patch.name != null) {
            String name = patch.name.trim();
            if (name.isEmpty() || name.length() > 63) {
                return Result.fail(402, "name must be 1 to 63 characters");
            }
            change.setName(name);
        }
        boolean enabledAfter = patch.enabled != null ? patch.enabled : !Boolean.FALSE.equals(existing.getEnabled());
        BigDecimal shareAfter = patch.sharePct != null ? patch.sharePct : existing.getSharePct();
        if (patch.sharePct != null
                && (patch.sharePct.signum() < 0 || patch.sharePct.compareTo(new BigDecimal("100")) > 0)) {
            return Result.fail(402, "sharePct must be between 0 and 100");
        }
        if (patch.sharePct != null || patch.enabled != null) {
            BigDecimal sum = enabledAfter ? shareAfter : BigDecimal.ZERO;
            for (LitemallCatalogQuota row : quotaMapper.selectAll()) {
                if (!row.getSegKey().equals(key) && !Boolean.FALSE.equals(row.getEnabled())) {
                    sum = sum.add(row.getSharePct() == null ? BigDecimal.ZERO : row.getSharePct());
                }
            }
            if (sum.compareTo(new BigDecimal("100")) > 0) {
                return Result.fail(402, "shares of the enabled segments would add up to "
                        + sum.stripTrailingZeros().toPlainString() + "% — the most is 100%");
            }
        }
        change.setSharePct(patch.sharePct);
        change.setEnabled(patch.enabled);
        if (patch.margin != null) {
            if (patch.margin.compareTo(MARGIN_MIN) < 0 || patch.margin.compareTo(MARGIN_MAX) > 0) {
                return Result.fail(402, "margin must be between 1.05 and 3.0");
            }
            change.setMargin(patch.margin);
        }
        try {
            if (patch.categoryIds != null) {
                String unknown = unknownCategory(patch.categoryIds);
                if (unknown != null) {
                    return Result.fail(402, "category " + unknown + " does not exist");
                }
                change.setCategoryIds(JSON.writeValueAsString(distinct(patch.categoryIds)));
            }
            if (patch.excludeCategoryIds != null) {
                String unknown = unknownCategory(patch.excludeCategoryIds);
                if (unknown != null) {
                    return Result.fail(402, "excluded category " + unknown + " does not exist");
                }
                change.setExcludeCategoryIds(JSON.writeValueAsString(distinct(patch.excludeCategoryIds)));
            }
            if (patch.excludeTitleTerms != null) {
                String bad = badTerms(patch.excludeTitleTerms);
                if (bad != null) {
                    return Result.fail(402, "excludeTitleTerms: " + bad);
                }
                change.setExcludeTitleTerms(JSON.writeValueAsString(patch.excludeTitleTerms));
            }
            if (patch.keepTitleTerms != null) {
                String bad = badTerms(patch.keepTitleTerms);
                if (bad != null) {
                    return Result.fail(402, "keepTitleTerms: " + bad);
                }
                change.setKeepTitleTerms(JSON.writeValueAsString(patch.keepTitleTerms));
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return Result.fail(402, "could not store the list: " + e.getOriginalMessage());
        }
        quotaMapper.updateByKey(change);
        segments.invalidate();
        admission.invalidate();
        marginResolver.invalidateOverrides();
        log.info("quota segment '{}' edited", key);
        Map<String, Object> data = status();
        if (patch.margin != null) {
            data.put("note", "The new margin reprices this segment's goods at the next nightly catalogue run.");
        }
        return Result.ok(data);
    }

    // ------------------------------------------------------------------------------- fill

    /**
     * Put the best off-sale goods of a segment on sale.
     *
     * @param limit  how many at most; null = the segment's room
     * @param borrow false = up to the segment's own target; true = anything free under the cap
     * @param dryRun true = count and rank exactly as a real run, change nothing
     */
    public Result fill(String key, Integer limit, boolean borrow, boolean dryRun) {
        QuotaSegments.Segment segment = segments.byKey(key);
        if (segment == null || !segment.enabled()) {
            return Result.fail(402, "no enabled quota segment '" + key + "'");
        }
        if (!dryRun && !flowProperties.isQuotaEnabled()) {
            return Result.fail(402, "the quota model is switched off (litemall.inventoryflow.quota-enabled)"
                    + " — only dry runs are possible");
        }
        if (segment.categories().isEmpty()) {
            return Result.fail(402, "segment '" + key + "' has no categories");
        }
        QuotaPlan plan = plan();
        long room = plan.roomFor(key, borrow);
        long want = limit == null ? room : Math.min(Math.max(0, limit), room);
        want = Math.min(want, flowProperties.getQuotaFillMax());

        BigDecimal margin = effectiveMargin(segment);
        Map<String, Integer> leftOut = new LinkedHashMap<>();
        List<QuotaRanking.Item> eligible = new ArrayList<>();
        List<Map<String, Object>> rows = quotaMapper.selectSegmentGoods(
                new ArrayList<>(segment.categories()), false, ROW_LIMIT);
        DeliverabilityPolicy policy = deliverabilityProperties.policy();
        for (Map<String, Object> row : rows) {
            String reason = notFillable(row, segment, margin, policy);
            if (reason != null) {
                leftOut.merge(reason, 1, Integer::sum);
                continue;
            }
            eligible.add(item(row, policy));
        }
        eligible.sort(QuotaRanking.bestFirst());
        List<QuotaRanking.Item> chosen = eligible.subList(0, (int) Math.min(want, eligible.size()));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("segment", key);
        out.put("dryRun", dryRun);
        out.put("borrow", borrow);
        out.put("target", plan.line(key) == null ? null : plan.line(key).target());
        out.put("onSaleBefore", plan.line(key) == null ? null : plan.line(key).onSale());
        out.put("room", room);
        out.put("requested", limit);
        out.put("offSaleScanned", rows.size());
        out.put("truncated", rows.size() >= ROW_LIMIT);
        out.put("eligible", eligible.size());
        out.put("leftOut", leftOut);
        out.put("chosen", chosen.size());
        out.put("chosenByOrigin", byOrigin(chosen));
        out.put("chosenInPreferredBand", chosen.stream().filter(QuotaRanking.Item::inPreferredBand).count());
        out.put("sample", sample(chosen, 10));
        if (dryRun || chosen.isEmpty()) {
            return Result.ok(out);
        }

        String batchId = "f" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        int flipped = 0;
        for (int from = 0; from < chosen.size(); from += BATCH) {
            List<QuotaRanking.Item> part = chosen.subList(from, Math.min(chosen.size(), from + BATCH));
            List<Integer> ids = new ArrayList<>();
            List<Map<String, Object>> audit = new ArrayList<>();
            for (QuotaRanking.Item i : part) {
                ids.add(i.goodsId());
                Map<String, Object> a = new HashMap<>();
                a.put("goodsId", i.goodsId());
                a.put("originRank", i.originRank());
                audit.add(a);
            }
            // Audit first: a row with no flip is harmless on revert, a flip with no row is
            // a good on sale that nothing can account for.
            quotaMapper.insertFillBatch(batchId, key, audit);
            flipped += quotaMapper.setOnSale(ids, true);
        }
        admission.invalidate();
        out.put("batchId", batchId);
        out.put("putOnSale", flipped);
        out.put("reindex", startReindex("fill " + batchId));
        log.info("quota fill '{}' batch {}: {} goods put on sale ({} chosen, room {}, borrow {})",
                key, batchId, flipped, chosen.size(), room, borrow);
        return Result.ok(out);
    }

    /** Take the goods of one fill batch off sale again. Only what that fill put on sale. */
    public Result revertFill(String batchId) {
        if (batchId == null || batchId.isBlank()) {
            return Result.fail(402, "batchId is required");
        }
        List<Integer> ids = quotaMapper.selectFillBatchGoods(batchId);
        if (ids.isEmpty()) {
            return Result.fail(402, "no fill batch '" + batchId + "' left to revert");
        }
        int flipped = 0;
        for (int from = 0; from < ids.size(); from += BATCH) {
            flipped += quotaMapper.setOnSale(ids.subList(from, Math.min(ids.size(), from + BATCH)), false);
        }
        quotaMapper.markFillReverted(batchId);
        admission.invalidate();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batchId", batchId);
        out.put("goods", ids.size());
        out.put("takenOffSale", flipped);
        out.put("reindex", startReindex("revert " + batchId));
        log.info("quota fill batch {} reverted: {} of {} goods taken off sale", batchId, flipped, ids.size());
        return Result.ok(out);
    }

    public List<Map<String, Object>> fillBatches() {
        return quotaMapper.selectFillBatches(50);
    }

    // ------------------------------------------------------------------------------- trim

    /**
     * Stage the worst on-sale goods of a segment for off-sale so that {@code keep} remain. The
     * rows are approved retirement candidates; the existing executor flips them (02:00 on
     * {@code executeOn}, or the admin "execute now" call), so sitemap, feed and index follow as
     * for any retirement. Reversible: a later fill ranks these goods like any other.
     *
     * @param key       a segment key, or {@link #UNASSIGNED} for on-sale goods in no segment
     * @param keep      how many stay on sale; null = the segment's target (0 for unassigned)
     * @param executeOn when the executor flips them; null = today
     */
    public Result trim(String key, Integer keep, LocalDate executeOn, boolean dryRun) {
        if (!dryRun && !flowProperties.isQuotaEnabled()) {
            return Result.fail(402, "the quota model is switched off (litemall.inventoryflow.quota-enabled)"
                    + " — only dry runs are possible");
        }
        LocalDate day = LocalDate.now();
        LocalDate when = executeOn != null ? executeOn : day;
        List<Integer> worstFirst;
        long onSale;
        int keepCount;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("segment", key);
        out.put("dryRun", dryRun);
        if (UNASSIGNED.equals(key)) {
            List<Integer> known = new ArrayList<>(segments.allCategories());
            if (known.isEmpty()) {
                return Result.fail(402, "no enabled segment has categories — refusing to treat the"
                        + " whole catalogue as unassigned");
            }
            List<Map<String, Object>> rows = quotaMapper.selectOnSaleOutside(known, ROW_LIMIT);
            worstFirst = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                if (row.get("goodsId") instanceof Number n) {
                    worstFirst.add(n.intValue());
                }
            }
            onSale = worstFirst.size();
            keepCount = keep == null ? 0 : Math.max(0, keep);
        } else {
            QuotaSegments.Segment segment = segments.byKey(key);
            if (segment == null || !segment.enabled()) {
                return Result.fail(402, "no enabled quota segment '" + key + "'");
            }
            if (segment.categories().isEmpty()) {
                return Result.fail(402, "segment '" + key + "' has no categories");
            }
            List<QuotaRanking.Item> ranked = rankedOnSale(segment);
            onSale = ranked.size();
            keepCount = keep == null
                    ? QuotaPlan.targetOf(flowProperties.getCatalogTarget(), segment.sharePct())
                    : Math.max(0, keep);
            List<QuotaRanking.Item> going = ranked.size() > keepCount
                    ? ranked.subList(keepCount, ranked.size()) : List.of();
            List<QuotaRanking.Item> staying = ranked.subList(0, Math.min(keepCount, ranked.size()));
            out.put("keptByOrigin", byOrigin(staying));
            out.put("stagedByOrigin", byOrigin(going));
            out.put("keptInPreferredBand", staying.stream().filter(QuotaRanking.Item::inPreferredBand).count());
            worstFirst = new ArrayList<>();
            for (int i = going.size() - 1; i >= 0; i--) {
                worstFirst.add(going.get(i).goodsId());
            }
        }
        List<Integer> toStage = UNASSIGNED.equals(key)
                ? worstFirst.subList(Math.min(keepCount, worstFirst.size()), worstFirst.size())
                : worstFirst;
        out.put("onSale", onSale);
        out.put("keep", keepCount);
        out.put("toStage", toStage.size());
        out.put("executeOn", when.toString());
        if (dryRun || toStage.isEmpty()) {
            return Result.ok(out);
        }
        String reasons = "[\"" + REASON_MARKER + " over target (segment " + key + ", keep " + keepCount + ")\"]";
        int submitted = 0;
        for (int from = 0; from < toStage.size(); from += BATCH) {
            List<LitemallRetireCandidate> batch = new ArrayList<>();
            for (Integer goodsId : toStage.subList(from, Math.min(toStage.size(), from + BATCH))) {
                LitemallRetireCandidate c = new LitemallRetireCandidate();
                c.setGoodsId(goodsId);
                c.setDay(day);
                c.setReasons(reasons);
                c.setExecuteOn(when);
                batch.add(c);
            }
            retireMapper.insertApprovedBatch(batch);
            submitted += batch.size();
        }
        out.put("submitted", submitted);
        out.put("note", "Staged as approved retirements for " + when + ". A good that already carries"
                + " another decision today keeps it and is not flipped by this call. The retirement"
                + " executor takes them off sale at its next run, or now via"
                + " POST /insight/retire/run.");
        log.info("quota trim '{}': {} on sale, keep {}, {} staged for off-sale on {}",
                key, onSale, keepCount, submitted, when);
        return Result.ok(out);
    }

    // ----------------------------------------------------------------- used by the governor

    /** The {@code n} worst on-sale goods of a segment, worst first. */
    public List<Integer> worstOnSale(String key, long n) {
        QuotaSegments.Segment segment = segments.byKey(key);
        if (segment == null || n <= 0 || segment.categories().isEmpty()) {
            return List.of();
        }
        List<QuotaRanking.Item> ranked = rankedOnSale(segment);
        List<Integer> out = new ArrayList<>();
        for (int i = ranked.size() - 1; i >= 0 && out.size() < n; i--) {
            out.add(ranked.get(i).goodsId());
        }
        return out;
    }

    /** Up to {@code n} on-sale goods that belong to no enabled segment. */
    public List<Integer> unassignedOnSale(long n) {
        List<Integer> known = new ArrayList<>(segments.allCategories());
        if (known.isEmpty() || n <= 0) {
            return List.of();
        }
        List<Integer> out = new ArrayList<>();
        for (Map<String, Object> row : quotaMapper.selectOnSaleOutside(known, (int) Math.min(n, ROW_LIMIT))) {
            if (row.get("goodsId") instanceof Number num) {
                out.add(num.intValue());
            }
        }
        return out;
    }

    /** Clear retirement proposals nobody decided in time. Returns how many were cleared. */
    public int expireStaleProposals() {
        int days = flowProperties.getQuotaProposalStaleDays();
        if (days <= 0) {
            return 0;
        }
        int total = 0;
        for (int round = 0; round < 20; round++) {
            int n = quotaMapper.expireStaleProposals(days, 50_000);
            total += n;
            if (n < 50_000) {
                break;
            }
        }
        return total;
    }

    // ------------------------------------------------------------------------------- internals

    private record Counts(Map<String, Long> mirrored, Map<String, Long> onSale,
                          long unassignedMirrored, long unassignedOnSale) {
    }

    private Counts counts() {
        Map<String, Long> mirrored = new HashMap<>();
        Map<String, Long> onSale = new HashMap<>();
        long unMirrored = 0;
        long unOnSale = 0;
        // Every segment row is counted, disabled ones too (so the admin sees what a segment would
        // hold), but a category is attributed to the first segment that claims it.
        List<QuotaSegments.Segment> all = segments.all();
        for (Map<String, Object> row : quotaMapper.countCjByCategory()) {
            long m = QuotaAdmission.asLong(row.get("mirrored"));
            long o = QuotaAdmission.asLong(row.get("onSale"));
            Integer categoryId = row.get("categoryId") instanceof Number n ? n.intValue() : null;
            QuotaSegments.Segment owner = null;
            if (categoryId != null) {
                for (QuotaSegments.Segment s : all) {
                    if (s.enabled() && s.categories().contains(categoryId)) {
                        owner = s;
                        break;
                    }
                }
                if (owner == null) {
                    for (QuotaSegments.Segment s : all) {
                        if (!s.enabled() && s.categories().contains(categoryId)) {
                            mirrored.merge(s.key(), m, Long::sum);
                            onSale.merge(s.key(), o, Long::sum);
                            break;
                        }
                    }
                }
            }
            if (owner != null) {
                mirrored.merge(owner.key(), m, Long::sum);
                onSale.merge(owner.key(), o, Long::sum);
            } else {
                unMirrored += m;
                unOnSale += o;
            }
        }
        return new Counts(mirrored, onSale, unMirrored, unOnSale);
    }

    private QuotaPlan plan(Counts counts) {
        List<QuotaPlan.Segment> in = new ArrayList<>();
        for (QuotaSegments.Segment s : segments.enabled()) {
            in.add(new QuotaPlan.Segment(s.key(), s.sharePct(), counts.onSale.getOrDefault(s.key(), 0L)));
        }
        return QuotaPlan.of(flowProperties.getCatalogTarget(), in, counts.unassignedOnSale,
                flowProperties.getQuotaBand());
    }

    private List<QuotaRanking.Item> rankedOnSale(QuotaSegments.Segment segment) {
        DeliverabilityPolicy policy = deliverabilityProperties.policy();
        List<QuotaRanking.Item> items = new ArrayList<>();
        for (Map<String, Object> row : quotaMapper.selectSegmentGoods(
                new ArrayList<>(segment.categories()), true, ROW_LIMIT)) {
            items.add(item(row, policy));
        }
        items.sort(QuotaRanking.bestFirst());
        return items;
    }

    /** Why a fill must not put this good on sale, or null when it may. */
    private String notFillable(Map<String, Object> row, QuotaSegments.Segment segment, BigDecimal margin,
                               DeliverabilityPolicy policy) {
        if (QuotaAdmission.asLong(row.get("mirrorGone")) > 0) {
            return "no longer in the CJ mirror";
        }
        if (QuotaAdmission.asLong(row.get("retired")) > 0) {
            return "retired by an earlier decision";
        }
        if (!segment.titleAllowed((String) row.get("name"))) {
            return "title excluded by the segment";
        }
        BigDecimal cost = decimal(row.get("cost"));
        if (cost == null || cost.signum() <= 0) {
            return "cost not captured";
        }
        if (QuotaAdmission.asLong(row.get("stockTotal")) <= 0) {
            return "out of stock";
        }
        if (!QuotaRanking.sellable(classify(row, policy))) {
            return "cannot be delivered to the countries we sell to";
        }
        BigDecimal expected = cost.multiply(margin).setScale(2, RoundingMode.HALF_UP);
        if (goodsProperties.isBelowPriceFloor(expected)) {
            return "below the price floor";
        }
        if (goodsProperties.isAbovePriceCeiling(expected)) {
            return "above the price ceiling";
        }
        // The stored retail is what a customer would be charged the moment the good is on sale.
        // A segment margin lands at the nightly reprice; until then the stored price is the old
        // one, and putting the good on sale would sell it at that.
        BigDecimal stored = decimal(row.get("retailPrice"));
        if (stored == null || stored.subtract(expected).abs()
                .compareTo(expected.multiply(new BigDecimal("0.02"))) > 0) {
            return "price not yet at the segment margin (waits for the nightly reprice)";
        }
        return null;
    }

    private QuotaRanking.Item item(Map<String, Object> row, DeliverabilityPolicy policy) {
        BigDecimal retail = decimal(row.get("retailPrice"));
        Integer eu = row.get("euStockNum") instanceof Number n ? n.intValue() : null;
        String countries = (String) row.get("warehouseCountries");
        return new QuotaRanking.Item(
                ((Number) row.get("goodsId")).intValue(),
                (String) row.get("name"),
                retail,
                decimal(row.get("cost")),
                QuotaAdmission.asLong(row.get("listedNum")),
                QuotaAdmission.asLong(row.get("stockTotal")),
                QuotaRanking.originRank(eu, countries),
                classify(row, policy),
                QuotaRanking.inBand(retail, flowProperties.getQuotaPreferredPriceMin(),
                        flowProperties.getQuotaPreferredPriceMax()));
    }

    private static Deliverability.Status classify(Map<String, Object> row, DeliverabilityPolicy policy) {
        return policy.classify((String) row.get("productType"), (String) row.get("warehouseCountries"),
                row.get("euStockNum") != null, (int) QuotaAdmission.asLong(row.get("delistedStrikes"))).status();
    }

    private BigDecimal effectiveMargin(QuotaSegments.Segment segment) {
        if (segment.margin() != null) {
            return segment.margin();
        }
        // No segment margin: the goods price by their category. A segment built from one L1 has
        // one answer; for a mixed one the first node's is shown as the representative figure.
        Integer anyCategory = segment.nodeIds().isEmpty() ? null : segment.nodeIds().get(0);
        return anyCategory == null ? marginResolver.globalMargin()
                : marginResolver.effectiveForRoot(marginResolver.rootOfCategory(anyCategory));
    }

    private String startReindex(String why) {
        if (!reindexRunning.compareAndSet(false, true)) {
            return "already running — it started before this change; run POST /insight/quota/reindex"
                    + " when it finishes";
        }
        background.execute(() -> {
            try {
                int docs = reindexService.reindexAll();
                try {
                    sitemapService.rebuild();
                } catch (RuntimeException e) {
                    log.warn("quota reindex ({}): sitemap rebuild failed (nightly retries): {}", why, e.getMessage());
                }
                try {
                    insightCache.refresh(true);
                } catch (RuntimeException e) {
                    log.warn("quota reindex ({}): insight cache refresh failed: {}", why, e.getMessage());
                }
                lastReindex = "finished " + java.time.LocalDateTime.now().withNano(0) + ": " + docs
                        + " documents (" + why + ")";
                log.info("quota reindex ({}): {} documents", why, docs);
            } catch (RuntimeException e) {
                lastReindex = "FAILED " + java.time.LocalDateTime.now().withNano(0) + " (" + why + "): "
                        + e.getMessage();
                log.warn("quota reindex ({}) failed — the search index is behind the database until"
                        + " the next reindex: {}", why, e.getMessage());
            } finally {
                reindexRunning.set(false);
            }
        });
        return "started in the background — GET /insight/quota shows when it finishes";
    }

    /** Admin "reindex now" for the case a change landed while a reindex was already running. */
    public String reindexNow() {
        return startReindex("manual");
    }

    private String unknownCategory(List<Integer> ids) {
        for (Integer id : ids) {
            if (id == null || id <= 0) {
                return String.valueOf(id);
            }
            LitemallCategory c = categoryService.findById(id);
            if (c == null) {
                return String.valueOf(id);
            }
        }
        return null;
    }

    private static String badTerms(List<String> terms) {
        for (String t : terms) {
            if (t == null || t.isBlank()) {
                return "a term is blank";
            }
            if (t.length() > 31) {
                return "'" + t + "' is longer than 31 characters";
            }
        }
        return terms.size() > 20 ? "at most 20 terms" : null;
    }

    private static List<Integer> distinct(List<Integer> ids) {
        Set<Integer> set = new LinkedHashSet<>(ids);
        return new ArrayList<>(set);
    }

    private static Map<String, Long> byOrigin(List<QuotaRanking.Item> items) {
        Map<String, Long> out = new LinkedHashMap<>();
        out.put("europe", 0L);
        out.put("chinaOrNotKnown", 0L);
        out.put("elsewhereOnly", 0L);
        for (QuotaRanking.Item i : items) {
            String k = i.originRank() == QuotaRanking.ORIGIN_EUROPE ? "europe"
                    : i.originRank() == QuotaRanking.ORIGIN_CHINA_OR_UNKNOWN ? "chinaOrNotKnown" : "elsewhereOnly";
            out.merge(k, 1L, Long::sum);
        }
        return out;
    }

    private static List<Map<String, Object>> sample(List<QuotaRanking.Item> items, int n) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (QuotaRanking.Item i : items.subList(0, Math.min(n, items.size()))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("goodsId", i.goodsId());
            m.put("name", i.name());
            m.put("retailPrice", i.retailPrice());
            m.put("originRank", i.originRank());
            m.put("listedNum", i.listedNum());
            out.add(m);
        }
        return Collections.unmodifiableList(out);
    }

    private static BigDecimal decimal(Object o) {
        if (o instanceof BigDecimal b) {
            return b;
        }
        return o instanceof Number n ? new BigDecimal(n.toString()) : null;
    }
}
