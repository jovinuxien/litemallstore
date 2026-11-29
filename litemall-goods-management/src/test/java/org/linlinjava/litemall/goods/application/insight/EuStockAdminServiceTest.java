package org.linlinjava.litemall.goods.application.insight;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.service.LitemallCjProductService;
import org.linlinjava.litemall.goods.application.goods.WarehouseOriginService;
import org.linlinjava.litemall.goods.application.goods.WarehouseOriginService.EuReading;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The admin EU-stock flag: only a measured, non-zero reading is a row; "never checked" and
 * "checked, none" stay apart in the totals and never appear in the list.
 */
public class EuStockAdminServiceTest {

    private LitemallCjProductService cjRows;
    private WarehouseOriginService origins;
    private EuStockAdminService service;
    private List<Map<String, Object>> onSale;

    @BeforeEach
    void setUp() {
        cjRows = mock(LitemallCjProductService.class);
        origins = mock(WarehouseOriginService.class);
        onSale = new ArrayList<>();
        when(cjRows.onSaleDeliverabilityRows()).thenReturn(onSale);
        when(origins.euCountriesOf(any())).thenReturn(List.of());
        when(origins.euCountriesOf("CN,DE")).thenReturn(List.of("DE"));
        service = new EuStockAdminService(cjRows, origins);
    }

    private void row(int goodsId, Integer euUnits, String warehouses) {
        Map<String, Object> r = new HashMap<>();
        r.put("goodsId", goodsId);
        r.put("name", "Goods " + goodsId);
        r.put("picUrl", "/p" + goodsId + ".jpg");
        r.put("retailPrice", new BigDecimal("19.90"));
        r.put("euStockNum", euUnits);
        r.put("warehouseCountries", warehouses);
        r.put("enrichedTime", LocalDateTime.of(2026, 11, 28, 3, 31));
        onSale.add(r);
    }

    @Test
    @SuppressWarnings("unchecked")
    void listsOnlyMeasuredEuStockMostUnitsFirst() {
        row(1, 20, "CN,DE");
        row(2, null, null);   // never checked
        row(3, 0, "CN");      // checked, none
        row(4, 230, "CN,DE");

        Map<String, Object> report = service.report(null, null);
        List<Map<String, Object>> list = (List<Map<String, Object>>) report.get("list");

        assertEquals(List.of(4, 1), list.stream().map(m -> m.get("goodsId")).toList());
        assertEquals(230, list.get(0).get("euUnits"));
        assertEquals(List.of("DE"), list.get(0).get("euCountries"));
        assertEquals("2026-11-28 03:31", list.get(0).get("checkedAt"));
        Map<String, Object> totals = (Map<String, Object>) report.get("totals");
        assertEquals(4L, totals.get("onSale"));
        assertEquals(3L, totals.get("checked"));
        assertEquals(2, totals.get("euStocked"));
        assertEquals(2, report.get("total"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void pagesTheList() {
        for (int i = 1; i <= 5; i++) {
            row(i, 10 * i, "CN,DE");
        }
        Map<String, Object> second = service.report(2, 2);
        List<Map<String, Object>> list = (List<Map<String, Object>>) second.get("list");
        assertEquals(List.of(3, 2), list.stream().map(m -> m.get("goodsId")).toList());
        assertEquals(3, second.get("pages"));
        assertEquals(5, second.get("total"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void anEmptyCatalogueIsAnEmptyListNotAnError() {
        Map<String, Object> report = service.report(null, null);
        assertEquals(List.of(), report.get("list"));
        assertEquals(0, report.get("pages"));
        assertEquals(0L, ((Map<String, Object>) report.get("totals")).get("checked"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void perGoodsFlagHasRowsOnlyForMeasuredGoodsAndSurvivesOneBadRow() {
        when(origins.measuredEuStock(any())).thenReturn(Optional.empty());
        when(origins.measuredEuStock(10)).thenReturn(Optional.of(new EuReading(230, List.of("DE"))));
        when(origins.measuredEuStock(11)).thenThrow(new IllegalStateException("boom"));
        when(origins.measuredEuStock(13)).thenReturn(Optional.of(new EuReading(5, List.of())));

        List<Map<String, Object>> list = (List<Map<String, Object>>) service.forGoods(List.of(10, 11, 12, 13, 10)).get("list");

        assertEquals(2, list.size());
        assertEquals(10, list.get(0).get("goodsId"));
        assertEquals(230, list.get(0).get("euUnits"));
        assertEquals(List.of("DE"), list.get(0).get("euCountries"));
        assertEquals(13, list.get(1).get("goodsId"));
    }

    @Test
    void perGoodsFlagRefusesMoreThanTheCap() {
        List<Integer> ids = new ArrayList<>();
        for (int i = 1; i <= EuStockAdminService.MAX_IDS + 1; i++) {
            ids.add(i);
        }
        assertThrows(IllegalArgumentException.class, () -> service.forGoods(ids));
    }
}
