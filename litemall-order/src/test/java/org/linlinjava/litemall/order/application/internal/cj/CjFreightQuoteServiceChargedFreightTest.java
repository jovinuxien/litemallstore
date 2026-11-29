package org.linlinjava.litemall.order.application.internal.cj;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.linlinjava.litemall.core.system.SystemConfig;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.CjDropshipOrderFacade;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjLogisticsOption;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

/**
 * Landed cost step 1: {@code chargedFreight} is the one rule for what a CJ basket pays for
 * shipping. Paying basket = the larger of the flat rule and CJ's default-courier price;
 * free-shipping basket = CJ's price above the cap; no CJ price = the flat rule; the courier
 * upgrade delta rides on top; switched off = flat + delta exactly as before.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CjFreightQuoteServiceChargedFreightTest {

    private static final String DEFAULT = "CJPacket Ordinary";
    private static final List<CjFreightQuoteService.QuoteItem> ITEMS =
            List.of(new CjFreightQuoteService.QuoteItem(101, 1));
    private static final BigDecimal FLAT = new BigDecimal("6.93");
    private static final BigDecimal FREE = new BigDecimal("0.00");

    @Mock
    private CjDropshipOrderFacade facade;
    @Mock
    private CjOrderLineResolver lineResolver;

    @BeforeEach
    void flatFee() {
        Map<String, String> configs = new HashMap<>();
        configs.put(SystemConfig.LITEMALL_EXPRESS_FREIGHT_MIN, "76.21");
        configs.put(SystemConfig.LITEMALL_EXPRESS_FREIGHT_VALUE, "6.93");
        SystemConfig.setConfigs(configs);
        when(lineResolver.resolveVid(101)).thenReturn("vid-101");
        when(facade.chooseLogistics(any(), isNull())).thenAnswer(inv -> {
            List<CjLogisticsOption> offered = inv.getArgument(0);
            return offered == null ? null : offered.stream()
                    .filter(o -> DEFAULT.equalsIgnoreCase(o.getLogisticName()))
                    .findFirst().orElse(null);
        });
    }

    private CjFreightQuoteService on(String cap) {
        return new CjFreightQuoteService(facade, lineResolver, BigDecimal.ONE, true, cap);
    }

    private CjFreightQuoteService off() {
        return new CjFreightQuoteService(facade, lineResolver, BigDecimal.ONE, false, "");
    }

    private void cjOffers(String defaultPrice, String expressPrice) {
        when(facade.quoteLogisticsOptions(anyString(), any())).thenReturn(List.of(
                new CjLogisticsOption(DEFAULT, defaultPrice == null ? null : new BigDecimal(defaultPrice), "8-12"),
                new CjLogisticsOption("DHL Express", new BigDecimal(expressPrice), "3-5")));
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(new BigDecimal(expected), actual);
    }

    // ---- paying basket: the larger of flat and real ----

    @Test
    void payingBasket_cjCheaperThanFlat_keepsTheFlatFee() {
        cjOffers("4.92", "30.00");
        assertMoney("6.93", on("").chargedFreight(FLAT, false, "SE", ITEMS, null).charged());
    }

    @Test
    void payingBasket_cjEqualToFlat_chargesTheFlatFee() {
        cjOffers("6.93", "30.00");
        assertMoney("6.93", on("").chargedFreight(FLAT, false, "SE", ITEMS, null).charged());
    }

    @Test
    void payingBasket_cjDearerThanFlat_chargesTheRealPrice() {
        cjOffers("22.00", "30.00");
        CjFreightQuoteService.FreightCharge charge = on("").chargedFreight(FLAT, false, "SE", ITEMS, null);
        assertMoney("22.00", charge.charged());
        assertMoney("22.00", charge.cjDefault());
        assertTrue(charge.realFreightOn());
    }

    @Test
    void realPriceIsTakenAfterTheFxConversion() {
        cjOffers("25.40", "40.00"); // USD
        CjFreightQuoteService service =
                new CjFreightQuoteService(facade, lineResolver, new BigDecimal("0.866"), true, "");
        // 25.40 × 0.866 = 21.9964 → 22.00
        assertMoney("22.00", service.chargedFreight(FLAT, false, "SE", ITEMS, null).charged());
    }

    // ---- free-shipping basket: free up to the cap ----

    @Test
    void freeBasket_cjWithinTheCap_staysFree() {
        cjOffers("4.92", "30.00");
        assertMoney("0.00", on("").chargedFreight(FREE, true, "SE", ITEMS, null).charged());
    }

    @Test
    void freeBasket_cjAboveTheCap_paysTheDifference_capDefaultsToTheFlatFee() {
        cjOffers("70.45", "90.00");
        // 70.45 − 6.93
        assertMoney("63.52", on("").chargedFreight(FREE, true, "SE", ITEMS, null).charged());
    }

    @Test
    void freeBasket_customCap() {
        cjOffers("70.45", "90.00");
        assertMoney("50.45", on("20").chargedFreight(FREE, true, "SE", ITEMS, null).charged());
    }

    @Test
    void unusableCap_fallsBackToTheFlatFee() {
        cjOffers("70.45", "90.00");
        assertMoney("63.52", on("minus").chargedFreight(FREE, true, "SE", ITEMS, null).charged());
        assertMoney("63.52", on("-5").chargedFreight(FREE, true, "SE", ITEMS, null).charged());
    }

    // ---- the upgrade delta rides on top ----

    @Test
    void upgradeDelta_isAddedOnTopOfTheRealPrice() {
        cjOffers("22.00", "30.00");
        CjFreightQuoteService.FreightCharge charge =
                on("").chargedFreight(FLAT, false, "SE", ITEMS, "DHL Express");
        assertMoney("8.00", charge.upgradeDelta());
        assertMoney("30.00", charge.charged()); // the customer pays exactly the picked courier's price
    }

    @Test
    void upgradeDelta_isAddedOnTopOfACappedFreeBasket() {
        cjOffers("10.00", "30.00");
        // (10.00 − 6.93) + (30.00 − 10.00)
        assertMoney("23.07", on("").chargedFreight(FREE, true, "SE", ITEMS, "DHL Express").charged());
    }

    // ---- no CJ price: the flat rule, never an error ----

    @Test
    void noOptions_chargesTheFlatRule() {
        when(facade.quoteLogisticsOptions(anyString(), any())).thenReturn(List.of());
        CjFreightQuoteService.FreightCharge paying = on("").chargedFreight(FLAT, false, "SE", ITEMS, "DHL Express");
        assertMoney("6.93", paying.charged());
        assertNull(paying.cjDefault());
        assertMoney("0.00", on("").chargedFreight(FREE, true, "SE", ITEMS, null).charged());
    }

    @Test
    void defaultCourierWithoutAPrice_chargesTheFlatRule() {
        cjOffers(null, "30.00");
        assertMoney("6.93", on("").chargedFreight(FLAT, false, "SE", ITEMS, null).charged());
    }

    @Test
    void unresolvableLine_chargesTheFlatRule() {
        when(lineResolver.resolveVid(101)).thenThrow(
                new org.linlinjava.litemall.order.application.util.exception.cj.LitemallCjOrderException("no cj_vid"));
        assertMoney("6.93", on("").chargedFreight(FLAT, false, "SE", ITEMS, null).charged());
    }

    @Test
    void blankCountry_chargesTheFlatRule() {
        assertMoney("6.93", on("").chargedFreight(FLAT, false, " ", ITEMS, null).charged());
    }

    // ---- switched off: today's charge on every case ----

    @Test
    void switchedOff_payingBasket_isFlatPlusDelta_andStillReportsTheWouldBeFigure() {
        cjOffers("22.00", "30.00");
        CjFreightQuoteService.FreightCharge noPick = off().chargedFreight(FLAT, false, "SE", ITEMS, null);
        assertMoney("6.93", noPick.charged());
        assertMoney("22.00", noPick.realBase());
        assertFalse(noPick.realFreightOn());
        assertTrue(noPick.describe().contains("on would charge 22.00"), noPick.describe());

        assertMoney("14.93", off().chargedFreight(FLAT, false, "SE", ITEMS, "DHL Express").charged());
    }

    @Test
    void switchedOff_freeBasket_staysFree() {
        cjOffers("70.45", "90.00");
        assertMoney("0.00", off().chargedFreight(FREE, true, "SE", ITEMS, null).charged());
        assertMoney("19.55", off().chargedFreight(FREE, true, "SE", ITEMS, "DHL Express").charged());
    }

    @Test
    void threeArgConstructor_isSwitchedOff() {
        cjOffers("22.00", "30.00");
        CjFreightQuoteService service = new CjFreightQuoteService(facade, lineResolver, BigDecimal.ONE);
        assertMoney("6.93", service.chargedFreight(FLAT, false, "SE", ITEMS, null).charged());
    }

    @Test
    void nullFlat_isTreatedAsZero() {
        cjOffers("22.00", "30.00");
        assertMoney("22.00", on("").chargedFreight(null, false, "SE", ITEMS, null).charged());
    }
}
