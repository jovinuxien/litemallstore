package org.linlinjava.litemall.goods.application.insight;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.linlinjava.litemall.db.service.LitemallCjProductService;
import org.linlinjava.litemall.goods.application.goods.WarehouseOriginService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Admin view of the EU-warehouse flag (user decision 2026-11-29: the "EU stock" chip left the
 * storefront cards; which products hold EU stock is an admin-side fact).
 *
 * <p>Two reads, both over the SAME measurement the storefront uses
 * ({@code litemall_cj_product.eu_stock_num > 0}, see {@link WarehouseOriginService}):
 * <ul>
 *   <li>{@link #report} — every ON-SALE CJ good whose last stock check found EU units, most units
 *       first, with the coverage totals that keep "not checked" apart from "checked, none".</li>
 *   <li>{@link #forGoods} — the flag for a page of goods ids (the admin goods list badges), on
 *       sale or not.</li>
 * </ul>
 * A reading is a measurement with a date, not live stock. No shared-module change: the list rides
 * the V65 deliverability row query, the per-id read rides the PDP's own lookup.
 */
@Service
public class EuStockAdminService {

    private static final Logger log = LoggerFactory.getLogger(EuStockAdminService.class);

    public static final int MAX_IDS = WarehouseOriginService.MAX_IDS;
    private static final long CACHE_MS = 60_000L;
    private static final int MAX_LIMIT = 200;
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final LitemallCjProductService cjProductStore;
    private final WarehouseOriginService originService;

    private volatile Snapshot cached;

    public EuStockAdminService(LitemallCjProductService cjProductStore, WarehouseOriginService originService) {
        this.cjProductStore = cjProductStore;
        this.originService = originService;
    }

    private record Row(int goodsId, String name, String picUrl, BigDecimal retailPrice, int euUnits,
                       List<String> euCountries, String checkedAt) {
    }

    private record Snapshot(long at, long onSale, long probed, List<Row> rows) {
    }

    public Map<String, Object> report(Integer page, Integer limit) {
        Snapshot s = snapshot();
        int size = limit == null || limit < 1 ? 50 : Math.min(limit, MAX_LIMIT);
        int pageNo = page == null || page < 1 ? 1 : page;
        int from = Math.min((pageNo - 1) * size, s.rows().size());
        int to = Math.min(from + size, s.rows().size());

        List<Map<String, Object>> list = new ArrayList<>();
        for (Row row : s.rows().subList(from, to)) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("goodsId", row.goodsId());
            out.put("name", row.name());
            out.put("picUrl", row.picUrl());
            out.put("retailPrice", row.retailPrice());
            out.put("euUnits", row.euUnits());
            out.put("euCountries", row.euCountries());
            out.put("checkedAt", row.checkedAt());
            list.add(out);
        }

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("onSale", s.onSale());
        // "checked" is the denominator: an unchecked product is unknown, not "no EU stock".
        totals.put("checked", s.probed());
        totals.put("euStocked", s.rows().size());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totals", totals);
        out.put("list", list);
        out.put("total", s.rows().size());
        out.put("page", pageNo);
        out.put("limit", size);
        out.put("pages", (s.rows().size() + size - 1) / size);
        return out;
    }

    /**
     * Rows ONLY for goods with a measured, non-zero EU reading; everything else is absent.
     *
     * @throws IllegalArgumentException when more than {@link #MAX_IDS} distinct ids are asked for
     */
    public Map<String, Object> forGoods(Collection<Integer> goodsIds) {
        LinkedHashSet<Integer> ids = new LinkedHashSet<>(goodsIds == null ? List.of() : goodsIds);
        if (ids.size() > MAX_IDS) {
            throw new IllegalArgumentException("at most " + MAX_IDS + " ids per request");
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (Integer id : ids) {
            try {
                originService.measuredEuStock(id).ifPresent(reading -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("goodsId", id);
                    out.put("euUnits", reading.units());
                    out.put("euCountries", reading.countries());
                    list.add(out);
                });
            } catch (RuntimeException ex) {
                // One unreadable row must not blank the badges of the whole page.
                log.warn("EU stock lookup failed for goods {}: {}", id, ex.toString());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        return out;
    }

    private Snapshot snapshot() {
        Snapshot s = cached;
        long now = System.currentTimeMillis();
        if (s == null || now - s.at() > CACHE_MS) {
            s = load(now);
            cached = s;
        }
        return s;
    }

    private Snapshot load(long now) {
        long onSale = 0;
        long probed = 0;
        List<Row> rows = new ArrayList<>();
        for (Map<String, Object> raw : cjProductStore.onSaleDeliverabilityRows()) {
            if (!(raw.get("goodsId") instanceof Number goodsId)) {
                continue;
            }
            onSale++;
            if (!(raw.get("euStockNum") instanceof Number units)) {
                continue;
            }
            probed++;
            if (units.intValue() <= 0) {
                continue;
            }
            Object warehouses = raw.get("warehouseCountries");
            rows.add(new Row(goodsId.intValue(), str(raw.get("name")), str(raw.get("picUrl")),
                    raw.get("retailPrice") instanceof BigDecimal b ? b : null, units.intValue(),
                    originService.euCountriesOf(warehouses == null ? null : String.valueOf(warehouses)),
                    minute(raw.get("enrichedTime"))));
        }
        rows.sort(Comparator.comparingInt(Row::euUnits).reversed().thenComparingInt(Row::goodsId));
        return new Snapshot(now, onSale, probed, rows);
    }

    /** A STRING on purpose: this module serialises LocalDateTime as an array. */
    private static String minute(Object v) {
        java.time.LocalDateTime t = v instanceof java.time.LocalDateTime l ? l
                : v instanceof java.sql.Timestamp ts ? ts.toLocalDateTime() : null;
        return t == null ? null : t.format(MINUTE);
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }
}
