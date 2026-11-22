package org.linlinjava.litemall.goods.domain.deliverability;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.linlinjava.litemall.goods.domain.deliverability.Deliverability.Status;

/**
 * The ONE rule for "can this product reach our customers", read by the admin report and by the
 * retirement proposal. Pure: no I/O, no CJ call.
 *
 * <p>It is an INFERENCE from two things enrichment captures for free — CJ's product type and the
 * countries holding stock — combined with the lanes measured by the 2026-11-15 freight probe:
 * <ul>
 *   <li>Every product type except the supplier-shipped one leaves from China on CJ's own couriers
 *       and reached all four probed markets (66 of 66).</li>
 *   <li>A supplier-shipped product leaves from the supplier's warehouse and only on that
 *       country's lanes: {@code freightCalculate} from China returned nothing for 131 of 131.</li>
 * </ul>
 * The lanes are configuration, because they are a measurement that will age. A stock country with
 * no configured lane reaches nowhere — fail closed: an unknown lane must not read as deliverable.
 */
public final class DeliverabilityPolicy {

    private final List<String> markets;
    private final Set<String> supplierShippedTypes;
    private final Map<String, Set<String>> supplierLanes;

    /**
     * @param markets              countries we sell to, ISO-2, in display order
     * @param supplierShippedTypes CJ product types that ship from the supplier's own warehouse
     * @param supplierLanes        stock country → countries it can ship to (measured)
     */
    public DeliverabilityPolicy(List<String> markets, Set<String> supplierShippedTypes,
                                Map<String, Set<String>> supplierLanes) {
        this.markets = List.copyOf(markets);
        this.supplierShippedTypes = Set.copyOf(supplierShippedTypes);
        this.supplierLanes = Map.copyOf(supplierLanes);
    }

    public List<String> markets() {
        return markets;
    }

    /**
     * @param productType        CJ productType, null when never captured
     * @param warehouseCountries comma-separated stock countries, null when none were read
     * @param stockProbed        true when an inventory reading happened at all (V61 eu_stock_num
     *                           non-null) — separates "no stock location" from "never looked"
     * @param delistedStrikes    consecutive "no detail" answers from CJ
     */
    public Deliverability classify(String productType, String warehouseCountries, boolean stockProbed,
                                   int delistedStrikes) {
        if (delistedStrikes > 0) {
            return new Deliverability(Status.REMOVED, List.of(), markets,
                    "CJ reported no detail for this product at the last " + delistedStrikes
                            + " look(s): it has been removed from CJ's shelves.",
                    "Nothing to ship. The nightly delisting removes it after two consecutive answers;"
                            + " take it off sale now to stop it being ordered meanwhile.");
        }
        String type = productType == null ? "" : productType.trim().toUpperCase(Locale.ROOT);
        if (type.isEmpty()) {
            return new Deliverability(Status.UNKNOWN, List.of(), List.of(),
                    "Product type not captured yet — the enrichment rotation has not reached this"
                            + " product since capture began.", null);
        }
        if (!supplierShippedTypes.contains(type)) {
            return new Deliverability(Status.DELIVERABLE, markets, List.of(),
                    "Ships from China on CJ's own couriers (" + type + ").", null);
        }
        Set<String> origins = parse(warehouseCountries);
        if (origins.isEmpty()) {
            if (!stockProbed) {
                return new Deliverability(Status.UNKNOWN, List.of(), List.of(),
                        "Supplier-shipped, but its stock location has not been read yet.", null);
            }
            return new Deliverability(Status.UNDELIVERABLE, List.of(), markets,
                    "Supplier-shipped and CJ lists no warehouse holding it.",
                    "Nothing to ship from. Take it off sale.");
        }
        Set<String> reach = new LinkedHashSet<>();
        for (String origin : origins) {
            reach.addAll(supplierLanes.getOrDefault(origin, Set.of()));
        }
        List<String> yes = new ArrayList<>();
        List<String> no = new ArrayList<>();
        for (String market : markets) {
            (reach.contains(market) ? yes : no).add(market);
        }
        String from = String.join(", ", origins);
        if (yes.isEmpty()) {
            return new Deliverability(Status.UNDELIVERABLE, yes, no,
                    "Supplier-shipped from " + from + ": the supplier only ships on that country's"
                            + " domestic lanes, and none reaches a country we sell to.",
                    "Take it off sale, or source the same item as a China-shipped CJ listing. A"
                            + " forwarder in " + from + " would mean a second shipment plus import"
                            + " VAT and duty — a manual process, not something the shop can automate.");
        }
        if (no.isEmpty()) {
            return new Deliverability(Status.DELIVERABLE, yes, no,
                    "Supplier-shipped from " + from + ", with a lane to every country we sell to.",
                    "The order must be quoted and placed from " + from + ", not from China.");
        }
        return new Deliverability(Status.RESTRICTED, yes, no,
                "Supplier-shipped from " + from + ": reaches " + String.join(", ", yes)
                        + " only, not " + String.join(", ", no) + ".",
                "Sell it to " + String.join(", ", yes) + " addresses only. That needs the order"
                        + " service to quote and place from " + from + " and to refuse other"
                        + " destinations at checkout; until then it is refused by CJ after payment.");
    }

    private static Set<String> parse(String csv) {
        Set<String> out = new TreeSet<>();
        if (csv == null) {
            return out;
        }
        for (String part : csv.split(",")) {
            String cc = part.trim().toUpperCase(Locale.ROOT);
            if (!cc.isEmpty()) {
                out.add(cc);
            }
        }
        return out;
    }
}
