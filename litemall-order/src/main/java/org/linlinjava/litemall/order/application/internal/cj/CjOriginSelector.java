package org.linlinjava.litemall.order.application.internal.cj;

import org.linlinjava.litemall.order.infrastructure.services.acl.facades.CjDropshipOrderFacade;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.CjStockFacade;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjLogisticsOption;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjLogisticsQuote;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjOrderPlacement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Decides which CJ warehouse country one basket ships from, and whether it can be delivered
 * at all. A CJ order has exactly ONE origin, so the answer is per basket.
 *
 * <p>With multi-origin on: the candidate origins are the countries where EVERY line has the
 * requested quantity in stock (CJ's live {@code queryByVid} answer), tried in the configured
 * priority order (default DE first for speed, then CN, then any other warehouse); the
 * configured default origin is always tried too, because factory-fulfilled listings can ship
 * from it without a warehouse row. The first origin CJ offers a courier from wins. At most
 * {@link #MAX_ORIGINS} origins are quoted per basket.
 *
 * <p>With multi-origin off (the default) only the configured default origin is quoted — the
 * same single freightCalculate call as before this class existed.
 *
 * <p>The verdict is {@link Verdict#UNDELIVERABLE} only when CJ answered every question and
 * no origin works; any missing answer yields {@link Verdict#UNKNOWN}, which callers treat as
 * "carry on as before" — an outage never blocks a sale.
 */
@Service
public class CjOriginSelector {

    private static final Logger log = LoggerFactory.getLogger(CjOriginSelector.class);

    /** Upper bound on freightCalculate calls for one basket (CJ is ~1 QPS account-wide). */
    static final int MAX_ORIGINS = 3;

    public enum Verdict {
        /** CJ offers at least one courier from {@code origin}. */
        DELIVERABLE,
        /** CJ answered everything: no origin holding the goods has a courier to the address. */
        UNDELIVERABLE,
        /** Something was not answered; nothing may be concluded. */
        UNKNOWN
    }

    /**
     * @param verdict   see {@link Verdict}
     * @param origin    the ship-from country: the winner when deliverable, else the default
     * @param options   the couriers CJ offers from {@code origin} (CJ's prices, unconverted)
     * @param split     true when undeliverable because no single warehouse country holds
     *                  every line (each line is in stock somewhere, just not together)
     * @param tried     the origins quoted, in order — for the log
     */
    public record OriginPlan(Verdict verdict, String origin, List<CjLogisticsOption> options,
                             boolean split, List<String> tried) {

        public boolean deliverable() {
            return verdict == Verdict.DELIVERABLE;
        }

        public boolean undeliverable() {
            return verdict == Verdict.UNDELIVERABLE;
        }

        public OriginPlan withOptions(List<CjLogisticsOption> converted) {
            return new OriginPlan(verdict, origin, converted, split, tried);
        }
    }

    private final CjDropshipOrderFacade cjOrderFacade;
    private final CjStockFacade stockFacade;
    private final boolean multiOriginEnabled;
    private final List<String> priority;

    @Autowired
    public CjOriginSelector(CjDropshipOrderFacade cjOrderFacade, CjStockFacade stockFacade,
                            @Value("${litemall.order.cj.multi-origin-enabled:false}") boolean multiOriginEnabled,
                            @Value("${litemall.order.cj.origin-priority:DE,CN}") String originPriority) {
        this.cjOrderFacade = cjOrderFacade;
        this.stockFacade = stockFacade;
        this.multiOriginEnabled = multiOriginEnabled && stockFacade != null;
        this.priority = parsePriority(originPriority);
        if (this.multiOriginEnabled) {
            log.info("CJ multi-origin: ENABLED (ship from the first warehouse country with stock and a courier; priority {})",
                    this.priority);
        } else {
            log.info("CJ multi-origin: DISABLED — every CJ basket is quoted and placed from the default origin");
        }
    }

    /** Multi-origin off: the pre-existing single-origin behaviour. */
    public static CjOriginSelector singleOrigin(CjDropshipOrderFacade cjOrderFacade) {
        return new CjOriginSelector(cjOrderFacade, null, false, "");
    }

    public boolean isMultiOriginEnabled() {
        return multiOriginEnabled;
    }

    static List<String> parsePriority(String raw) {
        List<String> out = new ArrayList<>();
        if (raw != null) {
            for (String token : raw.split(",")) {
                String code = token.trim().toUpperCase(Locale.ROOT);
                if (!code.isEmpty() && !out.contains(code)) {
                    out.add(code);
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * @param preferredLogisticName the customer's courier pick, or null. When several origins
     *                              are tried, one that still offers the pick wins over an
     *                              earlier one that does not (placement keeps the promise made
     *                              at checkout); checkout itself passes null.
     */
    public OriginPlan plan(String destinationCountry, List<CjOrderPlacement.Line> lines,
                           String preferredLogisticName) {
        String fallbackOrigin = defaultOrigin();
        if (destinationCountry == null || destinationCountry.isBlank() || lines == null || lines.isEmpty()) {
            return new OriginPlan(Verdict.UNKNOWN, fallbackOrigin, List.of(), false, List.of());
        }
        String destination = destinationCountry.trim().toUpperCase(Locale.ROOT);

        List<String> candidates;
        boolean split = false;
        if (!multiOriginEnabled) {
            candidates = List.of(fallbackOrigin);
        } else {
            Optional<StockView> stock = stockView(lines);
            if (stock.isEmpty()) {
                // Stock location unknown for at least one line: quote the default origin only.
                // A courier there is still a real answer; "none" proves nothing.
                CjLogisticsQuote quote = quoteFrom(fallbackOrigin, destination, lines);
                return quote.hasOptions()
                        ? new OriginPlan(Verdict.DELIVERABLE, fallbackOrigin, quote.options(), false, List.of(fallbackOrigin))
                        : new OriginPlan(Verdict.UNKNOWN, fallbackOrigin, List.of(), false, List.of(fallbackOrigin));
            }
            candidates = orderCandidates(stock.get().common(), fallbackOrigin);
            split = stock.get().common().isEmpty() && stock.get().everyLineStockedSomewhere();
        }

        List<String> tried = new ArrayList<>();
        boolean allAnswered = true;
        OriginPlan first = null;
        for (String origin : candidates) {
            CjLogisticsQuote quote = quoteFrom(origin, destination, lines);
            tried.add(origin);
            if (!quote.answered()) {
                allAnswered = false;
                continue;
            }
            if (!quote.hasOptions()) {
                continue;
            }
            OriginPlan hit = new OriginPlan(Verdict.DELIVERABLE, origin, quote.options(), false, List.copyOf(tried));
            if (!hasText(preferredLogisticName) || offers(quote.options(), preferredLogisticName)) {
                return hit;
            }
            if (first == null) {
                first = hit;
            }
        }
        if (first != null) {
            return new OriginPlan(Verdict.DELIVERABLE, first.origin(), first.options(), false, List.copyOf(tried));
        }
        if (!allAnswered) {
            return new OriginPlan(Verdict.UNKNOWN, fallbackOrigin, List.of(), false, List.copyOf(tried));
        }
        return new OriginPlan(Verdict.UNDELIVERABLE, fallbackOrigin, List.of(), split, List.copyOf(tried));
    }

    /** Priority countries first, then the rest as CJ listed them; default origin always included. */
    private List<String> orderCandidates(Set<String> stocked, String fallbackOrigin) {
        List<String> ordered = new ArrayList<>();
        for (String code : priority) {
            if (stocked.contains(code)) {
                ordered.add(code);
            }
        }
        for (String code : stocked) {
            if (!ordered.contains(code)) {
                ordered.add(code);
            }
        }
        if (!ordered.contains(fallbackOrigin)) {
            if (ordered.size() >= MAX_ORIGINS) {
                ordered = new ArrayList<>(ordered.subList(0, MAX_ORIGINS - 1));
            }
            ordered.add(fallbackOrigin);
        } else if (ordered.size() > MAX_ORIGINS) {
            List<String> cut = new ArrayList<>(ordered.subList(0, MAX_ORIGINS));
            if (!cut.contains(fallbackOrigin)) {
                cut.set(MAX_ORIGINS - 1, fallbackOrigin);
            }
            ordered = cut;
        }
        return ordered;
    }

    /** Countries holding every line's quantity; empty Optional when any line's stock is unknown. */
    private Optional<StockView> stockView(List<CjOrderPlacement.Line> lines) {
        Map<String, Integer> requested = new LinkedHashMap<>();
        for (CjOrderPlacement.Line line : lines) {
            if (line == null || !hasText(line.getVid())) {
                return Optional.empty();
            }
            requested.merge(line.getVid(), Math.max(1, line.getQuantity()), Integer::sum);
        }
        Set<String> common = null;
        boolean everyLineSomewhere = true;
        for (Map.Entry<String, Integer> entry : requested.entrySet()) {
            Optional<Map<String, Integer>> byCountry = stockFacade.warehouseStock(entry.getKey());
            if (byCountry == null || byCountry.isEmpty()) {
                return Optional.empty();
            }
            Set<String> enough = new LinkedHashSet<>();
            byCountry.get().forEach((country, units) -> {
                if (hasText(country) && units != null && units >= entry.getValue()) {
                    enough.add(country.trim().toUpperCase(Locale.ROOT));
                }
            });
            if (enough.isEmpty()) {
                everyLineSomewhere = false;
            }
            if (common == null) {
                common = enough;
            } else {
                common.retainAll(enough);
            }
        }
        return Optional.of(new StockView(common == null ? Set.of() : common, everyLineSomewhere));
    }

    private record StockView(Set<String> common, boolean everyLineStockedSomewhere) {}

    private CjLogisticsQuote quoteFrom(String origin, String destination, List<CjOrderPlacement.Line> lines) {
        CjLogisticsQuote quote = cjOrderFacade.quoteLogisticsFrom(origin, destination, lines);
        if (quote != null) {
            return quote;
        }
        // A facade that predates per-origin quoting: its plain list cannot tell "no lane" from
        // "no answer", so an empty one counts as unanswered.
        List<CjLogisticsOption> legacy = cjOrderFacade.quoteLogisticsOptions(destination, lines);
        return legacy == null || legacy.isEmpty() ? CjLogisticsQuote.unknown() : new CjLogisticsQuote(true, legacy);
    }

    private String defaultOrigin() {
        String origin = cjOrderFacade.defaultOriginCountryCode();
        return hasText(origin) ? origin.trim().toUpperCase(Locale.ROOT) : "CN";
    }

    private static boolean offers(List<CjLogisticsOption> options, String name) {
        String wanted = name.trim();
        return options.stream().anyMatch(o -> wanted.equalsIgnoreCase(o.getLogisticName()));
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
