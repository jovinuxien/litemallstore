package org.linlinjava.litemall.goods.application.search;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.domain.LitemallCategory;
import org.linlinjava.litemall.db.domain.LitemallGoods;
import org.linlinjava.litemall.db.service.LitemallCategoryService;
import org.linlinjava.litemall.db.service.LitemallGoodsService;
import org.linlinjava.litemall.goods.application.goods.CatalogGoodsCountService;
import org.linlinjava.litemall.goods.infrastructure.configuration.LitemallSearchStatsProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class CatalogKeywordCandidateSourceTest {

    private CatalogGoodsCountService countService;
    private LitemallCategoryService categoryService;
    private LitemallGoodsService goodsService;
    private LitemallSearchStatsProperties properties;
    private CatalogKeywordCandidateSource source;

    @BeforeEach
    public void setUp() {
        countService = mock(CatalogGoodsCountService.class);
        categoryService = mock(LitemallCategoryService.class);
        goodsService = mock(LitemallGoodsService.class);
        properties = new LitemallSearchStatsProperties();
        properties.setCatalogMinTitleFrequency(2);
        source = new CatalogKeywordCandidateSource(countService, categoryService, goodsService, properties);
        when(countService.countsByRoot()).thenReturn(Map.of());
        when(categoryService.queryL1()).thenReturn(List.of());
        titles();
    }

    private static LitemallCategory category(int id, String name) {
        LitemallCategory category = new LitemallCategory();
        category.setId(id);
        category.setName(name);
        return category;
    }

    private static LitemallGoods goods(String name, boolean onSale) {
        LitemallGoods goods = new LitemallGoods();
        goods.setName(name);
        goods.setIsOnSale(onSale);
        return goods;
    }

    private List<String> texts() {
        return source.candidates().stream().map(CatalogKeywordCandidateSource.Candidate::text).toList();
    }

    private void titles(String... names) {
        List<LitemallGoods> page = new ArrayList<>();
        for (String name : names) {
            page.add(goods(name, true));
        }
        when(goodsService.querySelective(isNull(), isNull(), isNull(), eq(1), anyInt(), anyString(), anyString()))
                .thenReturn(page);
    }

    @Test
    public void tokensAreLowercaseLetterRunsOfThreeOrMore() {
        assertEquals(List.of("led", "string", "lights"),
                CatalogKeywordCandidateSource.tokens("LED String-Lights 5m, x2 (IP65)"));
        assertEquals(List.of(), CatalogKeywordCandidateSource.tokens(null));
    }

    @Test
    public void aStopWordIsDroppedAndBreaksAdjacency() {
        Set<String> terms = CatalogKeywordCandidateSource.termsOf(
                "Garden Hose with Spray Nozzle", CatalogKeywordCandidateSource.defaultStopWords());
        assertTrue(terms.containsAll(Set.of("garden", "hose", "spray", "nozzle", "garden hose", "spray nozzle")));
        assertFalse(terms.contains("with"));
        assertFalse(terms.contains("hose spray"));
    }

    @Test
    public void frequencyCountsTitlesNotOccurrences() {
        // "planter" appears three times but in one title only — below the minimum of two.
        titles("Planter planter planter", "Garden Hose 10m", "Garden Hose 20m");

        assertEquals(List.of("garden hose", "garden", "hose"), texts());
        CatalogKeywordCandidateSource.Candidate pair = source.candidates().get(0);
        assertEquals(2L, pair.supply());
        assertEquals(CatalogKeywordCandidateSource.Kind.PHRASE, pair.kind());
        assertEquals(CatalogKeywordCandidateSource.Kind.WORD, source.candidates().get(1).kind());
    }

    @Test
    public void offSaleTitlesAreIgnored() {
        when(goodsService.querySelective(isNull(), isNull(), isNull(), eq(1), anyInt(), anyString(), anyString()))
                .thenReturn(List.of(goods("Garden Hose", true), goods("Garden Hose", false),
                        goods("Bird Feeder", false), goods("Bird Feeder", false)));

        assertEquals(List.of(), texts());
    }

    @Test
    public void scanLimitIsSplitBetweenWordPairsAndWords() {
        properties.setCatalogCandidateScanLimit(2);
        titles("Hose reel", "Hose reel", "Hose clamp", "Hose clamp", "Hose clamp", "Bird feeder", "Bird feeder");

        // One pair and one word survive: the most frequent of each, pairs listed first.
        assertEquals(List.of("hose clamp", "hose"), texts());
    }

    @Test
    public void extraStopWordsFromConfigApply() {
        properties.setCatalogStopWords("hose, reel");
        titles("Hose reel", "Hose reel");

        assertEquals(List.of(), texts());
    }

    @Test
    public void categoryNamesComeOnlyFromPopulatedRootsAndChildren() {
        when(countService.countsByRoot()).thenReturn(Map.of(1, 500L, 2, 0L));
        when(categoryService.queryL1()).thenReturn(List.of(
                category(1, "Home, Garden & Furniture"), category(2, "Women's Clothing")));
        when(categoryService.queryByPid(1)).thenReturn(List.of(
                category(11, "Garden Supplies"), category(12, "Cross-Stitch"), category(13, "Festive & Party Supplies")));
        when(countService.countOnSaleInSubtree(13)).thenReturn(900L);
        when(countService.countOnSaleInSubtree(11)).thenReturn(40L);
        when(countService.countOnSaleInSubtree(12)).thenReturn(0L);

        // "home" is a stop word on its own and "supplies" stays inside its phrase.
        // "festive" alone is a stop word; "party supplies" is the usable part of that name.
        assertEquals(List.of("garden", "furniture", "garden supplies", "party supplies"), texts());
        CatalogKeywordCandidateSource.Candidate child = source.candidates().get(2);
        assertEquals(40L, child.supply());
        assertEquals(CatalogKeywordCandidateSource.Kind.CATEGORY, child.kind());
        assertEquals(500L, source.candidates().get(0).supply());
    }

    @Test
    public void emptyCatalogueYieldsNothing() {
        assertEquals(List.of(), texts());
    }
}
