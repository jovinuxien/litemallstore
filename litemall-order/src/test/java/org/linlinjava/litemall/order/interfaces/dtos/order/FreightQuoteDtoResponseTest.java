package org.linlinjava.litemall.order.interfaces.dtos.order;

import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.order.application.internal.FreightCalculationService;
import org.linlinjava.litemall.order.application.internal.FreightCalculationService.BreakdownEntry;
import org.linlinjava.litemall.order.application.internal.FreightCalculationService.FreightQuote;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The calculator's branch notes are for the log; only a template entry's note reaches the page. */
class FreightQuoteDtoResponseTest {

    private static FreightQuoteDtoResponse.BreakdownItem only(String source, String note) {
        FreightQuote quote = new FreightQuote(new BigDecimal("6.93"), source,
                List.of(new BreakdownEntry(null, null, source, new BigDecimal("6.93"), note)));
        return FreightQuoteDtoResponse.fromQuote(quote, new BigDecimal("76.21"), null, null)
                .getBreakdown().get(0);
    }

    @Test
    void flatRuleNote_isNotSent() {
        FreightQuoteDtoResponse.BreakdownItem item = only(FreightCalculationService.SOURCE_SYSTEM_FLAT,
                "CJ-fulfilled cart — freight templates do not apply");
        assertNull(item.getNote());
        assertEquals(new BigDecimal("6.93"), item.getAmount());
        assertEquals(FreightCalculationService.SOURCE_SYSTEM_FLAT, item.getSource());
    }

    @Test
    void freeMinimumNote_isNotSent() {
        assertNull(only(FreightCalculationService.SOURCE_FREE_MIN, "subtotal ≥ free-shipping minimum (76.21)").getNote());
    }

    @Test
    void templateNote_isKept() {
        assertEquals("first 1 kg", only(FreightCalculationService.SOURCE_TEMPLATE, "first 1 kg").getNote());
    }
}
