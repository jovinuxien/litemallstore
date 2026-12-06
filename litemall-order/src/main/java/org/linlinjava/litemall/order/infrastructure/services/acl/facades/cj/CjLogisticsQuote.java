package org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj;

import java.util.List;

/**
 * One freightCalculate answer for a single origin → destination pair.
 *
 * @param answered whether CJ actually answered. {@code true} with an empty list means "CJ
 *                 offers no courier on this lane" — a fact; {@code false} means the call
 *                 failed (outage, breaker, auth) and nothing is known about the lane.
 * @param options  the couriers offered, in CJ's order; never null
 */
public record CjLogisticsQuote(boolean answered, List<CjLogisticsOption> options) {

    public CjLogisticsQuote {
        options = options == null ? List.of() : List.copyOf(options);
    }

    public static CjLogisticsQuote unknown() {
        return new CjLogisticsQuote(false, List.of());
    }

    public boolean hasOptions() {
        return !options.isEmpty();
    }
}
