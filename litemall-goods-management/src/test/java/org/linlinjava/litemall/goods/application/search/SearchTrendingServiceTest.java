package org.linlinjava.litemall.goods.application.search;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.dao.LitemallSearchStatMapper;
import org.linlinjava.litemall.db.domain.LitemallKeyword;
import org.linlinjava.litemall.db.service.LitemallKeywordService;
import org.linlinjava.litemall.goods.application.search.CatalogKeywordCandidateSource.Candidate;
import org.linlinjava.litemall.goods.application.search.CatalogKeywordCandidateSource.Kind;
import org.linlinjava.litemall.goods.application.search.KeywordFitChecker.Fit;
import org.linlinjava.litemall.goods.application.search.KeywordFitChecker.Verdict;
import org.linlinjava.litemall.goods.infrastructure.configuration.LitemallSearchStatsProperties;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Trending-refresh behavior: demand promotes matching curated rows to hot WITHOUT ever
 * deleting or unhotting them; new demand queries are added flagged auto (sort_order 999
 * sentinel — the table's origin marker); only stale AUTO rows leave the hot set; quality
 * filters (min searches, predominantly-zero-result) and the kill-switch hold.
 */
public class SearchTrendingServiceTest {

    private LitemallSearchStatMapper statMapper;
    private LitemallKeywordService keywordService;
    private LitemallSearchStatsProperties properties;
    private CatalogKeywordCandidateSource candidateSource;
    private KeywordFitChecker fitChecker;
    private SearchTrendingService service;

    private static Fit fit(long total) {
        return new Fit(Verdict.FIT, total, false);
    }

    private static Fit thin(long total, boolean relaxed) {
        return new Fit(Verdict.THIN, total, relaxed);
    }

    private static Candidate phrase(String text, long supply) {
        return new Candidate(text, supply, Kind.PHRASE);
    }

    private static Candidate word(String text, long supply) {
        return new Candidate(text, supply, Kind.WORD);
    }

    private static Candidate category(String text, long supply) {
        return new Candidate(text, supply, Kind.CATEGORY);
    }

    private void candidates(Candidate... candidates) {
        when(candidateSource.candidates()).thenReturn(List.of(candidates));
    }

    private void existingRows(LitemallKeyword... rows) {
        when(keywordService.querySelective(isNull(), isNull(), anyInt(), anyInt(), anyString(), anyString()))
                .thenReturn(List.of(rows));
    }

    private List<LitemallKeyword> updates() {
        ArgumentCaptor<LitemallKeyword> captor = ArgumentCaptor.forClass(LitemallKeyword.class);
        verify(keywordService, org.mockito.Mockito.atLeast(0)).updateById(captor.capture());
        return captor.getAllValues();
    }

    private List<LitemallKeyword> adds() {
        ArgumentCaptor<LitemallKeyword> captor = ArgumentCaptor.forClass(LitemallKeyword.class);
        verify(keywordService, org.mockito.Mockito.atLeast(0)).add(captor.capture());
        return captor.getAllValues();
    }

    @BeforeEach
    public void setUp() {
        statMapper = mock(LitemallSearchStatMapper.class);
        keywordService = mock(LitemallKeywordService.class);
        properties = new LitemallSearchStatsProperties();
        candidateSource = mock(CatalogKeywordCandidateSource.class);
        fitChecker = mock(KeywordFitChecker.class);
        service = new SearchTrendingService(statMapper, keywordService, properties, candidateSource, fitChecker);
        when(fitChecker.indexHealthy()).thenReturn(true);
        when(fitChecker.check(anyString())).thenReturn(fit(200));
        when(candidateSource.candidates()).thenReturn(List.of());
        when(statMapper.selectRange(any(), any(), anyInt())).thenReturn(List.of());
        when(keywordService.querySelective(isNull(), isNull(), anyInt(), anyInt(), anyString(), anyString()))
                .thenReturn(new ArrayList<>());
    }

    private static Map<String, Object> demand(String keyword, long searches, long zeroResults) {
        Map<String, Object> row = new HashMap<>();
        row.put("keyword", keyword);
        row.put("searches", searches);
        row.put("zeroResults", zeroResults);
        return row;
    }

    private static LitemallKeyword keywordRow(int id, String keyword, boolean hot, int sortOrder) {
        LitemallKeyword row = new LitemallKeyword();
        row.setId(id);
        row.setKeyword(keyword);
        row.setIsHot(hot);
        row.setIsDefault(false);
        row.setSortOrder(sortOrder);
        return row;
    }

    @Test
    public void killSwitchLeavesKeywordsUntouched() {
        properties.setEnabled(false);
        Map<String, Object> summary = service.refresh();
        assertEquals(false, summary.get("enabled"));
        verify(keywordService, never()).add(any());
        verify(keywordService, never()).updateById(any());
    }

    @Test
    public void matchingCuratedRowIsMarkedHotAndNeverDeleted() {
        when(statMapper.selectRange(any(), any(), anyInt()))
                .thenReturn(List.of(demand("Dresses", 10, 0)));
        when(keywordService.querySelective(isNull(), isNull(), anyInt(), anyInt(), anyString(), anyString()))
                .thenReturn(List.of(keywordRow(7, " Dresses ", false, 100)));

        Map<String, Object> summary = service.refresh();

        ArgumentCaptor<LitemallKeyword> captor = ArgumentCaptor.forClass(LitemallKeyword.class);
        verify(keywordService).updateById(captor.capture());
        assertEquals(7, captor.getValue().getId());
        assertEquals(true, captor.getValue().getIsHot());
        // Curated identity untouched: only is_hot rides the selective update.
        assertEquals(null, captor.getValue().getKeyword());
        assertEquals(null, captor.getValue().getSortOrder());
        verify(keywordService, never()).add(any());
        verify(keywordService, never()).deleteById(any());
        assertEquals(1, summary.get("markedHot"));
        assertEquals(0, summary.get("added"));
    }

    @Test
    public void newDemandQueryIsAddedWithAutoSortOrderMarker() {
        when(statMapper.selectRange(any(), any(), anyInt()))
                .thenReturn(List.of(demand("linen skirt", 6, 1)));

        Map<String, Object> summary = service.refresh();

        ArgumentCaptor<LitemallKeyword> captor = ArgumentCaptor.forClass(LitemallKeyword.class);
        verify(keywordService).add(captor.capture());
        LitemallKeyword added = captor.getValue();
        assertEquals("linen skirt", added.getKeyword());
        assertEquals(true, added.getIsHot());
        assertEquals(false, added.getIsDefault());
        assertEquals(SearchTrendingService.AUTO_SORT_ORDER, added.getSortOrder());
        assertEquals("", added.getUrl());
        assertEquals(1, summary.get("added"));
    }

    @Test
    public void staleAutoRowIsUnhottedButCuratedHotRowsNeverAreByDecay() {
        when(statMapper.selectRange(any(), any(), anyInt()))
                .thenReturn(List.of(demand("dresses", 10, 0)));
        LitemallKeyword curatedHot = keywordRow(1, "summer sale", true, 100);
        LitemallKeyword staleAuto = keywordRow(2, "old fad", true, SearchTrendingService.AUTO_SORT_ORDER);
        LitemallKeyword matchingAuto = keywordRow(3, "dresses", true, SearchTrendingService.AUTO_SORT_ORDER);
        when(keywordService.querySelective(isNull(), isNull(), anyInt(), anyInt(), anyString(), anyString()))
                .thenReturn(List.of(curatedHot, staleAuto, matchingAuto));

        Map<String, Object> summary = service.refresh();

        ArgumentCaptor<LitemallKeyword> captor = ArgumentCaptor.forClass(LitemallKeyword.class);
        verify(keywordService, times(1)).updateById(captor.capture());
        assertEquals(2, captor.getValue().getId());
        assertEquals(false, captor.getValue().getIsHot());
        verify(keywordService, never()).deleteById(any());
        assertEquals(1, summary.get("unhotted"));
        assertEquals(1, summary.get("alreadyHot"));
    }

    @Test
    public void qualityFiltersDropWeakAndZeroResultDemand() {
        properties.setTrendingMinSearches(3);
        when(statMapper.selectRange(any(), any(), anyInt())).thenReturn(List.of(
                demand("rare thing", 2, 0),        // under min searches
                demand("ghost product", 10, 5),    // >= half zero-result — would dead-end customers
                demand("good query", 5, 1)));

        Map<String, Object> summary = service.refresh();

        ArgumentCaptor<LitemallKeyword> captor = ArgumentCaptor.forClass(LitemallKeyword.class);
        verify(keywordService, times(1)).add(captor.capture());
        assertEquals("good query", captor.getValue().getKeyword());
        @SuppressWarnings("unchecked")
        List<String> top = (List<String>) summary.get("top");
        assertEquals(List.of("good query"), top);
    }

    @Test
    public void topNCapHolds() {
        properties.setTrendingTop(2);
        properties.setTrendingMinSearches(1);
        when(statMapper.selectRange(any(), any(), anyInt())).thenReturn(List.of(
                demand("a", 9, 0), demand("b", 8, 0), demand("c", 7, 0)));

        service.refresh();

        ArgumentCaptor<LitemallKeyword> captor = ArgumentCaptor.forClass(LitemallKeyword.class);
        verify(keywordService, times(2)).add(captor.capture());
        assertTrue(captor.getAllValues().stream().map(LitemallKeyword::getKeyword).toList()
                .containsAll(List.of("a", "b")));
    }

    // ---- catalogue pass, fit guard ----------------------------------------------------------------

    @Test
    public void deadIndexLeavesKeywordsUntouched() {
        when(fitChecker.indexHealthy()).thenReturn(false);
        existingRows(keywordRow(1, "old seed", true, 100));

        Map<String, Object> summary = service.refresh();

        assertEquals(false, summary.get("indexAvailable"));
        verify(keywordService, never()).add(any());
        verify(keywordService, never()).updateById(any());
    }

    @Test
    public void catalogueTermsLandInTheirOwnBandRankedBySupplyPhrasesBeforeWords() {
        properties.setCatalogTop(3);
        candidates(word("planter", 900), phrase("string lights", 40), phrase("garden hose", 300), word("lamp", 90));

        Map<String, Object> summary = service.refresh();

        List<LitemallKeyword> added = adds();
        assertEquals(List.of("garden hose", "string lights", "planter"),
                added.stream().map(LitemallKeyword::getKeyword).toList());
        assertTrue(added.stream().allMatch(k -> k.getSortOrder() == SearchTrendingService.CATALOG_SORT_ORDER));
        @SuppressWarnings("unchecked")
        Map<String, Object> catalog = (Map<String, Object>) summary.get("catalog");
        assertEquals(List.of("garden hose", "string lights", "planter"), catalog.get("top"));
        assertEquals(4, catalog.get("fit"));
    }

    @Test
    public void thinAndRelaxedCatalogueCandidatesAreNeverServed() {
        candidates(phrase("rare widget", 20), phrase("loose match", 20), word("planter", 30));
        when(fitChecker.check("rare widget")).thenReturn(thin(3, false));
        when(fitChecker.check("loose match")).thenReturn(thin(400, true));

        service.refresh();

        assertEquals(List.of("planter"), adds().stream().map(LitemallKeyword::getKeyword).toList());
    }

    @Test
    public void existingRowMatchedByCatalogueKeepsItsBand() {
        candidates(word("planter", 30));
        existingRows(keywordRow(4, "Planter", false, 100));

        service.refresh();

        verify(keywordService, never()).add(any());
        List<LitemallKeyword> updates = updates();
        assertEquals(1, updates.size());
        assertEquals(4, updates.get(0).getId());
        assertEquals(true, updates.get(0).getIsHot());
        assertEquals(null, updates.get(0).getSortOrder());
    }

    @Test
    public void oneChipPerIdea() {
        candidates(phrase("storage bag", 300), phrase("storage box", 250), phrase("christmas decorations", 200),
                phrase("christmas decoration", 190), word("gardenia", 50), word("garden", 40));

        service.refresh();

        // A shared word (plural-insensitive) is the same idea; "gardenia" merely shares letters.
        assertEquals(List.of("storage bag", "christmas decorations", "gardenia", "garden"),
                adds().stream().map(LitemallKeyword::getKeyword).toList());
    }

    @Test
    public void categoryNamesFillAtMostHalfOfTheChips() {
        properties.setCatalogTop(4);
        candidates(category("garden", 9000), category("furniture", 8000), category("lighting", 7000),
                phrase("throw pillow", 170), phrase("flower pot", 110), phrase("shower head", 100));

        service.refresh();

        assertEquals(List.of("garden", "furniture", "throw pillow", "flower pot"),
                adds().stream().map(LitemallKeyword::getKeyword).toList());
    }

    @Test
    public void catalogueTermAlreadyPromotedByDemandIsNotRepeated() {
        properties.setTrendingMinSearches(1);
        when(statMapper.selectRange(any(), any(), anyInt())).thenReturn(List.of(demand("planter", 5, 0)));
        candidates(word("planter", 30), phrase("planter box", 20));

        service.refresh();

        List<LitemallKeyword> added = adds();
        assertEquals(1, added.size());
        assertEquals(SearchTrendingService.AUTO_SORT_ORDER, added.get(0).getSortOrder());
    }

    @Test
    public void decayIsBandIsolatedInBothDirections() {
        properties.setTrendingMinSearches(1);
        when(statMapper.selectRange(any(), any(), anyInt())).thenReturn(List.of(demand("dresses", 5, 0)));
        candidates(word("planter", 30));
        existingRows(
                keywordRow(1, "dresses", true, SearchTrendingService.AUTO_SORT_ORDER),
                keywordRow(2, "old fad", true, SearchTrendingService.AUTO_SORT_ORDER),
                keywordRow(3, "planter", true, SearchTrendingService.CATALOG_SORT_ORDER),
                keywordRow(4, "old stock", true, SearchTrendingService.CATALOG_SORT_ORDER));

        Map<String, Object> summary = service.refresh();

        List<LitemallKeyword> updates = updates();
        assertEquals(List.of(2, 4), updates.stream().map(LitemallKeyword::getId).toList());
        assertTrue(updates.stream().noneMatch(k -> Boolean.TRUE.equals(k.getIsHot())));
        assertEquals(1, summary.get("unhotted"));
        @SuppressWarnings("unchecked")
        Map<String, Object> catalog = (Map<String, Object>) summary.get("catalog");
        assertEquals(1, catalog.get("unhotted"));
    }

    @Test
    public void catalogueDisabledLeavesCatalogueRowsAlone() {
        properties.setCatalogEnabled(false);
        existingRows(keywordRow(3, "planter", true, SearchTrendingService.CATALOG_SORT_ORDER));

        service.refresh();

        verify(candidateSource, never()).candidates();
        verify(keywordService, never()).updateById(any());
    }

    @Test
    public void thinHotRowOfAnyOriginIsUnhottedWithItsReason() {
        existingRows(
                keywordRow(6, "Gift Pack Early Access", true, 1),
                keywordRow(8, "garden", true, 100));
        when(fitChecker.check("gift pack early access")).thenReturn(thin(35, true));

        Map<String, Object> summary = service.refresh();

        List<LitemallKeyword> updates = updates();
        assertEquals(1, updates.size());
        assertEquals(6, updates.get(0).getId());
        assertEquals(false, updates.get(0).getIsHot());
        assertEquals(null, updates.get(0).getKeyword());
        verify(keywordService, never()).deleteById(any());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> reported = (List<Map<String, Object>>) summary.get("unhottedThin");
        assertEquals(1, reported.size());
        assertEquals(6, reported.get(0).get("id"));
        assertEquals("Gift Pack Early Access", reported.get(0).get("keyword"));
        assertEquals(35L, reported.get(0).get("total"));
        assertEquals(true, reported.get(0).get("relaxed"));
    }

    @Test
    public void unknownFitNeverUnhotsAnything() {
        candidates(word("planter", 30));
        when(fitChecker.check(anyString())).thenReturn(Fit.unknown());
        existingRows(
                keywordRow(1, "summer sale", true, 100),
                keywordRow(2, "dresses", true, SearchTrendingService.AUTO_SORT_ORDER),
                keywordRow(3, "planter", true, SearchTrendingService.CATALOG_SORT_ORDER));

        Map<String, Object> summary = service.refresh();

        verify(keywordService, never()).add(any());
        // The catalogue row's own term was unmeasurable, the admin row is guarded as unknown;
        // only the demand row, which nothing vouched for this run, decays as it always did.
        assertEquals(List.of(2), updates().stream().map(LitemallKeyword::getId).toList());
        assertEquals(List.of(), summary.get("unhottedThin"));
    }

    @Test
    public void supplierLegalNameIsRefusedBeforeAnySearchIsSpent() {
        properties.setTrendingMinSearches(3);
        when(statMapper.selectRange(any(), any(), anyInt()))
                .thenReturn(List.of(demand("shenzhen kagu technology co., ltd.", 4, 0)));

        Map<String, Object> summary = service.refresh();

        verify(keywordService, never()).add(any());
        verify(fitChecker, never()).check("shenzhen kagu technology co., ltd.");
        assertEquals(1, summary.get("rejectedQuality"));
    }

    @Test
    public void thinDemandQueryIsSkipped() {
        properties.setTrendingMinSearches(1);
        when(statMapper.selectRange(any(), any(), anyInt()))
                .thenReturn(List.of(demand("bedspread oddity", 9, 0), demand("planter", 5, 0)));
        when(fitChecker.check("bedspread oddity")).thenReturn(thin(26, true));

        Map<String, Object> summary = service.refresh();

        assertEquals(List.of("planter"), adds().stream().map(LitemallKeyword::getKeyword).toList());
        assertEquals(1, summary.get("skippedThin"));
    }

    @Test
    public void overlapIsASharedWholeWord() {
        assertTrue(SearchTrendingService.overlaps("garden", "garden tools"));
        assertTrue(SearchTrendingService.overlaps("garden tools", "garden"));
        assertTrue(SearchTrendingService.overlaps("planter", "planters"));
        assertTrue(SearchTrendingService.overlaps("storage box", "storage bag"));
        assertFalse(SearchTrendingService.overlaps("string lights", "flower pot"));
        assertFalse(SearchTrendingService.overlaps("garden", "gardenia"));
    }

    // ---- background run, exclusivity ----------------------------------------------------------------

    @Test
    public void summaryCountsRowsAddedThisRunAsServed() {
        candidates(phrase("garden hose", 300), word("planter", 90));
        existingRows(keywordRow(8, "garden", true, 100));
        when(fitChecker.check("garden")).thenReturn(fit(500));

        // "garden hose" shares a word with nothing selected before it; the admin row stays hot.
        Map<String, Object> summary = service.refresh();

        assertEquals(1 + adds().size(), summary.get("served"));
    }

    @Test
    public void backgroundRefreshAnswersAtOnceAndKeepsTheResultReadable() {
        List<Runnable> queued = new ArrayList<>();
        service.backgroundExecutor = queued::add;
        candidates(word("planter", 90));

        Map<String, Object> answer = service.refreshInBackground();

        assertEquals(true, answer.get("started"));
        assertTrue(((String) answer.get("message")).startsWith("Refresh started."));
        verify(keywordService, never()).add(any());
        assertEquals(null, service.lastRun().get("summary"));

        queued.get(0).run();

        assertEquals(1, adds().size());
        Map<String, Object> last = service.lastRun();
        assertEquals(false, last.get("running"));
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) last.get("summary");
        assertEquals(1, summary.get("served"));
        // The next press reports what the finished run did.
        String message = (String) service.refreshInBackground().get("message");
        assertTrue(message.contains("from the catalogue [planter]"), message);
    }

    @Test
    public void aSecondRefreshWhileOneRunsChangesNothing() {
        Map<String, Object>[] inner = new Map[2];
        when(candidateSource.candidates()).thenAnswer(invocation -> {
            // Re-entrant call while the first refresh is mid-flight.
            inner[0] = service.refresh();
            inner[1] = service.refreshInBackground();
            return List.of(word("planter", 90));
        });

        service.refresh();

        assertEquals("a refresh is already running", inner[0].get("skipped"));
        assertEquals(false, inner[1].get("started"));
        assertTrue(((String) inner[1].get("message")).startsWith("A refresh is already running"));
        assertEquals(1, adds().size());
    }

    @Test
    public void backgroundRefreshRefusesHonestlyWhenSwitchedOff() {
        properties.setEnabled(false);
        List<Runnable> queued = new ArrayList<>();
        service.backgroundExecutor = queued::add;

        Map<String, Object> answer = service.refreshInBackground();

        assertEquals(false, answer.get("started"));
        assertTrue(queued.isEmpty());
    }
}
