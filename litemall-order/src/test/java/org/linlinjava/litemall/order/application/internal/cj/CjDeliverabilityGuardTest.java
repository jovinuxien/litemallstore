package org.linlinjava.litemall.order.application.internal.cj;

import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.order.application.internal.cj.CjOriginSelector.OriginPlan;
import org.linlinjava.litemall.order.application.internal.cj.CjOriginSelector.Verdict;
import org.linlinjava.litemall.order.domain.model.agregates.LitemallCartAggregate;
import org.linlinjava.litemall.order.domain.model.valueobjects.goods.LitemallGoodsProductId;
import org.linlinjava.litemall.order.testsupport.CapturedLogs;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/**
 * {@link CjDeliverabilityGuard}: refuses only on CJ's positive "no courier from anywhere";
 * off, it logs the would-be refusal and lets the order through; unknown never refuses.
 */
class CjDeliverabilityGuardTest {

    private final CjFreightQuoteService quotes = mock(CjFreightQuoteService.class);

    private static LitemallCartAggregate line(int productId, String name) {
        LitemallCartAggregate line = new LitemallCartAggregate();
        line.setProductId(new LitemallGoodsProductId(productId));
        line.setGoodsName(name);
        line.setNumber(1);
        return line;
    }

    private static OriginPlan plan(Verdict verdict, boolean split) {
        return new OriginPlan(verdict, "CN", List.of(), split, List.of("US", "CN"));
    }

    private static List<CjFreightQuoteService.QuoteItem> items(int... productIds) {
        return java.util.Arrays.stream(productIds)
                .mapToObj(id -> new CjFreightQuoteService.QuoteItem(id, 1)).toList();
    }

    @Test
    void undeliverableSingleItem_isRefused_namingTheItemAndTheCountry() {
        doReturn(plan(Verdict.UNDELIVERABLE, false)).when(quotes).plan("SE", items(7));
        try (CapturedLogs logs = new CapturedLogs(CjDeliverabilityGuard.class)) {
            Optional<String> refusal = new CjDeliverabilityGuard(quotes, true)
                    .refusalFor(42, "SE", List.of(line(7, "Garden Shed")));

            assertEquals("We can't deliver Garden Shed to Sweden yet. Please remove it or choose another delivery address.",
                    refusal.orElseThrow());
            assertTrue(logs.warnings().stream().anyMatch(m ->
                    m.contains("Order submit refused for user 42") && m.contains("undeliverable to SE")));
        }
    }

    @Test
    void switchOff_logsWhatItWouldRefuse_andAllowsTheOrder() {
        doReturn(plan(Verdict.UNDELIVERABLE, false)).when(quotes).plan("SE", items(7));
        try (CapturedLogs logs = new CapturedLogs(CjDeliverabilityGuard.class)) {
            assertTrue(new CjDeliverabilityGuard(quotes, false)
                    .refusalFor(42, "SE", List.of(line(7, "Garden Shed"))).isEmpty());
            assertTrue(logs.warnings().stream().anyMatch(m ->
                    m.contains("CJ basket undeliverable for user 42 to SE") && m.contains("on would refuse")));
        }
    }

    @Test
    void unknownOrDeliverable_neverRefuses() {
        CjDeliverabilityGuard guard = new CjDeliverabilityGuard(quotes, true);
        doReturn(plan(Verdict.UNKNOWN, false)).when(quotes).plan("SE", items(7));
        assertTrue(guard.refusalFor(1, "SE", List.of(line(7, "A"))).isEmpty());
        doReturn(plan(Verdict.DELIVERABLE, false)).when(quotes).plan("SE", items(7));
        assertTrue(guard.refusalFor(1, "SE", List.of(line(7, "A"))).isEmpty());
    }

    @Test
    void multiLineBasket_namesOnlyTheLinesThatCannotBeDelivered() {
        doReturn(plan(Verdict.UNDELIVERABLE, false)).when(quotes).plan("SE", items(7, 8));
        doReturn(plan(Verdict.UNDELIVERABLE, false)).when(quotes).plan("SE", items(7));
        doReturn(plan(Verdict.DELIVERABLE, false)).when(quotes).plan("SE", items(8));

        String refusal = new CjDeliverabilityGuard(quotes, true)
                .refusalFor(1, "SE", List.of(line(7, "Garden Shed"), line(8, "Door Mat"))).orElseThrow();

        assertEquals("We can't deliver these items to Sweden yet: Garden Shed. "
                + "Please remove them or choose another delivery address.", refusal);
    }

    @Test
    void multiLineBasket_eachLineDeliverableAlone_asksToOrderSeparately() {
        doReturn(plan(Verdict.UNDELIVERABLE, true)).when(quotes).plan("DE", items(7, 8));
        doReturn(plan(Verdict.DELIVERABLE, false)).when(quotes).plan("DE", items(7));
        doReturn(plan(Verdict.DELIVERABLE, false)).when(quotes).plan("DE", items(8));

        String refusal = new CjDeliverabilityGuard(quotes, true)
                .refusalFor(1, "DE", List.of(line(7, "A"), line(8, "B"))).orElseThrow();

        assertEquals("These items ship from different warehouses and can't be sent to Germany in one order"
                + " — please order them separately.", refusal);
    }

    @Test
    void noCountryOrEmptyCart_orAFailingQuote_allowsTheOrder() {
        CjDeliverabilityGuard guard = new CjDeliverabilityGuard(quotes, true);
        assertTrue(guard.refusalFor(1, " ", List.of(line(7, "A"))).isEmpty());
        assertTrue(guard.refusalFor(1, "SE", List.of()).isEmpty());
        doThrow(new IllegalStateException("boom")).when(quotes).plan(eq("SE"), any());
        assertTrue(guard.refusalFor(1, "SE", List.of(line(7, "A"))).isEmpty());
    }

    @Test
    void unknownCountryCode_isShownAsTheCode() {
        assertEquals("ZZ", CjDeliverabilityGuard.countryName("zz"));
        assertEquals("Denmark", CjDeliverabilityGuard.countryName("dk"));
    }
}
