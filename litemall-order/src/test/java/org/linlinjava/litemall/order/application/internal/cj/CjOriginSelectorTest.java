package org.linlinjava.litemall.order.application.internal.cj;

import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.order.application.internal.cj.CjOriginSelector.OriginPlan;
import org.linlinjava.litemall.order.application.internal.cj.CjOriginSelector.Verdict;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.CjDropshipOrderFacade;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.CjStockFacade;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjBalance;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjLogisticsOption;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjLogisticsQuote;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjOrderPlacement;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjOrderResult;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjOrderSnapshot;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CjOriginSelector}: Germany before China before any other warehouse; undeliverable
 * only when CJ answered everything; an unanswered call never concludes anything; switched
 * off it makes exactly the one default-origin call the service made before it existed.
 */
class CjOriginSelectorTest {

    /** Lanes keyed "ORIGIN>DEST": a list = answered (possibly empty); absent = call failed. */
    private static final class FakeCj implements CjDropshipOrderFacade {
        final Map<String, List<CjLogisticsOption>> lanes = new HashMap<>();
        final List<String> calls = new ArrayList<>();

        FakeCj lane(String origin, String dest, String... couriers) {
            List<CjLogisticsOption> options = new ArrayList<>();
            for (String c : couriers) {
                options.add(new CjLogisticsOption(c, new BigDecimal("5.00"), "5-9"));
            }
            lanes.put(origin + ">" + dest, options);
            return this;
        }

        @Override
        public CjLogisticsQuote quoteLogisticsFrom(String start, String end, List<CjOrderPlacement.Line> lines) {
            calls.add(start);
            List<CjLogisticsOption> options = lanes.get(start + ">" + end);
            return options == null ? CjLogisticsQuote.unknown() : new CjLogisticsQuote(true, options);
        }

        @Override
        public List<CjLogisticsOption> quoteLogisticsOptions(String end, List<CjOrderPlacement.Line> lines) {
            return quoteLogisticsFrom("CN", end, lines).options();
        }

        @Override public CjOrderResult placeOrder(CjOrderPlacement placement) { throw new UnsupportedOperationException(); }
        @Override public CjLogisticsOption chooseLogistics(List<CjLogisticsOption> options, String preferred) { return null; }
        @Override public boolean confirmOrder(String id) { return false; }
        @Override public boolean payBalance(String id) { return false; }
        @Override public Optional<CjOrderSnapshot> fetchOrderDetail(String id) { return Optional.empty(); }
        @Override public boolean deleteOrder(String id) { return false; }
        @Override public Optional<CjBalance> getBalance() { return Optional.empty(); }
    }

    private static final class FakeStock implements CjStockFacade {
        final Map<String, Map<String, Integer>> byVid = new HashMap<>();

        FakeStock stock(String vid, Object... countryUnits) {
            Map<String, Integer> m = new LinkedHashMap<>();
            for (int i = 0; i < countryUnits.length; i += 2) {
                m.put((String) countryUnits[i], (Integer) countryUnits[i + 1]);
            }
            byVid.put(vid, m);
            return this;
        }

        @Override public Optional<Integer> availableStock(String vid) { return Optional.empty(); }

        @Override
        public Optional<Map<String, Integer>> warehouseStock(String vid) {
            return Optional.ofNullable(byVid.get(vid));
        }
    }

    private static List<CjOrderPlacement.Line> lines(Object... vidQty) {
        List<CjOrderPlacement.Line> out = new ArrayList<>();
        for (int i = 0; i < vidQty.length; i += 2) {
            out.add(CjOrderPlacement.Line.builder().vid((String) vidQty[i]).quantity((Integer) vidQty[i + 1]).build());
        }
        return out;
    }

    private static CjOriginSelector multi(FakeCj cj, FakeStock stock) {
        return new CjOriginSelector(cj, stock, true, "DE,CN");
    }

    @Test
    void germanStockWithACourier_winsOverChina() {
        FakeCj cj = new FakeCj().lane("DE", "DE", "DHL DE").lane("CN", "DE", "CJPacket Ordinary");
        FakeStock stock = new FakeStock().stock("v1", "CN", 50, "DE", 9);

        OriginPlan plan = multi(cj, stock).plan("de", lines("v1", 1), null);

        assertEquals(Verdict.DELIVERABLE, plan.verdict());
        assertEquals("DE", plan.origin());
        assertEquals("DHL DE", plan.options().get(0).getLogisticName());
        assertEquals(List.of("DE"), cj.calls, "Germany answered first — China is never asked");
    }

    @Test
    void germanStockWithNoCourierToTheAddress_fallsBackToChina() {
        FakeCj cj = new FakeCj().lane("DE", "SE").lane("CN", "SE", "CJPacket Ordinary");
        FakeStock stock = new FakeStock().stock("v1", "CN", 50, "DE", 9);

        OriginPlan plan = multi(cj, stock).plan("SE", lines("v1", 1), null);

        assertTrue(plan.deliverable());
        assertEquals("CN", plan.origin());
        assertEquals(List.of("DE", "CN"), plan.tried());
    }

    @Test
    void neitherGermanyNorChina_anotherStockedWarehouseIsUsed() {
        FakeCj cj = new FakeCj().lane("ES", "FR", "UPS").lane("CN", "FR");
        FakeStock stock = new FakeStock().stock("v1", "ES", 4);

        OriginPlan plan = multi(cj, stock).plan("FR", lines("v1", 2), null);

        assertTrue(plan.deliverable());
        assertEquals("ES", plan.origin());
    }

    @Test
    void germanStockBelowTheRequestedQuantity_isNotACandidate() {
        FakeCj cj = new FakeCj().lane("DE", "DE", "DHL DE").lane("CN", "DE", "CJPacket Ordinary");
        FakeStock stock = new FakeStock().stock("v1", "CN", 50, "DE", 1);

        OriginPlan plan = multi(cj, stock).plan("DE", lines("v1", 3), null);

        assertEquals("CN", plan.origin());
        assertEquals(List.of("CN"), cj.calls);
    }

    @Test
    void everyOriginAnsweredWithNoCourier_isUndeliverable() {
        FakeCj cj = new FakeCj().lane("US", "SE").lane("CN", "SE");
        FakeStock stock = new FakeStock().stock("v1", "US", 30);

        OriginPlan plan = multi(cj, stock).plan("SE", lines("v1", 1), null);

        assertEquals(Verdict.UNDELIVERABLE, plan.verdict());
        assertFalse(plan.split());
        assertEquals(List.of("US", "CN"), plan.tried());
    }

    @Test
    void anUnansweredOrigin_neverConcludesUndeliverable() {
        FakeCj cj = new FakeCj().lane("US", "SE"); // CN call fails (no lane entry)
        FakeStock stock = new FakeStock().stock("v1", "US", 30);

        assertEquals(Verdict.UNKNOWN, multi(cj, stock).plan("SE", lines("v1", 1), null).verdict());
    }

    @Test
    void unknownStock_quotesTheDefaultOriginOnly_andAnEmptyAnswerProvesNothing() {
        FakeCj cj = new FakeCj().lane("CN", "SE");
        FakeStock stock = new FakeStock(); // no rows for v1

        OriginPlan plan = multi(cj, stock).plan("SE", lines("v1", 1), null);

        assertEquals(Verdict.UNKNOWN, plan.verdict());
        assertEquals(List.of("CN"), cj.calls);
    }

    @Test
    void unknownStock_butChinaOffersACourier_isDeliverableFromChina() {
        FakeCj cj = new FakeCj().lane("CN", "SE", "CJPacket Ordinary");

        OriginPlan plan = multi(cj, new FakeStock()).plan("SE", lines("v1", 1), null);

        assertTrue(plan.deliverable());
        assertEquals("CN", plan.origin());
    }

    @Test
    void linesHeldInDifferentCountries_withNoSharedCourier_isASplitBasket() {
        FakeCj cj = new FakeCj().lane("CN", "DE");
        FakeStock stock = new FakeStock().stock("v1", "DE", 5).stock("v2", "US", 5);

        OriginPlan plan = multi(cj, stock).plan("DE", lines("v1", 1, "v2", 1), null);

        assertEquals(Verdict.UNDELIVERABLE, plan.verdict());
        assertTrue(plan.split());
        assertEquals(List.of("CN"), cj.calls, "no shared warehouse — only the default origin is worth asking");
    }

    @Test
    void placement_prefersTheOriginThatStillOffersTheCustomersCourier() {
        FakeCj cj = new FakeCj().lane("DE", "DE", "DHL DE").lane("CN", "DE", "CJPacket Ordinary");
        FakeStock stock = new FakeStock().stock("v1", "CN", 50, "DE", 9);

        OriginPlan plan = multi(cj, stock).plan("DE", lines("v1", 1), "cjpacket ordinary");

        assertEquals("CN", plan.origin());
    }

    @Test
    void placement_customersCourierOfferedNowhere_takesTheFirstDeliverableOrigin() {
        FakeCj cj = new FakeCj().lane("DE", "DE", "DHL DE").lane("CN", "DE", "CJPacket Ordinary");
        FakeStock stock = new FakeStock().stock("v1", "CN", 50, "DE", 9);

        assertEquals("DE", multi(cj, stock).plan("DE", lines("v1", 1), "Gone Express").origin());
    }

    @Test
    void neverMoreThanThreeOriginsPerBasket_andTheDefaultOriginIsAmongThem() {
        FakeCj cj = new FakeCj().lane("DE", "SE").lane("ES", "SE").lane("US", "SE").lane("GB", "SE").lane("CN", "SE");
        FakeStock stock = new FakeStock().stock("v1", "US", 5, "GB", 5, "ES", 5, "DE", 5);

        OriginPlan plan = multi(cj, stock).plan("SE", lines("v1", 1), null);

        assertEquals(List.of("DE", "US", "CN"), cj.calls);
        assertEquals(Verdict.UNDELIVERABLE, plan.verdict());
    }

    @Test
    void switchedOff_makesExactlyTheOneDefaultOriginCall_andNeverAsksForStock() {
        FakeCj cj = new FakeCj().lane("CN", "SE", "CJPacket Ordinary").lane("DE", "SE", "DHL");
        CjStockFacade exploding = new CjStockFacade() {
            @Override public Optional<Integer> availableStock(String vid) { throw new AssertionError("stock asked"); }
            @Override public Optional<Map<String, Integer>> warehouseStock(String vid) { throw new AssertionError("stock asked"); }
        };

        OriginPlan plan = new CjOriginSelector(cj, exploding, false, "DE,CN").plan("SE", lines("v1", 1), null);

        assertEquals("CN", plan.origin());
        assertEquals(List.of("CN"), cj.calls);
    }

    @Test
    void switchedOff_anAnsweredEmptyLaneIsStillReportedUndeliverable_forTheLogLine() {
        FakeCj cj = new FakeCj().lane("CN", "SE");

        assertEquals(Verdict.UNDELIVERABLE,
                CjOriginSelector.singleOrigin(cj).plan("SE", lines("v1", 1), null).verdict());
    }

    @Test
    void noDestinationOrNoLines_isUnknown_withoutCallingCj() {
        FakeCj cj = new FakeCj();
        CjOriginSelector selector = multi(cj, new FakeStock());

        assertEquals(Verdict.UNKNOWN, selector.plan(" ", lines("v1", 1), null).verdict());
        assertEquals(Verdict.UNKNOWN, selector.plan("SE", List.of(), null).verdict());
        assertTrue(cj.calls.isEmpty());
    }

    @Test
    void priorityList_isTrimmedUppercasedAndDeduplicated() {
        assertEquals(List.of("DE", "CN", "ES"), CjOriginSelector.parsePriority(" de, CN ,,es,DE "));
        assertEquals(List.of(), CjOriginSelector.parsePriority(null));
    }
}
