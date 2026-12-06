package org.linlinjava.litemall.goods.application.quota;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import org.linlinjava.litemall.goods.infrastructure.configuration.DeliverabilityProperties;
import org.linlinjava.litemall.goods.infrastructure.configuration.InventoryFlowProperties;
import org.linlinjava.litemall.goods.infrastructure.configuration.LitemallGoodsProperties;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Fill, revert, trim and segment edits. Cap 1,000; men = 50% (target 500, margin 2.5),
 * boys = 40% (target 400). Price floor 5.00.
 */
public class CatalogQuotaServiceTest {

    private CatalogQuotaMapper mapper;
    private LitemallRetireCandidateMapper retireMapper;
    private LitemallCategoryService categoryService;
    private InventoryFlowProperties properties;
    private QuotaSegments segments;
    private CatalogQuotaService service;

    @BeforeEach
    public void setUp() {
        mapper = mock(CatalogQuotaMapper.class);
        retireMapper = mock(LitemallRetireCandidateMapper.class);
        when(mapper.selectAll()).thenReturn(QuotaFixtures.menAndBoys());
        when(mapper.countCjByCategory()).thenReturn(List.of(
                QuotaFixtures.count(11, 900, 498), QuotaFixtures.count(211, 50, 10),
                QuotaFixtures.count(91, 300, 40)));
        properties = QuotaFixtures.properties(true, 1000);
        categoryService = QuotaFixtures.tree();
        segments = new QuotaSegments(mapper, categoryService, properties);
        LitemallGoodsProperties goodsProperties = new LitemallGoodsProperties();
        goodsProperties.setPriceFloor(new BigDecimal("5.00"));
        CategoryMarginResolver marginResolver = mock(CategoryMarginResolver.class);
        when(marginResolver.globalMargin()).thenReturn(new BigDecimal("1.25"));
        when(marginResolver.effectiveForRoot(any())).thenReturn(new BigDecimal("1.25"));
        service = new CatalogQuotaService(mapper, retireMapper, categoryService, segments,
                new QuotaAdmission(segments, mapper, properties), marginResolver, properties,
                goodsProperties, new DeliverabilityProperties(), mock(SearchReindexService.class),
                mock(SitemapService.class), mock(CategoryInsightCache.class));
    }

    /** An off-sale men's good that passes every check: cost 12, stored retail 30 = 12 x 2.5. */
    private static Map<String, Object> good(int id) {
        Map<String, Object> row = new HashMap<>();
        row.put("goodsId", id);
        row.put("categoryId", 11);
        row.put("name", "Shirt " + id);
        row.put("cost", new BigDecimal("12.00"));
        row.put("retailPrice", new BigDecimal("30.00"));
        row.put("listedNum", 0L);
        row.put("stockTotal", new BigDecimal("10"));
        row.put("euStockNum", null);
        row.put("warehouseCountries", null);
        row.put("productType", null);
        row.put("delistedStrikes", 0);
        row.put("mirrorGone", 0);
        row.put("retired", 0);
        return row;
    }

    private static Map<String, Object> with(Map<String, Object> row, String key, Object value) {
        row.put(key, value);
        return row;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(CatalogQuotaService.Result result) {
        assertNull(result.error(), result.error());
        return result.data();
    }

    // ---- status ----------------------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    public void statusMeasuresEverySegmentAgainstItsTarget() {
        Map<String, Object> status = service.status();
        assertEquals(1000, status.get("cap"));
        assertEquals(548L, status.get("onSale"));
        assertEquals(452L, status.get("headroom"));
        assertEquals(40L, status.get("unassignedOnSale"));
        assertEquals(0, new BigDecimal("10").compareTo((BigDecimal) status.get("reservePct")));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) status.get("segments");
        Map<String, Object> men = rows.get(0);
        assertEquals("men", men.get("key"));
        assertEquals(500, men.get("target"));
        assertEquals(498L, men.get("onSale"));
        assertEquals(900L, men.get("mirrored"));
        assertEquals("on_target", men.get("status"));
        assertEquals(2L, men.get("room"));
        assertEquals("under", rows.get(1).get("status"));
        assertEquals(new BigDecimal("1.25"), rows.get(1).get("effectiveMargin"),
                "boys' row sets no margin, so the category margin is shown");
    }

    // ---- fill ------------------------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    public void fillDryRunCountsEveryReasonAGoodIsLeftOutAndChangesNothing() {
        List<Map<String, Object>> rows = new ArrayList<>(List.of(
                good(1),
                with(good(2), "retired", 1),
                with(good(3), "mirrorGone", 1),
                with(good(4), "cost", BigDecimal.ZERO),
                with(good(5), "stockTotal", new BigDecimal("0")),
                with(with(good(6), "cost", new BigDecimal("1.00")), "retailPrice", new BigDecimal("2.50")),
                with(good(7), "retailPrice", new BigDecimal("15.00")),
                with(with(good(8), "productType", "SUPPLIER_SHIPPED_PRODUCT"), "warehouseCountries", "US"),
                with(good(9), "delistedStrikes", 1)));
        when(mapper.selectSegmentGoods(anyList(), eq(false), anyInt())).thenReturn(rows);

        Map<String, Object> out = data(service.fill("men", null, false, true));

        assertEquals(1, out.get("eligible"));
        assertEquals(1, out.get("chosen"));
        Map<String, Integer> leftOut = (Map<String, Integer>) out.get("leftOut");
        assertEquals(1, leftOut.get("retired by an earlier decision"));
        assertEquals(1, leftOut.get("no longer in the CJ mirror"));
        assertEquals(1, leftOut.get("cost not captured"));
        assertEquals(1, leftOut.get("out of stock"));
        assertEquals(1, leftOut.get("below the price floor"));
        assertEquals(1, leftOut.get("price not yet at the segment margin (waits for the nightly reprice)"));
        assertEquals(2, leftOut.get("cannot be delivered to the countries we sell to"),
                "US-only supplier stock has no lane to us; a product CJ removed has nothing to ship");
        verify(mapper, never()).setOnSale(anyList(), anyBoolean());
        verify(mapper, never()).insertFillBatch(anyString(), anyString(), anyList());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void fillTakesTheBestGoodsUpToTheSegmentsRoomAndWritesTheAuditFirst() {
        // room is 2 (498 of 500). Three eligible: Europe-stocked, China, US-only ordinary product.
        List<Map<String, Object>> rows = List.of(
                with(with(good(30), "warehouseCountries", "US"), "productType", "ORDINARY_PRODUCT"),
                with(good(20), "warehouseCountries", "CN"),
                with(with(good(10), "euStockNum", 40), "warehouseCountries", "DE"));
        when(mapper.selectSegmentGoods(anyList(), eq(false), anyInt())).thenReturn(rows);
        when(mapper.setOnSale(anyList(), eq(true))).thenReturn(2);

        Map<String, Object> out = data(service.fill("men", null, false, false));

        assertEquals(2L, out.get("room"));
        assertEquals(2, out.get("chosen"));
        assertEquals(2, out.get("putOnSale"));
        assertNotNull(out.get("batchId"));
        ArgumentCaptor<List<Integer>> ids = ArgumentCaptor.forClass(List.class);
        InOrder order = inOrder(mapper);
        order.verify(mapper).insertFillBatch(anyString(), eq("men"), anyList());
        order.verify(mapper).setOnSale(ids.capture(), eq(true));
        assertEquals(List.of(10, 20), ids.getValue(), "Europe first, China second; the US-only one waits");
        Map<String, Long> origin = (Map<String, Long>) out.get("chosenByOrigin");
        assertEquals(1L, origin.get("europe"));
        assertEquals(1L, origin.get("chinaOrNotKnown"));
    }

    @Test
    public void borrowingLetsASegmentGoPastItsTargetUpToTheCap() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 1; i <= 600; i++) {
            rows.add(good(i));
        }
        when(mapper.selectSegmentGoods(anyList(), eq(false), anyInt())).thenReturn(rows);
        assertEquals(2, data(service.fill("men", null, false, true)).get("chosen"));
        assertEquals(452, data(service.fill("men", null, true, true)).get("chosen"),
                "everything still free under the cap of 1,000");
        assertEquals(100, data(service.fill("men", 100, true, true)).get("chosen"));
    }

    @Test
    public void aBoysFillLeavesGirlsTitlesOut() {
        Map<String, Object> boy = with(with(good(1), "categoryId", 211), "name", "Boys Hoodie");
        Map<String, Object> girl = with(with(good(2), "categoryId", 211), "name", "Girls Skirt");
        // boys' row sets no margin: the category margin (1.25) prices it — 12 x 1.25 = 15.00
        boy.put("retailPrice", new BigDecimal("15.00"));
        girl.put("retailPrice", new BigDecimal("15.00"));
        when(mapper.selectSegmentGoods(anyList(), eq(false), anyInt())).thenReturn(List.of(boy, girl));
        Map<String, Object> out = data(service.fill("boys", null, false, true));
        assertEquals(1, out.get("chosen"));
        assertEquals(1, ((Map<?, ?>) out.get("leftOut")).get("title excluded by the segment"));
    }

    @Test
    public void aRealFillIsRefusedWhileTheModelIsSwitchedOff() {
        properties.setQuotaEnabled(false);
        CatalogQuotaService.Result result = service.fill("men", null, false, false);
        assertEquals(402, result.errno());
        assertTrue(result.error().contains("switched off"), result.error());
        verify(mapper, never()).setOnSale(anyList(), anyBoolean());
        assertEquals(402, service.fill("nope", null, false, true).errno());
    }

    @Test
    public void revertTakesBackOnlyWhatTheBatchPutOnSale() {
        when(mapper.selectFillBatchGoods("f1")).thenReturn(List.of(10, 20));
        when(mapper.setOnSale(List.of(10, 20), false)).thenReturn(2);
        Map<String, Object> out = data(service.revertFill("f1"));
        assertEquals(2, out.get("takenOffSale"));
        verify(mapper).markFillReverted("f1");
        when(mapper.selectFillBatchGoods("gone")).thenReturn(List.of());
        assertEquals(402, service.revertFill("gone").errno());
        assertEquals(402, service.revertFill(" ").errno());
    }

    // ---- trim ------------------------------------------------------------------------------

    private List<Map<String, Object>> onSaleMen() {
        return List.of(
                with(with(good(1), "euStockNum", 5), "warehouseCountries", "DE"),
                with(good(2), "warehouseCountries", "CN"),
                with(with(good(3), "warehouseCountries", "US"), "productType", "ORDINARY_PRODUCT"),
                with(with(good(4), "productType", "SUPPLIER_SHIPPED_PRODUCT"), "warehouseCountries", "US"),
                with(good(5), "delistedStrikes", 2));
    }

    @Test
    public void trimDryRunStagesNothing() {
        when(mapper.selectSegmentGoods(anyList(), eq(true), anyInt())).thenReturn(onSaleMen());
        Map<String, Object> out = data(service.trim("men", 2, null, true));
        assertEquals(5L, out.get("onSale"));
        assertEquals(2, out.get("keep"));
        assertEquals(3, out.get("toStage"));
        verify(retireMapper, never()).insertApprovedBatch(anyList());
    }

    @Test
    public void trimStagesTheWorstGoodsAsApprovedRetirementsCarryingTheQuotaMarker() {
        when(mapper.selectSegmentGoods(anyList(), eq(true), anyInt())).thenReturn(onSaleMen());
        LocalDate when = LocalDate.now().plusDays(1);
        Map<String, Object> out = data(service.trim("men", 2, when, false));
        assertEquals(3, out.get("submitted"));
        ArgumentCaptor<List<LitemallRetireCandidate>> batch = ArgumentCaptor.forClass(List.class);
        verify(retireMapper).insertApprovedBatch(batch.capture());
        List<Integer> staged = batch.getValue().stream().map(LitemallRetireCandidate::getGoodsId).toList();
        assertEquals(List.of(5, 4, 3), staged,
                "removed from CJ first, then undeliverable, then US-only; Europe and China stay");
        LitemallRetireCandidate first = batch.getValue().get(0);
        assertTrue(first.getReasons().contains(CatalogQuotaService.REASON_MARKER), first.getReasons());
        assertEquals(when, first.getExecuteOn());
        assertEquals(LocalDate.now(), first.getDay());
    }

    @Test
    public void trimDefaultsToTheSegmentsTargetAndStagesNothingAtOrUnderIt() {
        when(mapper.selectSegmentGoods(anyList(), eq(true), anyInt())).thenReturn(onSaleMen());
        Map<String, Object> out = data(service.trim("men", null, null, false));
        assertEquals(500, out.get("keep"));
        assertEquals(0, out.get("toStage"));
        verify(retireMapper, never()).insertApprovedBatch(anyList());
    }

    @Test
    public void trimUnassignedStagesGoodsThatBelongToNoSegment() {
        Map<String, Object> a = new HashMap<>(Map.of("goodsId", 901, "categoryId", 91));
        Map<String, Object> b = new HashMap<>(Map.of("goodsId", 902, "categoryId", 91));
        when(mapper.selectOnSaleOutside(anyList(), anyInt())).thenReturn(List.of(a, b));
        Map<String, Object> out = data(service.trim(CatalogQuotaService.UNASSIGNED, null, null, false));
        assertEquals(2, out.get("submitted"));
        ArgumentCaptor<List<Integer>> known = ArgumentCaptor.forClass(List.class);
        verify(mapper).selectOnSaleOutside(known.capture(), anyInt());
        assertTrue(known.getValue().containsAll(List.of(1, 11, 12, 31, 311, 21, 211)), known.getValue().toString());
        assertFalse(known.getValue().contains(312));
    }

    @Test
    public void aRealTrimIsRefusedWhileTheModelIsSwitchedOff() {
        properties.setQuotaEnabled(false);
        assertEquals(402, service.trim("men", 2, null, false).errno());
        verify(retireMapper, never()).insertApprovedBatch(anyList());
    }

    // ---- edits -----------------------------------------------------------------------------

    private void existing(String key) {
        for (LitemallCatalogQuota row : QuotaFixtures.menAndBoys()) {
            if (row.getSegKey().equals(key)) {
                when(mapper.selectByKey(key)).thenReturn(row);
            }
        }
    }

    @Test
    public void sharesOfTheEnabledSegmentsMayNotPassOneHundred() {
        existing("men");
        CatalogQuotaService.SegmentPatch patch = new CatalogQuotaService.SegmentPatch();
        patch.sharePct = new BigDecimal("61");
        CatalogQuotaService.Result result = service.update("men", patch);
        assertEquals(402, result.errno());
        assertTrue(result.error().contains("101%"), result.error());
        verify(mapper, never()).updateByKey(any());
        patch.sharePct = new BigDecimal("60");
        assertNull(service.update("men", patch).error());
        verify(mapper).updateByKey(any());
    }

    @Test
    public void editsAreValidatedFieldByField() {
        existing("men");
        CatalogQuotaService.SegmentPatch margin = new CatalogQuotaService.SegmentPatch();
        margin.margin = new BigDecimal("3.5");
        assertEquals(402, service.update("men", margin).errno());
        CatalogQuotaService.SegmentPatch category = new CatalogQuotaService.SegmentPatch();
        category.categoryIds = List.of(1, 777);
        when(categoryService.findById(1)).thenReturn(new LitemallCategory());
        CatalogQuotaService.Result result = service.update("men", category);
        assertEquals(402, result.errno());
        assertTrue(result.error().contains("777"), result.error());
        CatalogQuotaService.SegmentPatch terms = new CatalogQuotaService.SegmentPatch();
        terms.excludeTitleTerms = List.of("girl", " ");
        assertEquals(402, service.update("men", terms).errno());
        assertEquals(402, service.update("nope", new CatalogQuotaService.SegmentPatch()).errno());
        verify(mapper, never()).updateByKey(any());
    }

    @Test
    public void aValidEditIsStoredAsJsonLists() {
        existing("boys");
        when(categoryService.findById(anyInt())).thenReturn(new LitemallCategory());
        CatalogQuotaService.SegmentPatch patch = new CatalogQuotaService.SegmentPatch();
        patch.categoryIds = List.of(21, 21, 22);
        patch.keepTitleTerms = List.of("boy", "unisex");
        patch.margin = new BigDecimal("2.5");
        Map<String, Object> out = data(service.update("boys", patch));
        ArgumentCaptor<LitemallCatalogQuota> change = ArgumentCaptor.forClass(LitemallCatalogQuota.class);
        verify(mapper).updateByKey(change.capture());
        assertEquals("[21,22]", change.getValue().getCategoryIds());
        assertEquals("[\"boy\",\"unisex\"]", change.getValue().getKeepTitleTerms());
        assertNull(change.getValue().getSharePct(), "fields that were not sent are not written");
        assertTrue(String.valueOf(out.get("note")).contains("nightly"));
    }
}
