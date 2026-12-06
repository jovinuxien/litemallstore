package org.linlinjava.litemall.order.application.internal.cj;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.linlinjava.litemall.order.application.util.exception.cj.LitemallCjOrderException;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.CjDropshipOrderFacade;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjLogisticsOption;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjOrderPlacement;
import org.slf4j.Logger;
import org.linlinjava.litemall.core.system.SystemConfig;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Checkout-time CJ logistics quote: resolves each line's {@code cj_vid} (as placement does) and asks
 * the facade for the same freightCalculate-selected line that {@code placeForPaidOrder} will use.
 * Quotes are cached (Caffeine, 15 min, negative results included) because CJ enforces ~1 QPS
 * account-wide and a checkout page can re-render often; the REAL line is still re-resolved live at
 * pay time and persisted on the order, so a stale quote only ever mislabels an *estimate*.
 */
@Service
public class CjFreightQuoteService {

    private static final Logger log = LoggerFactory.getLogger(CjFreightQuoteService.class);

    /** One quoted cart line: the native productId (as checkout knows it) and quantity. */
    public record QuoteItem(Integer productId, Integer quantity) {}

    private final CjDropshipOrderFacade cjOrderFacade;
    private final CjOrderLineResolver lineResolver;
    /**
     * Wave 24 (EUR storefront): CJ's freightCalculate prices in USD; the store prices in a
     * single currency. Every option's amount is converted here — the one freight seam — so
     * anything downstream (cheapest-line fallback today, any future surfaced/charged
     * per-carrier freight) inherits the store currency. 1.0 = identity. A missing or
     * non-positive rate falls back to identity (fail-safe: never zero or negate freight).
     */
    private final BigDecimal fxUsdEur;
    /** Picks the ship-from country (and with it the courier list) for a basket. */
    private final CjOriginSelector originSelector;
    private final Cache<String, CjOriginSelector.OriginPlan> cache = Caffeine.newBuilder()
            .maximumSize(500)
            .expireAfterWrite(Duration.ofMinutes(15))
            .build();

    /**
     * Landed cost step 1: when true, a CJ basket is charged CJ's real price for the default
     * courier where that exceeds the flat rule ({@link #chargedFreight}). False = the flat
     * rule plus the upgrade delta, exactly as before.
     */
    private final boolean realFreightEnabled;
    /**
     * How much real shipping a free-shipping basket gets for free; the customer pays what CJ
     * charges above it. Null = the flat fee ({@code litemall_express_freight_value}), read at
     * call time because system settings can change without a restart.
     */
    private final BigDecimal freeShippingCap;

    /** Real freight off — today's charge. Kept for callers that only quote. */
    public CjFreightQuoteService(CjDropshipOrderFacade cjOrderFacade, CjOrderLineResolver lineResolver,
                                 BigDecimal fxUsdEur) {
        this(cjOrderFacade, lineResolver, fxUsdEur, false, null);
    }

    /** Single origin (multi-origin off) — the pre-existing behaviour. */
    public CjFreightQuoteService(CjDropshipOrderFacade cjOrderFacade, CjOrderLineResolver lineResolver,
                                 BigDecimal fxUsdEur, boolean realFreightEnabled, String freeShippingCap) {
        this(cjOrderFacade, lineResolver, CjOriginSelector.singleOrigin(cjOrderFacade), fxUsdEur,
                realFreightEnabled, freeShippingCap);
    }

    @Autowired
    public CjFreightQuoteService(CjDropshipOrderFacade cjOrderFacade, CjOrderLineResolver lineResolver,
                                 CjOriginSelector originSelector,
                                 @Value("${litemall.order.fx-usd-eur:1.0}") BigDecimal fxUsdEur,
                                 @Value("${litemall.order.cj.real-freight-enabled:false}") boolean realFreightEnabled,
                                 @Value("${litemall.order.cj.free-shipping-cap:}") String freeShippingCap) {
        this.cjOrderFacade = cjOrderFacade;
        this.lineResolver = lineResolver;
        this.originSelector = originSelector;
        if (fxUsdEur == null || fxUsdEur.signum() <= 0) {
            log.warn("litemall.order.fx-usd-eur={} is not a positive rate — using identity 1.0", fxUsdEur);
            this.fxUsdEur = BigDecimal.ONE;
        } else {
            this.fxUsdEur = fxUsdEur;
        }
        this.realFreightEnabled = realFreightEnabled;
        this.freeShippingCap = parseCap(freeShippingCap);
        if (realFreightEnabled) {
            log.info("CJ real freight: ENABLED (charge the larger of the flat rule and CJ's default-courier price; "
                    + "free shipping covers up to {})",
                    this.freeShippingCap == null ? "the flat fee" : this.freeShippingCap.toPlainString());
        } else {
            log.info("CJ real freight: DISABLED — CJ baskets pay the flat rule (submit logs what real freight would charge)");
        }
    }

    private static BigDecimal parseCap(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            BigDecimal cap = new BigDecimal(raw.trim());
            if (cap.signum() >= 0) {
                return cap.setScale(2, RoundingMode.HALF_UP);
            }
        } catch (NumberFormatException ignored) {
            // falls through to the warning
        }
        log.warn("litemall.order.cj.free-shipping-cap='{}' is not a non-negative amount — using the flat fee", raw);
        return null;
    }

    /**
     * All CJ logistics lines offered for a destination country + cart items — the
     * delivery-option chooser's data. One cached freightCalculate call feeds both this
     * and {@link #quote}. Never throws: an unresolvable line, CJ outage, or no-offer
     * lane returns an empty list.
     */
    public List<CjLogisticsOption> options(String countryCode, List<QuoteItem> items) {
        return plan(countryCode, items).options();
    }

    private static final CjOriginSelector.OriginPlan NO_PLAN = new CjOriginSelector.OriginPlan(
            CjOriginSelector.Verdict.UNKNOWN, null, List.of(), false, List.of());

    /**
     * Where this basket ships from, the couriers offered from there (store currency), and
     * whether CJ can deliver it at all — the ONE answer behind the chooser, the charged
     * freight and the submit-time deliverability check, so they cannot disagree. Cached with
     * the courier list (15 min). Never throws; anything unresolvable is {@code UNKNOWN}.
     */
    public CjOriginSelector.OriginPlan plan(String countryCode, List<QuoteItem> items) {
        if (countryCode == null || countryCode.isBlank() || items == null || items.isEmpty()) {
            return NO_PLAN;
        }
        List<CjOrderPlacement.Line> lines;
        try {
            lines = resolveLines(items);
        } catch (LitemallCjOrderException e) {
            log.warn("CJ freight quote skipped — line resolution failed: {}", e.getMessage());
            return NO_PLAN;
        }
        if (lines.isEmpty()) {
            return NO_PLAN;
        }
        String key = countryCode.trim().toUpperCase() + "|" + lines.stream()
                .map(l -> l.getVid() + ":" + l.getQuantity())
                .sorted()
                .collect(Collectors.joining(","));
        // Caffeine serializes concurrent loads per key; negative results are cached too so a lane
        // CJ offers nothing for doesn't hammer the quota on every checkout re-render. Cached
        // values are already currency-converted (the rate is fixed for the process lifetime).
        return cache.get(key, k -> {
            CjOriginSelector.OriginPlan plan = originSelector.plan(countryCode.trim().toUpperCase(), lines, null);
            return plan.withOptions(convert(plan.options()));
        });
    }

    /**
     * The line placement would use today (default-else-cheapest — same rule as pay time
     * with no customer preference). Kept as the quote's headline "ships via" estimate.
     */
    public CjLogisticsOption quote(String countryCode, List<QuoteItem> items) {
        return cjOrderFacade.chooseLogistics(options(countryCode, items), null);
    }

    /**
     * Wave 24.1 (upgrade-delta freight): what picking {@code selectedLogisticName} costs ON TOP
     * of the default line — {@code max(0, selected − default)}, the amount checkout charges over
     * the flat rule. The ONE implementation both the checkout preview and the submit pricing
     * call (single-authority rule). 0.00 whenever the pick can't be priced: name absent, CJ
     * options unavailable (no creds / outage / no lane), name not offered, or a null price —
     * an unpriceable upgrade falls back to today's flat charge, never an error.
     */
    public BigDecimal upgradeDelta(String countryCode, List<QuoteItem> items, String selectedLogisticName) {
        if (selectedLogisticName == null || selectedLogisticName.isBlank()) {
            return ZERO_2DP;
        }
        List<CjLogisticsOption> offered = options(countryCode, items);
        if (offered.isEmpty()) {
            return ZERO_2DP;
        }
        String wanted = selectedLogisticName.trim();
        CjLogisticsOption selected = offered.stream()
                .filter(o -> wanted.equalsIgnoreCase(o.getLogisticName()))
                .findFirst()
                .orElse(null);
        BigDecimal delta = delta(selected, cjOrderFacade.chooseLogistics(offered, null));
        return delta == null ? ZERO_2DP : delta;
    }

    /**
     * What one CJ basket is charged for shipping, and how the figure came about.
     *
     * @param flat          what the flat rule charges (0.00 when free shipping applied)
     * @param cjDefault     CJ's price for the default courier in store currency; null when CJ
     *                      gave none (outage, no lane, unresolvable line)
     * @param upgradeDelta  the surcharge for the customer's courier pick, 0.00 without one
     * @param realBase      what the real-freight rule charges before the upgrade delta
     * @param charged       the amount to charge: (realBase when the rule is on, else flat) + delta
     * @param realFreightOn whether the rule decided {@code charged}
     */
    public record FreightCharge(BigDecimal flat, BigDecimal cjDefault, BigDecimal upgradeDelta,
                                BigDecimal realBase, BigDecimal charged, boolean realFreightOn) {

        /** One line for the submit log; reads the same with the rule on or off. */
        public String describe() {
            return "flat " + flat + ", CJ default " + (cjDefault == null ? "unavailable" : cjDefault)
                    + ", upgrade " + upgradeDelta + ", charged " + charged
                    + (realFreightOn ? " (real freight on)"
                            : " (real freight off; on would charge " + realBase.add(upgradeDelta) + ")");
        }
    }

    /**
     * Landed cost step 1 — the ONE implementation of what a CJ basket pays for shipping, called
     * by the checkout preview, the freight-quote endpoint and submit so they cannot disagree.
     * <ul>
     *   <li>paying basket: the larger of the flat rule and CJ's default-courier price;</li>
     *   <li>free-shipping basket: CJ's price above the cap (default: the flat fee), never
     *       below zero;</li>
     *   <li>CJ price unavailable: the flat rule, unchanged — never an error;</li>
     *   <li>the courier upgrade delta is added on top in every case.</li>
     * </ul>
     * With the switch off the charge is flat + delta as before; the would-be figure is still
     * computed (from the same cached quote) so submit can log it.
     */
    public FreightCharge chargedFreight(BigDecimal flat, boolean freeShippingApplied, String countryCode,
                                        List<QuoteItem> items, String selectedLogisticName) {
        BigDecimal safeFlat = (flat == null ? BigDecimal.ZERO : flat).setScale(2, RoundingMode.HALF_UP);
        BigDecimal delta = upgradeDelta(countryCode, items, selectedLogisticName);
        if (delta == null) {
            delta = ZERO_2DP;
        }
        BigDecimal cjDefault = null;
        List<CjLogisticsOption> offered = options(countryCode, items);
        if (offered != null && !offered.isEmpty()) {
            CjLogisticsOption def = cjOrderFacade.chooseLogistics(offered, null);
            if (def != null && def.getLogisticPrice() != null && def.getLogisticPrice().signum() >= 0) {
                cjDefault = def.getLogisticPrice().setScale(2, RoundingMode.HALF_UP);
            }
        }
        BigDecimal realBase = realBase(safeFlat, freeShippingApplied, cjDefault);
        BigDecimal charged = (realFreightEnabled ? realBase : safeFlat).add(delta);
        return new FreightCharge(safeFlat, cjDefault, delta, realBase, charged, realFreightEnabled);
    }

    private BigDecimal realBase(BigDecimal flat, boolean freeShippingApplied, BigDecimal cjDefault) {
        if (cjDefault == null) {
            return flat;
        }
        if (!freeShippingApplied) {
            return flat.max(cjDefault);
        }
        BigDecimal cap = freeShippingCap;
        if (cap == null) {
            BigDecimal flatFee = SystemConfig.getFreight();
            cap = flatFee == null ? BigDecimal.ZERO : flatFee;
        }
        return cjDefault.subtract(cap).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Pairwise delta formula (shared with the freight-quote endpoint's per-option labels):
     * {@code max(0, option − default)}, 2dp. Null when the option itself can't be priced;
     * 0.00 when the default can't be (nothing to upgrade from ⇒ nothing extra to charge).
     */
    public static BigDecimal delta(CjLogisticsOption option, CjLogisticsOption defaultOption) {
        if (option == null || option.getLogisticPrice() == null) {
            return null;
        }
        if (defaultOption == null || defaultOption.getLogisticPrice() == null) {
            return ZERO_2DP;
        }
        return option.getLogisticPrice().subtract(defaultOption.getLogisticPrice())
                .max(BigDecimal.ZERO)
                .setScale(2, RoundingMode.HALF_UP);
    }

    private static final BigDecimal ZERO_2DP = BigDecimal.ZERO.setScale(2);

    /** USD → store currency on every option amount, 2dp HALF_UP; null amounts stay null. */
    private List<CjLogisticsOption> convert(List<CjLogisticsOption> options) {
        if (options == null || options.isEmpty()) {
            return List.of();
        }
        if (log.isDebugEnabled() && fxUsdEur.compareTo(BigDecimal.ONE) != 0) {
            options.forEach(o -> log.debug("CJ freight fx {}: {} {} -> {}", fxUsdEur,
                    o.getLogisticName(), o.getLogisticPrice(),
                    o.getLogisticPrice() == null
                            ? null : o.getLogisticPrice().multiply(fxUsdEur).setScale(2, RoundingMode.HALF_UP)));
        }
        return options.stream()
                .map(o -> new CjLogisticsOption(
                        o.getLogisticName(),
                        o.getLogisticPrice() == null
                                ? null
                                : o.getLogisticPrice().multiply(fxUsdEur).setScale(2, RoundingMode.HALF_UP),
                        o.getLogisticAging()))
                .collect(Collectors.toList());
    }

    private List<CjOrderPlacement.Line> resolveLines(List<QuoteItem> items) {
        List<CjOrderPlacement.Line> lines = new ArrayList<>(items.size());
        for (QuoteItem item : items) {
            if (item == null || item.productId() == null) {
                continue;
            }
            String vid = lineResolver.resolveVid(item.productId());
            int quantity = item.quantity() != null && item.quantity() > 0 ? item.quantity() : 1;
            lines.add(CjOrderPlacement.Line.builder().vid(vid).quantity(quantity).build());
        }
        return lines;
    }
}
