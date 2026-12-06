package org.linlinjava.litemall.goods.application.quota;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.dao.CatalogQuotaMapper;
import org.linlinjava.litemall.goods.infrastructure.configuration.InventoryFlowProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The report: rows mapped to segments by category, folded into periods; works with the model off. */
public class QuotaPerformanceServiceTest {

    private static final LocalDate TODAY = LocalDate.parse("2026-12-06");

    private CatalogQuotaMapper mapper;
    private QuotaPerformanceService service;

    @BeforeEach
    public void setUp() {
        mapper = mock(CatalogQuotaMapper.class);
        when(mapper.selectAll()).thenReturn(QuotaFixtures.menAndBoys());
        InventoryFlowProperties properties = QuotaFixtures.properties(false, 1000);
        service = new QuotaPerformanceService(mapper, QuotaFixtures.segments(mapper, properties));
    }

    private static Map<String, Object> sale(String day, int category, long units, String revenue,
                                            long costed, String profit) {
        Map<String, Object> row = new HashMap<>();
        row.put("day", java.sql.Date.valueOf(day));
        row.put("categoryId", category);
        row.put("units", new BigDecimal(units));
        row.put("revenue", new BigDecimal(revenue));
        row.put("costedUnits", new BigDecimal(costed));
        row.put("grossProfit", profit == null ? null : new BigDecimal(profit));
        return row;
    }

    private static Map<String, Object> event(String day, int category, String type, long n) {
        Map<String, Object> row = new HashMap<>();
        row.put("day", day);
        row.put("categoryId", category);
        row.put("eventType", type);
        row.put("n", n);
        return row;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> segment(Map<String, Object> data, String key) {
        for (Map<String, Object> row : (List<Map<String, Object>>) data.get("segments")) {
            if (key.equals(row.get("key"))) {
                return row;
            }
        }
        throw new AssertionError("no segment " + key);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void salesViewsAndCartAddsLandInTheirSegmentAndPeriod() {
        when(mapper.selectSalesByDayCategory(any(), any())).thenReturn(List.of(
                sale("2026-12-01", 11, 3, "90.00", 3, "54.00"),
                sale("2026-12-02", 311, 1, "20.00", 0, null),
                sale("2026-11-25", 211, 2, "30.00", 2, "6.00"),
                sale("2026-12-03", 91, 7, "70.00", 7, "14.00"),
                sale("2026-12-03", 312, 1, "9.00", 0, null)));
        when(mapper.selectEventsByDayCategory(any(), any())).thenReturn(List.of(
                event("2026-12-01", 12, "view_item", 50), event("2026-12-01", 12, "add_to_cart", 5)));
        Map<String, Object> foot = new HashMap<>(Map.of("day", LocalDate.parse("2026-12-04"), "categoryId", 11, "n", 2L));
        when(mapper.selectFootprintsByDayCategory(any(), any())).thenReturn(List.of(foot));

        CatalogQuotaService.Result result = service.performance(
                LocalDate.parse("2026-11-23"), LocalDate.parse("2026-12-06"), "week", TODAY);
        assertNull(result.error());
        Map<String, Object> data = result.data();
        assertEquals(List.of("2026-11-23", "2026-11-30"), data.get("periods"));

        Map<String, Object> men = segment(data, "men");
        Map<String, Object> totals = (Map<String, Object>) men.get("totals");
        assertEquals(4L, totals.get("units"));
        assertEquals(new BigDecimal("110.00"), totals.get("revenue"));
        assertEquals(new BigDecimal("54.00"), totals.get("grossProfit"));
        assertEquals(3L, totals.get("costedUnits"));
        assertEquals(50L, totals.get("views"));
        assertEquals(5L, totals.get("addToCart"));
        assertEquals(2L, totals.get("signedInViews"));
        assertEquals("2026-11-30", men.get("bestPeriod"));
        List<Map<String, Object>> periods = (List<Map<String, Object>>) men.get("periods");
        assertEquals(0L, periods.get(0).get("units"));
        assertEquals(4L, periods.get(1).get("units"));

        assertEquals("2026-11-23", segment(data, "boys").get("bestPeriod"));
        Map<String, Object> rest = (Map<String, Object>) segment(data, "unassigned").get("totals");
        assertEquals(8L, rest.get("units"), "category 91 and the excluded girls' bags leaf 312");
        assertEquals(List.of("men", "boys"), data.get("rankedByUnits"));
    }

    @Test
    public void defaultsAreTheLastTwelvePeriodsUpToToday() {
        Map<String, Object> week = service.performance(null, null, null, TODAY).data();
        assertEquals("week", week.get("bucket"));
        assertEquals("2026-09-14", week.get("from"));
        assertEquals("2026-12-06", week.get("to"));
        assertEquals(12, ((List<?>) week.get("periods")).size());
        Map<String, Object> month = service.performance(null, null, "month", TODAY).data();
        assertEquals("2026-01-01", month.get("from"));
        assertEquals(12, ((List<?>) month.get("periods")).size());
    }

    @Test
    public void theQueriesCoverWholeDaysBothEndsInclusive() {
        service.performance(LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-06"), "month", TODAY);
        verify(mapper).selectSalesByDayCategory(LocalDateTime.parse("2026-12-01T00:00:00"),
                LocalDateTime.parse("2026-12-07T00:00:00"));
    }

    @Test
    public void badInputIsRefusedBeforeAnyQuery() {
        assertEquals(402, service.performance(null, null, "day", TODAY).errno());
        assertEquals(402, service.performance(LocalDate.parse("2026-12-07"),
                LocalDate.parse("2026-12-06"), null, TODAY).errno());
        CatalogQuotaService.Result tooLong = service.performance(LocalDate.parse("2020-01-01"), null, null, TODAY);
        assertEquals(402, tooLong.errno());
        assertTrue(tooLong.error().contains("800"), tooLong.error());
        verify(mapper, never()).selectSalesByDayCategory(any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void nothingSoldGivesZerosAndUnknownProfitNotAnError() {
        Map<String, Object> data = service.performance(null, null, null, TODAY).data();
        Map<String, Object> totals = (Map<String, Object>) segment(data, "men").get("totals");
        assertEquals(0L, totals.get("units"));
        assertEquals(new BigDecimal("0.00"), totals.get("revenue"));
        assertNull(totals.get("grossProfit"));
        assertNull(segment(data, "men").get("bestPeriod"));
        assertEquals(List.of(), data.get("rankedByUnits"));
    }
}
