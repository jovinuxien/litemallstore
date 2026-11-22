package org.linlinjava.litemall.goods.domain.deliverability;

import java.util.List;

/**
 * Where one catalogue product can be delivered, as far as the catalogue knows BEFORE any order.
 *
 * @param status          see {@link Status}
 * @param deliverableTo   markets (ISO-2) the product can reach; empty unless status says so
 * @param notDeliverableTo markets it cannot reach
 * @param reason          one plain sentence an administrator can act on
 * @param remedy          what could make it shippable, or null when nothing is needed
 */
public record Deliverability(Status status, List<String> deliverableTo, List<String> notDeliverableTo,
                             String reason, String remedy) {

    public enum Status {
        /** Reaches every market we sell to. */
        DELIVERABLE,
        /** Reaches some markets only (e.g. German supplier stock: Germany only). */
        RESTRICTED,
        /** No courier to any market we sell to. */
        UNDELIVERABLE,
        /** CJ answered "no detail" for this product at the last look — removed from its shelves. */
        REMOVED,
        /** Not enough captured to say. Never treated as deliverable or undeliverable. */
        UNKNOWN;

        public String key() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }
}
