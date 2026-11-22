package org.linlinjava.litemall.goods.domain.deliverability;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.goods.domain.deliverability.Deliverability.Status;
import org.linlinjava.litemall.goods.infrastructure.configuration.DeliverabilityProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The classifier restates the 2026-11-15 freight probe as a rule. Each case below is one row of
 * that probe's headline table; the two "unknown" cases guard the opposite mistake — calling a
 * product we have not looked at deliverable, or undeliverable.
 */
public class DeliverabilityPolicyTest {

    private final DeliverabilityPolicy policy = new DeliverabilityProperties().policy();

    @Test
    public void chinaShippedTypesReachEveryMarket() {
        for (String type : List.of("ORDINARY_PRODUCT", "SUPPLIER_PRODUCT", "DIY_PRODUCT", "ordinary_product")) {
            Deliverability d = policy.classify(type, "CN", true, 0);
            assertEquals(Status.DELIVERABLE, d.status(), type);
            assertEquals(List.of("SE", "DE", "DK", "FR"), d.deliverableTo());
            assertNull(d.remedy());
        }
    }

    @Test
    public void supplierShippedFromUsGbCaReachesNoMarket() {
        for (String stock : List.of("US", "GB", "CA,US")) {
            Deliverability d = policy.classify("SUPPLIER_SHIPPED_PRODUCT", stock, true, 0);
            assertEquals(Status.UNDELIVERABLE, d.status(), stock);
            assertTrue(d.deliverableTo().isEmpty());
            assertEquals(List.of("SE", "DE", "DK", "FR"), d.notDeliverableTo());
            assertNotNull(d.remedy());
        }
    }

    @Test
    public void supplierShippedFromGermanyIsGermanyOnly() {
        Deliverability d = policy.classify("SUPPLIER_SHIPPED_PRODUCT", "DE", true, 0);
        assertEquals(Status.RESTRICTED, d.status());
        assertEquals(List.of("DE"), d.deliverableTo());
        assertEquals(List.of("SE", "DK", "FR"), d.notDeliverableTo());
        assertTrue(d.reason().contains("reaches DE only"));
    }

    @Test
    public void supplierShippedFromSpainMissesSweden() {
        Deliverability d = policy.classify("SUPPLIER_SHIPPED_PRODUCT", "ES", true, 0);
        assertEquals(Status.RESTRICTED, d.status());
        assertEquals(List.of("DE", "DK", "FR"), d.deliverableTo());
        assertEquals(List.of("SE"), d.notDeliverableTo());
    }

    @Test
    public void lanesOfSeveralStockCountriesAdd() {
        Deliverability d = policy.classify("SUPPLIER_SHIPPED_PRODUCT", "US, de ,ES", true, 0);
        assertEquals(List.of("DE", "DK", "FR"), d.deliverableTo());
        assertEquals(Status.RESTRICTED, d.status());
    }

    @Test
    public void supplierShippedStockInChinaIsNotAssumedToShip() {
        // The China lane belongs to CJ's own couriers. No supplier lane from CN was measured, so
        // an unmeasured lane must not read as deliverable.
        assertEquals(Status.UNDELIVERABLE, policy.classify("SUPPLIER_SHIPPED_PRODUCT", "CN", true, 0).status());
    }

    @Test
    public void probedWithNoWarehouseIsUndeliverableButUnprobedIsUnknown() {
        assertEquals(Status.UNDELIVERABLE, policy.classify("SUPPLIER_SHIPPED_PRODUCT", null, true, 0).status());
        assertEquals(Status.UNKNOWN, policy.classify("SUPPLIER_SHIPPED_PRODUCT", null, false, 0).status());
    }

    @Test
    public void uncapturedTypeIsUnknownNeverDeliverable() {
        for (String type : new String[] {null, "", "  "}) {
            Deliverability d = policy.classify(type, "CN", true, 0);
            assertEquals(Status.UNKNOWN, d.status());
            assertTrue(d.deliverableTo().isEmpty());
            assertTrue(d.notDeliverableTo().isEmpty());
        }
    }

    @Test
    public void aDelistingStrikeOutranksEverythingElse() {
        Deliverability d = policy.classify("ORDINARY_PRODUCT", "CN", true, 1);
        assertEquals(Status.REMOVED, d.status());
        assertEquals(List.of("SE", "DE", "DK", "FR"), d.notDeliverableTo());
    }

    @Test
    public void aLaneToEveryMarketMakesSupplierStockDeliverable() {
        DeliverabilityProperties props = new DeliverabilityProperties();
        props.setMarkets("DE,FR");
        props.setSupplierLanes("ES=DE,DK,FR; de = de");
        Deliverability d = props.policy().classify("SUPPLIER_SHIPPED_PRODUCT", "ES", true, 0);
        assertEquals(Status.DELIVERABLE, d.status());
        assertNotNull(d.remedy(), "it still has to be placed from Spain, not China");
    }

    @Test
    public void malformedLaneConfigFailsClosed() {
        DeliverabilityProperties props = new DeliverabilityProperties();
        props.setSupplierLanes("=DE;;garbage;US=");
        assertEquals(Status.UNDELIVERABLE,
                props.policy().classify("SUPPLIER_SHIPPED_PRODUCT", "US", true, 0).status());
    }
}
