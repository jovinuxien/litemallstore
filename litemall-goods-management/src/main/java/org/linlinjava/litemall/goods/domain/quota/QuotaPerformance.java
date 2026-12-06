package org.linlinjava.litemall.goods.domain.quota;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Folds per-day figures into weeks or months, per segment. Pure: no database, no clock.
 *
 * <p>A week starts on Monday. A period is named by its first day; the first and last period of a
 * range may be partial (the range's own dates say where it was cut).
 */
public final class QuotaPerformance {

    public enum Bucket {
        WEEK, MONTH;

        public static Bucket of(String s) {
            if (s == null || s.isBlank() || "week".equalsIgnoreCase(s.trim())) {
                return WEEK;
            }
            if ("month".equalsIgnoreCase(s.trim())) {
                return MONTH;
            }
            return null;
        }

        public LocalDate startOf(LocalDate day) {
            return this == WEEK
                    ? day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    : day.withDayOfMonth(1);
        }

        public LocalDate next(LocalDate start) {
            return this == WEEK ? start.plusWeeks(1) : start.plusMonths(1);
        }
    }

    /** The figures of one segment in one period (or over the whole range). */
    public static final class Figures {
        private long views;
        private long signedInViews;
        private long addToCart;
        private long units;
        private long costedUnits;
        private BigDecimal revenue = BigDecimal.ZERO;
        private BigDecimal grossProfit = BigDecimal.ZERO;

        public void addViews(long n) {
            views += n;
        }

        public void addSignedInViews(long n) {
            signedInViews += n;
        }

        public void addAddToCart(long n) {
            addToCart += n;
        }

        public void addSales(long unitsSold, BigDecimal revenueOfThem, long unitsWithCost, BigDecimal profitOfThose) {
            units += unitsSold;
            costedUnits += unitsWithCost;
            if (revenueOfThem != null) {
                revenue = revenue.add(revenueOfThem);
            }
            if (profitOfThose != null) {
                grossProfit = grossProfit.add(profitOfThose);
            }
        }

        void add(Figures o) {
            views += o.views;
            signedInViews += o.signedInViews;
            addToCart += o.addToCart;
            units += o.units;
            costedUnits += o.costedUnits;
            revenue = revenue.add(o.revenue);
            grossProfit = grossProfit.add(o.grossProfit);
        }

        public long views() {
            return views;
        }

        public long signedInViews() {
            return signedInViews;
        }

        public long addToCart() {
            return addToCart;
        }

        public long units() {
            return units;
        }

        public long costedUnits() {
            return costedUnits;
        }

        public BigDecimal revenue() {
            return revenue.setScale(2, RoundingMode.HALF_UP);
        }

        /** Null when no sold unit has a captured cost: unknown is not zero. */
        public BigDecimal grossProfit() {
            return costedUnits == 0 ? null : grossProfit.setScale(2, RoundingMode.HALF_UP);
        }

        public boolean empty() {
            return views == 0 && signedInViews == 0 && addToCart == 0 && units == 0;
        }
    }

    private final Bucket bucket;
    private final List<LocalDate> periods;
    private final Map<String, Map<LocalDate, Figures>> bySegment = new LinkedHashMap<>();

    /** @param from first day, inclusive; @param to last day, inclusive */
    public QuotaPerformance(LocalDate from, LocalDate to, Bucket bucket, List<String> segmentKeys) {
        this.bucket = bucket;
        List<LocalDate> starts = new ArrayList<>();
        for (LocalDate p = bucket.startOf(from); !p.isAfter(to); p = bucket.next(p)) {
            starts.add(p);
        }
        this.periods = List.copyOf(starts);
        for (String key : segmentKeys) {
            bySegment.put(key, new LinkedHashMap<>());
        }
    }

    /** The figures to add to, for a segment on a day. Null when the day is outside the range or the key unknown. */
    public Figures at(String segmentKey, LocalDate day) {
        Map<LocalDate, Figures> row = bySegment.get(segmentKey);
        if (row == null || day == null) {
            return null;
        }
        LocalDate start = bucket.startOf(day);
        if (!periods.contains(start)) {
            return null;
        }
        return row.computeIfAbsent(start, k -> new Figures());
    }

    public List<LocalDate> periods() {
        return periods;
    }

    /** One entry per period of the range, in order; a period with nothing in it is all zeros. */
    public Map<LocalDate, Figures> periodsOf(String segmentKey) {
        Map<LocalDate, Figures> out = new LinkedHashMap<>();
        Map<LocalDate, Figures> row = bySegment.getOrDefault(segmentKey, Map.of());
        for (LocalDate p : periods) {
            out.put(p, row.getOrDefault(p, new Figures()));
        }
        return out;
    }

    public Figures totalOf(String segmentKey) {
        Figures total = new Figures();
        for (Figures f : bySegment.getOrDefault(segmentKey, Map.of()).values()) {
            total.add(f);
        }
        return total;
    }

    /** The period in which the segment sold the most units (earliest on a tie); null if it sold nothing. */
    public LocalDate bestPeriodOf(String segmentKey) {
        LocalDate best = null;
        long most = 0;
        for (Map.Entry<LocalDate, Figures> e : periodsOf(segmentKey).entrySet()) {
            if (e.getValue().units() > most) {
                most = e.getValue().units();
                best = e.getKey();
            }
        }
        return best;
    }
}
