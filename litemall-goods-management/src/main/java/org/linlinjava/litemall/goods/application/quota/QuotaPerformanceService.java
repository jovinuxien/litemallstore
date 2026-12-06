package org.linlinjava.litemall.goods.application.quota;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.linlinjava.litemall.db.dao.CatalogQuotaMapper;
import org.linlinjava.litemall.goods.domain.quota.QuotaPerformance;
import org.linlinjava.litemall.goods.domain.quota.QuotaPerformance.Bucket;
import org.linlinjava.litemall.goods.domain.quota.QuotaPerformance.Figures;
import org.springframework.stereotype.Service;

/**
 * Which segment sells, and when (quota model stage 2). Read-only over tables that already exist:
 * paid orders, the first-party event log and the signed-in footprint list. No new table, no
 * nightly job, no CJ call.
 *
 * <p>What the numbers are, exactly:
 * <ul>
 *   <li><b>units / revenue</b> — order lines of orders that are paid and neither refunded nor
 *       deleted, counted on the day of payment. Revenue is unit price × quantity: no freight,
 *       before order-level discounts.</li>
 *   <li><b>grossProfit</b> — revenue minus the cost stored today, over the lines whose cost is
 *       captured only; {@code costedUnits} says how many units that is. Null when none.</li>
 *   <li><b>views / addToCart</b> — the event log, so only visitors who accepted tracking.</li>
 *   <li><b>signedInViews</b> — product pages opened while signed in. A signed-in visitor who also
 *       accepted tracking is in both view counts; they are never added together here.</li>
 * </ul>
 * A product counts for the segment its category belongs to TODAY (the segment's title rule is
 * not applied). Everything else is reported under {@code unassigned}.
 */
@Service
public class QuotaPerformanceService {

    static final int MAX_RANGE_DAYS = 800;
    static final int DEFAULT_WEEKS = 12;
    static final int DEFAULT_MONTHS = 12;

    private final CatalogQuotaMapper quotaMapper;
    private final QuotaSegments segments;

    public QuotaPerformanceService(CatalogQuotaMapper quotaMapper, QuotaSegments segments) {
        this.quotaMapper = quotaMapper;
        this.segments = segments;
    }

    /**
     * @param from   first day, inclusive; null = 12 periods back from {@code to}
     * @param to     last day, inclusive; null = today
     * @param bucket "week" (default) or "month"
     */
    public CatalogQuotaService.Result performance(LocalDate from, LocalDate to, String bucket, LocalDate today) {
        Bucket b = Bucket.of(bucket);
        if (b == null) {
            return refuse("bucket must be week or month");
        }
        LocalDate last = to == null ? today : to;
        LocalDate first = from != null ? from
                : b == Bucket.WEEK ? b.startOf(last).minusWeeks(DEFAULT_WEEKS - 1)
                : b.startOf(last).minusMonths(DEFAULT_MONTHS - 1);
        if (first.isAfter(last)) {
            return refuse("from must not be after to");
        }
        if (ChronoUnit.DAYS.between(first, last) > MAX_RANGE_DAYS) {
            return refuse("range too long: at most " + MAX_RANGE_DAYS + " days");
        }

        List<QuotaSegments.Segment> enabled = segments.enabled();
        List<String> keys = new ArrayList<>();
        for (QuotaSegments.Segment s : enabled) {
            keys.add(s.key());
        }
        keys.add(CatalogQuotaService.UNASSIGNED);
        QuotaPerformance perf = new QuotaPerformance(first, last, b, keys);

        LocalDateTime start = first.atStartOfDay();
        LocalDateTime end = last.plusDays(1).atStartOfDay();
        for (Map<String, Object> row : quotaMapper.selectSalesByDayCategory(start, end)) {
            Figures f = perf.at(segmentOf(row), day(row));
            if (f != null) {
                f.addSales(asLong(row.get("units")), asDecimal(row.get("revenue")),
                        asLong(row.get("costedUnits")), asDecimal(row.get("grossProfit")));
            }
        }
        for (Map<String, Object> row : quotaMapper.selectEventsByDayCategory(start, end)) {
            Figures f = perf.at(segmentOf(row), day(row));
            if (f == null) {
                continue;
            }
            if ("add_to_cart".equals(row.get("eventType"))) {
                f.addAddToCart(asLong(row.get("n")));
            } else {
                f.addViews(asLong(row.get("n")));
            }
        }
        for (Map<String, Object> row : quotaMapper.selectFootprintsByDayCategory(start, end)) {
            Figures f = perf.at(segmentOf(row), day(row));
            if (f != null) {
                f.addSignedInViews(asLong(row.get("n")));
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (QuotaSegments.Segment s : enabled) {
            rows.add(segmentRow(perf, s.key(), s.name(), s.sharePct()));
        }
        rows.add(segmentRow(perf, CatalogQuotaService.UNASSIGNED, "Outside every segment", null));

        List<String> ranking = new ArrayList<>();
        enabled.stream()
                .sorted(Comparator.comparingLong((QuotaSegments.Segment s) -> perf.totalOf(s.key()).units())
                        .reversed())
                .filter(s -> perf.totalOf(s.key()).units() > 0)
                .forEach(s -> ranking.add(s.key()));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", first.toString());
        out.put("to", last.toString());
        out.put("bucket", b.name().toLowerCase());
        List<String> periods = new ArrayList<>();
        for (LocalDate p : perf.periods()) {
            periods.add(p.toString());
        }
        out.put("periods", periods);
        out.put("segments", rows);
        out.put("rankedByUnits", ranking);
        out.put("notes", List.of(
                "units and revenue: paid orders that were not refunded or deleted, on the day of payment; "
                        + "revenue is goods value without freight and before order discounts",
                "grossProfit: against the cost stored today, for sold units with a captured cost only "
                        + "(costedUnits); null when none",
                "views and addToCart: visitors who accepted tracking only",
                "signedInViews: product pages opened while signed in; overlaps with views, never add them",
                "a product counts for the segment its category belongs to today"));
        return new CatalogQuotaService.Result(out, null, null);
    }

    private Map<String, Object> segmentRow(QuotaPerformance perf, String key, String name, BigDecimal sharePct) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("key", key);
        row.put("name", name);
        row.put("sharePct", sharePct);
        row.put("totals", figures(perf.totalOf(key)));
        LocalDate best = perf.bestPeriodOf(key);
        row.put("bestPeriod", best == null ? null : best.toString());
        List<Map<String, Object>> periods = new ArrayList<>();
        for (Map.Entry<LocalDate, Figures> e : perf.periodsOf(key).entrySet()) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("start", e.getKey().toString());
            p.putAll(figures(e.getValue()));
            periods.add(p);
        }
        row.put("periods", periods);
        return row;
    }

    private static Map<String, Object> figures(Figures f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("views", f.views());
        m.put("signedInViews", f.signedInViews());
        m.put("addToCart", f.addToCart());
        m.put("units", f.units());
        m.put("revenue", f.revenue());
        m.put("grossProfit", f.grossProfit());
        m.put("costedUnits", f.costedUnits());
        return m;
    }

    private String segmentOf(Map<String, Object> row) {
        Object cat = row.get("categoryId");
        QuotaSegments.Segment s = cat instanceof Number n ? segments.ofCategory(n.intValue()) : null;
        return s == null ? CatalogQuotaService.UNASSIGNED : s.key();
    }

    private static LocalDate day(Map<String, Object> row) {
        Object d = row.get("day");
        if (d == null) {
            return null;
        }
        if (d instanceof LocalDate ld) {
            return ld;
        }
        if (d instanceof java.sql.Date sd) {
            return sd.toLocalDate();
        }
        String s = d.toString();
        try {
            return LocalDate.parse(s.length() > 10 ? s.substring(0, 10) : s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static long asLong(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }

    private static BigDecimal asDecimal(Object o) {
        if (o instanceof BigDecimal bd) {
            return bd;
        }
        return o instanceof Number n ? new BigDecimal(n.toString()) : null;
    }

    private static CatalogQuotaService.Result refuse(String message) {
        return new CatalogQuotaService.Result(null, 402, message);
    }
}
