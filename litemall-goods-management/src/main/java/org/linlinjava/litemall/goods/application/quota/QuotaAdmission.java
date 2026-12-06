package org.linlinjava.litemall.goods.application.quota;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.linlinjava.litemall.db.dao.CatalogQuotaMapper;
import org.linlinjava.litemall.goods.domain.quota.QuotaPlan;
import org.linlinjava.litemall.goods.infrastructure.configuration.InventoryFlowProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Decides whether a NEW good may land on sale under the quota model. This is the standing rule
 * that keeps the mix from drifting: the CJ pipeline keeps mirroring every category, and the
 * promote's insert branch is where every new product would otherwise go on sale (the Wave-26
 * lesson — 328 goods outside the anchor in one night).
 *
 * <p>It applies to new goods only, exactly like the anchor rule it replaces, so goods an admin
 * (or a fill) put on sale are never taken off by it.
 *
 * <p>Counts are a ten-minute snapshot of the database plus what this object admitted since. A
 * promote run inserts at most a few thousand rows, so the snapshot cannot overshoot a segment by
 * more than what the band already tolerates.
 */
@Component
public class QuotaAdmission {

    private static final Logger log = LoggerFactory.getLogger(QuotaAdmission.class);
    private static final long TTL_MS = 10 * 60 * 1000L;

    public enum Decision {
        /** The model is off: the caller applies its previous rule. */
        NOT_ACTIVE,
        ADMIT,
        /** The category belongs to no segment. */
        NO_SEGMENT,
        /** The title names something the segment keeps out. */
        TITLE_EXCLUDED,
        /** The segment is at the top of its band. */
        SEGMENT_FULL,
        /** The store is at its cap. */
        CAP_REACHED;

        public boolean onSale() {
            return this == ADMIT;
        }
    }

    private final QuotaSegments segments;
    private final CatalogQuotaMapper quotaMapper;
    private final InventoryFlowProperties properties;

    private Map<String, Long> onSaleBySegment = new HashMap<>();
    private long totalOnSale = 0;
    private long countedAt = 0L;

    public QuotaAdmission(QuotaSegments segments, CatalogQuotaMapper quotaMapper,
                          InventoryFlowProperties properties) {
        this.segments = segments;
        this.quotaMapper = quotaMapper;
        this.properties = properties;
    }

    public synchronized Decision admitNew(Integer categoryId, String title) {
        if (!segments.active()) {
            return Decision.NOT_ACTIVE;
        }
        QuotaSegments.Segment segment = segments.ofCategory(categoryId);
        if (segment == null) {
            return Decision.NO_SEGMENT;
        }
        if (!segment.titleAllowed(title)) {
            return Decision.TITLE_EXCLUDED;
        }
        refreshIfStale();
        int cap = properties.getCatalogTarget();
        if (totalOnSale >= cap) {
            return Decision.CAP_REACHED;
        }
        int target = QuotaPlan.targetOf(cap, segment.sharePct());
        long high = Math.round(target * (1.0 + properties.getQuotaBand()));
        long current = onSaleBySegment.getOrDefault(segment.key(), 0L);
        if (current >= high) {
            return Decision.SEGMENT_FULL;
        }
        onSaleBySegment.put(segment.key(), current + 1);
        totalOnSale++;
        return Decision.ADMIT;
    }

    /** Drop the snapshot (after a fill, a trim or a segment edit). */
    public synchronized void invalidate() {
        countedAt = 0L;
    }

    private void refreshIfStale() {
        if (System.currentTimeMillis() - countedAt < TTL_MS) {
            return;
        }
        try {
            Map<String, Long> fresh = new HashMap<>();
            long total = 0;
            List<Map<String, Object>> rows = quotaMapper.countCjByCategory();
            for (Map<String, Object> row : rows) {
                long onSale = asLong(row.get("onSale"));
                total += onSale;
                Object cat = row.get("categoryId");
                QuotaSegments.Segment s = cat instanceof Number n ? segments.ofCategory(n.intValue()) : null;
                if (s != null) {
                    fresh.merge(s.key(), onSale, Long::sum);
                }
            }
            onSaleBySegment = fresh;
            totalOnSale = total;
        } catch (RuntimeException e) {
            // Keep the previous counts: admitting against slightly old numbers is bounded by the
            // band, whereas refusing everything would silently stop new arrivals.
            log.warn("quota admission: on-sale counts unreadable — keeping the previous snapshot: {}",
                    e.getMessage());
        }
        countedAt = System.currentTimeMillis();
    }

    static long asLong(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }
}
