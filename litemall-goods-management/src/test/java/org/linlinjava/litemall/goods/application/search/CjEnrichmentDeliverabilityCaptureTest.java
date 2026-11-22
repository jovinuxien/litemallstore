package org.linlinjava.litemall.goods.application.search;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** V65 capture: CJ's strings become a type and grams, and junk becomes null — never 0. */
public class CjEnrichmentDeliverabilityCaptureTest {

    @Test
    public void productTypeIsNormalisedAndJunkIsAbsent() {
        assertEquals("SUPPLIER_SHIPPED_PRODUCT", CjDetailEnrichmentService.productTypeOf(" supplier_shipped_product "));
        assertNull(CjDetailEnrichmentService.productTypeOf(null));
        assertNull(CjDetailEnrichmentService.productTypeOf("  "));
        assertNull(CjDetailEnrichmentService.productTypeOf("{}"));
        assertNull(CjDetailEnrichmentService.productTypeOf("null"));
        assertEquals(63, CjDetailEnrichmentService.productTypeOf("X".repeat(80)).length());
    }

    @Test
    public void weightTakesTheUpperBoundOfARange() {
        assertEquals(5500, CjDetailEnrichmentService.weightGrams("5500"));
        assertEquals(60, CjDetailEnrichmentService.weightGrams("60.00"));
        assertEquals(200, CjDetailEnrichmentService.weightGrams("50-200"));
        assertEquals(200, CjDetailEnrichmentService.weightGrams(" 50 - 200 "));
    }

    @Test
    public void unreadableOrNonPositiveWeightIsNullNotZero() {
        assertNull(CjDetailEnrichmentService.weightGrams(null));
        assertNull(CjDetailEnrichmentService.weightGrams(""));
        assertNull(CjDetailEnrichmentService.weightGrams("abc"));
        assertNull(CjDetailEnrichmentService.weightGrams("0"));
        assertNull(CjDetailEnrichmentService.weightGrams("0.00"));
    }
}
