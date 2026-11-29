package org.linlinjava.litemall.goods.application.search;

import java.util.Map;
import org.linlinjava.litemall.goods.infrastructure.configuration.LitemallSearchStatsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Answers one question for the hot-keyword refresh: does searching this term on OUR index give
 * a shopper a real result page? A term fits only when the match is not a relaxed fallback and
 * returns at least {@code litemall.search-stats.min-results} products.
 *
 * <p>"Not empty" is not "fits": a relaxed result set holds products that do not contain the
 * words (the supplier-name chip of 2026-10-05 returned 26 such hits). And a search outage is
 * {@link Verdict#UNKNOWN}, never thin — an outage must not wipe the hot set.
 */
@Service
public class KeywordFitChecker {

    private static final Logger log = LoggerFactory.getLogger(KeywordFitChecker.class);

    public enum Verdict { FIT, THIN, UNKNOWN }

    /** One measurement. {@code total}/{@code relaxed} are meaningful unless UNKNOWN. */
    public record Fit(Verdict verdict, long total, boolean relaxed) {
        public static Fit unknown() {
            return new Fit(Verdict.UNKNOWN, 0L, false);
        }

        public boolean isFit() {
            return verdict == Verdict.FIT;
        }
    }

    private final SearchService searchService;
    private final LitemallSearchStatsProperties properties;

    public KeywordFitChecker(SearchService searchService, LitemallSearchStatsProperties properties) {
        this.searchService = searchService;
        this.properties = properties;
    }

    /**
     * Whether the index answers at all and holds documents. An empty index (mid-rebuild) would
     * make every term look thin, so the refresh asks this once and touches nothing when false.
     */
    public boolean indexHealthy() {
        try {
            Map<String, Object> response = searchService.search("", 1, 1, null, Map.of());
            return totalOf(response) > 0;
        } catch (Exception e) {
            log.warn("hot-keyword fit check: index not reachable — {}", e.toString());
            return false;
        }
    }

    public Fit check(String term) {
        if (term == null || term.isBlank()) {
            return new Fit(Verdict.THIN, 0L, false);
        }
        try {
            Map<String, Object> response = searchService.search(term, 1, 1, null, Map.of());
            if (response == null) {
                return Fit.unknown();
            }
            long total = totalOf(response);
            boolean relaxed = Boolean.TRUE.equals(response.get("relaxed"));
            boolean fit = !relaxed && total >= Math.max(1, properties.getMinResults());
            return new Fit(fit ? Verdict.FIT : Verdict.THIN, total, relaxed);
        } catch (Exception e) {
            log.warn("hot-keyword fit check failed for '{}' — treated as unknown: {}", term, e.toString());
            return Fit.unknown();
        }
    }

    private static long totalOf(Map<String, Object> response) {
        Object total = response == null ? null : response.get("total");
        return total instanceof Number ? ((Number) total).longValue() : 0L;
    }
}
