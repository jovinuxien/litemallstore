package org.linlinjava.litemall.goods.application.search;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.goods.application.search.KeywordFitChecker.Fit;
import org.linlinjava.litemall.goods.application.search.KeywordFitChecker.Verdict;
import org.linlinjava.litemall.goods.infrastructure.configuration.LitemallSearchStatsProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class KeywordFitCheckerTest {

    private SearchService searchService;
    private LitemallSearchStatsProperties properties;
    private KeywordFitChecker checker;

    @BeforeEach
    public void setUp() {
        searchService = mock(SearchService.class);
        properties = new LitemallSearchStatsProperties();
        checker = new KeywordFitChecker(searchService, properties);
    }

    private void answers(String term, long total, boolean relaxed) {
        Map<String, Object> response = new HashMap<>();
        response.put("total", total);
        response.put("relaxed", relaxed);
        when(searchService.search(eq(term), anyInt(), anyInt(), any(), anyMap())).thenReturn(response);
    }

    @Test
    public void enoughExactMatchesFit() {
        answers("planter", 12, false);
        Fit fit = checker.check("planter");
        assertEquals(Verdict.FIT, fit.verdict());
        assertEquals(12L, fit.total());
    }

    @Test
    public void tooFewMatchesAreThin() {
        answers("rare widget", 11, false);
        assertEquals(Verdict.THIN, checker.check("rare widget").verdict());
    }

    @Test
    public void aRelaxedResultSetIsThinHoweverLarge() {
        answers("gift pack early access", 35, true);
        Fit fit = checker.check("gift pack early access");
        assertEquals(Verdict.THIN, fit.verdict());
        assertTrue(fit.relaxed());
        assertEquals(35L, fit.total());
    }

    @Test
    public void aSearchFailureIsUnknownNotThin() {
        when(searchService.search(eq("planter"), anyInt(), anyInt(), any(), anyMap()))
                .thenThrow(new IllegalStateException("No route to host"));
        assertEquals(Verdict.UNKNOWN, checker.check("planter").verdict());
    }

    @Test
    public void indexHealthFollowsTheEmptyQueryTotal() {
        answers("", 9500, false);
        assertTrue(checker.indexHealthy());
        answers("", 0, false);
        assertFalse(checker.indexHealthy());
        when(searchService.search(eq(""), anyInt(), anyInt(), any(), anyMap()))
                .thenThrow(new IllegalStateException("down"));
        assertFalse(checker.indexHealthy());
    }
}
