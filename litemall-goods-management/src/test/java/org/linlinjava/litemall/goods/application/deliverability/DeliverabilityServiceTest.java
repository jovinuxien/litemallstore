package org.linlinjava.litemall.goods.application.deliverability;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.dao.LitemallRetireCandidateMapper;
import org.linlinjava.litemall.db.domain.LitemallRetireCandidate;
import org.linlinjava.litemall.db.service.LitemallCjProductService;
import org.linlinjava.litemall.goods.infrastructure.configuration.DeliverabilityProperties;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The report must not lie by omission (unknown is its own bucket, coverage ships with the
 * totals) and the proposal step must never take anything off sale by itself or overrule an
 * administrator's earlier decision.
 */
public class DeliverabilityServiceTest {

    private LitemallCjProductService store;
    private LitemallRetireCandidateMapper retireMapper;
    private DeliverabilityService service;

    @BeforeEach
    public void setUp() {
        store = mock(LitemallCjProductService.class);
        retireMapper = mock(LitemallRetireCandidateMapper.class);
        service = new DeliverabilityService(store, retireMapper, new DeliverabilityProperties(), new ObjectMapper());
    }

    private static Map<String, Object> row(int id, String price, String type, String warehouses,
                                           Integer euStock, int strikes) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("goodsId", id);
        m.put("name", "Goods " + id);
        m.put("picUrl", "/_cdn/cf/" + id + ".jpg");
        m.put("retailPrice", new BigDecimal(price));
        m.put("pid", "pid-" + id);
        m.put("productType", type);
        m.put("warehouseCountries", warehouses);
        m.put("euStockNum", euStock);
        m.put("packingWeightG", 500);
        m.put("delistedStrikes", strikes);
        m.put("enrichedTime", java.time.LocalDateTime.of(2026, 11, 20, 3, 31));
        return m;
    }

    /** One of each: deliverable, US-undeliverable (cheap + dear), DE-restricted, removed, unknown. */
    private List<Map<String, Object>> catalogue() {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(row(1, "19.00", "ORDINARY_PRODUCT", "CN", 0, 0));
        rows.add(row(2, "30.00", "SUPPLIER_SHIPPED_PRODUCT", "US", 0, 0));
        rows.add(row(3, "250.00", "SUPPLIER_SHIPPED_PRODUCT", "US", 0, 0));
        rows.add(row(4, "80.00", "SUPPLIER_SHIPPED_PRODUCT", "DE", 20, 0));
        rows.add(row(5, "12.00", "ORDINARY_PRODUCT", "CN", 0, 2));
        rows.add(row(6, "9.00", null, null, null, 0));
        return rows;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> report) {
        return (List<Map<String, Object>>) report.get("list");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> totals(Map<String, Object> report) {
        return (Map<String, Object>) report.get("totals");
    }

    @Test
    public void totalsKeepUnknownApartAndShipTheCoverage() {
        when(store.onSaleDeliverabilityRows()).thenReturn(catalogue());

        Map<String, Object> totals = totals(service.report(null, null, null));

        assertEquals(6, totals.get("onSale"));
        assertEquals(5, totals.get("classified"));
        assertEquals(83.33, totals.get("coveragePct"));
        assertEquals(1, totals.get("deliverable"));
        assertEquals(2, totals.get("undeliverable"));
        assertEquals(1, totals.get("restricted"));
        assertEquals(1, totals.get("removed"));
        assertEquals(1, totals.get("unknown"));
    }

    @Test
    public void defaultListIsTheProblemsWorstAndDearestFirst() {
        when(store.onSaleDeliverabilityRows()).thenReturn(catalogue());

        Map<String, Object> report = service.report("", null, null);
        List<Map<String, Object>> list = list(report);

        assertEquals(List.of(3, 2, 5, 4), list.stream().map(r -> r.get("goodsId")).toList());
        assertEquals(4, report.get("total"));
        Map<String, Object> first = list.get(0);
        assertEquals("undeliverable", first.get("status"));
        assertEquals(List.of("US"), first.get("warehouseCountries"));
        assertEquals(List.of("SE", "DE", "DK", "FR"), first.get("notDeliverableTo"));
        assertEquals("2026-11-20 03:31", first.get("enrichedTime"));
    }

    @Test
    public void statusFilterAndPaging() {
        when(store.onSaleDeliverabilityRows()).thenReturn(catalogue());

        Map<String, Object> report = service.report("undeliverable", 2, 1);

        assertEquals(List.of(2), list(report).stream().map(r -> r.get("goodsId")).toList());
        assertEquals(2, report.get("total"));
        assertEquals(2, report.get("pages"));
        assertEquals(List.of(4), list(service.report("RESTRICTED", null, null)).stream()
                .map(r -> r.get("goodsId")).toList());
    }

    @Test
    public void unknownStatusIsRefused() {
        when(store.onSaleDeliverabilityRows()).thenReturn(catalogue());
        assertThrows(IllegalArgumentException.class, () -> service.report("broken", null, null));
    }

    @Test
    public void emptyCatalogueStatesNoCoverageRatherThanZero() {
        when(store.onSaleDeliverabilityRows()).thenReturn(List.of());
        Map<String, Object> report = service.report(null, null, null);
        assertNull(totals(report).get("coveragePct"));
        assertEquals(0, report.get("total"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void blockedOriginsAreCounted() {
        when(store.onSaleDeliverabilityRows()).thenReturn(catalogue());
        List<Map<String, Object>> origins =
                (List<Map<String, Object>>) service.report(null, null, null).get("blockedByOrigin");
        assertEquals("US", origins.get(0).get("origin"));
        assertEquals(2, origins.get(0).get("count"));
        assertEquals("DE", origins.get(1).get("origin"));
    }

    @Test
    public void dryRunCountsAndWritesNothing() {
        when(store.onSaleDeliverabilityRows()).thenReturn(catalogue());

        Map<String, Object> out = service.proposeRetire(null, null, true);

        assertEquals(true, out.get("dryRun"));
        assertEquals(3, out.get("matched")); // 2 undeliverable + 1 removed; restricted is opt-in
        assertEquals(3, out.get("proposed"));
        verify(retireMapper, never()).upsertProposal(any());
    }

    @Test
    public void appliedRunFilesProposalsOnlyAndNamesTheReason() {
        when(store.onSaleDeliverabilityRows()).thenReturn(catalogue());

        Map<String, Object> out = service.proposeRetire(List.of("undeliverable"), null, false);

        assertEquals(2, out.get("proposed"));
        ArgumentCaptor<LitemallRetireCandidate> captor = ArgumentCaptor.forClass(LitemallRetireCandidate.class);
        verify(retireMapper, times(2)).upsertProposal(captor.capture());
        for (LitemallRetireCandidate c : captor.getAllValues()) {
            assertEquals(LitemallRetireCandidate.STATUS_PROPOSED, c.getStatus(), "never staged as approved");
            assertNull(c.getExecuteOn());
            assertTrue(c.getReasons().startsWith("[\"Cannot be delivered: Supplier-shipped from US"));
        }
    }

    @Test
    public void anAdminDecisionSurvivesARerun() {
        when(store.onSaleDeliverabilityRows()).thenReturn(catalogue());
        LitemallRetireCandidate dismissed = new LitemallRetireCandidate();
        dismissed.setStatus(LitemallRetireCandidate.STATUS_DISMISSED);
        when(retireMapper.selectLatestByGoods(3)).thenReturn(dismissed);

        Map<String, Object> out = service.proposeRetire(List.of("undeliverable"), null, false);

        assertEquals(2, out.get("matched"));
        assertEquals(1, out.get("proposed"));
        assertEquals(1, out.get("alreadyDecided"));
        verify(retireMapper, times(1)).upsertProposal(any());
    }

    @Test
    public void goodsIdsLimitTheRunAndDeliverableCannotBeProposed() {
        when(store.onSaleDeliverabilityRows()).thenReturn(catalogue());

        assertEquals(1, service.proposeRetire(null, List.of(2, 1, 6), true).get("proposed"));
        assertThrows(IllegalArgumentException.class,
                () -> service.proposeRetire(List.of("deliverable"), null, true));
        assertThrows(IllegalArgumentException.class,
                () -> service.proposeRetire(List.of("unknown"), null, true));
    }
}
