package org.linlinjava.litemall.goods.domain.quota;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The arithmetic of the category quota model, with no I/O: given the overall cap, each segment's
 * share and what is on sale now, how many items each segment is meant to hold, how much room it
 * has, and how much it must give back when the store is over its cap.
 *
 * <p>Rules (user decisions, 2026-12-06):
 * <ul>
 *   <li>The CAP is the only hard number. Shares are targets.</li>
 *   <li>A segment is "on target" inside a tolerance band around its target (default 10%).</li>
 *   <li>Shares may add up to less than 100%: the rest is a reserve any segment may borrow, and so
 *       is room another segment cannot fill. Borrowing is bounded only by the cap.</li>
 *   <li>Nothing is taken from a segment while the store is at or under its cap. Over the cap, the
 *       excess comes first from goods that belong to no segment, then from the segments that are
 *       above their own target, in proportion to how far above — never below the target.</li>
 * </ul>
 */
public final class QuotaPlan {

    /** Input: one segment as measured. */
    public record Segment(String key, BigDecimal sharePct, long onSale) {
    }

    /** Output: one segment as planned. */
    public record Line(String key, BigDecimal sharePct, int target, int low, int high, long onSale,
                       Status status, long excess, long trim, long room) {
    }

    public enum Status {
        UNDER, ON_TARGET, OVER;

        public String key() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    private final int cap;
    private final long totalOnSale;
    private final long unassignedOnSale;
    private final long headroom;
    private final long overCap;
    private final long trimUnassigned;
    private final List<Line> lines;

    private QuotaPlan(int cap, long totalOnSale, long unassignedOnSale, long headroom, long overCap,
                      long trimUnassigned, List<Line> lines) {
        this.cap = cap;
        this.totalOnSale = totalOnSale;
        this.unassignedOnSale = unassignedOnSale;
        this.headroom = headroom;
        this.overCap = overCap;
        this.trimUnassigned = trimUnassigned;
        this.lines = List.copyOf(lines);
    }

    /**
     * @param cap              hard ceiling on goods on sale
     * @param segments         enabled segments with their on-sale counts
     * @param unassignedOnSale on-sale goods that belong to no segment
     * @param band             tolerance around a target, as a fraction (0.10 = ±10%)
     */
    public static QuotaPlan of(int cap, List<Segment> segments, long unassignedOnSale, double band) {
        int safeCap = Math.max(0, cap);
        double safeBand = Math.max(0.0, Math.min(1.0, band));
        long total = Math.max(0, unassignedOnSale);
        for (Segment s : segments) {
            total += Math.max(0, s.onSale());
        }
        long headroom = Math.max(0, safeCap - total);
        long overCap = Math.max(0, total - safeCap);
        long trimUnassigned = Math.min(Math.max(0, unassignedOnSale), overCap);
        long fromSegments = overCap - trimUnassigned;

        int n = segments.size();
        int[] target = new int[n];
        long[] excess = new long[n];
        long excessSum = 0;
        for (int i = 0; i < n; i++) {
            target[i] = targetOf(safeCap, segments.get(i).sharePct());
            excess[i] = Math.max(0, segments.get(i).onSale() - target[i]);
            excessSum += excess[i];
        }
        long[] trim = allocate(fromSegments, excess, excessSum);

        List<Line> lines = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            Segment s = segments.get(i);
            int low = (int) Math.round(target[i] * (1.0 - safeBand));
            int high = (int) Math.round(target[i] * (1.0 + safeBand));
            Status status = s.onSale() < low ? Status.UNDER : s.onSale() > high ? Status.OVER : Status.ON_TARGET;
            long own = Math.max(0, target[i] - s.onSale());
            lines.add(new Line(s.key(), s.sharePct(), target[i], low, high, s.onSale(), status,
                    excess[i], trim[i], Math.min(own, headroom)));
        }
        return new QuotaPlan(safeCap, total, Math.max(0, unassignedOnSale), headroom, overCap,
                trimUnassigned, lines);
    }

    /** Target count for a share of the cap, rounded down so targets never sum above the cap. */
    public static int targetOf(int cap, BigDecimal sharePct) {
        if (sharePct == null || sharePct.signum() <= 0) {
            return 0;
        }
        return BigDecimal.valueOf(cap).multiply(sharePct)
                .divide(BigDecimal.valueOf(100), 0, RoundingMode.DOWN).intValue();
    }

    /**
     * Split {@code need} across the segments in proportion to their excess, never more than a
     * segment's own excess. Rounding remainders go to the largest excess first, so the parts sum
     * to exactly {@code min(need, excessSum)}.
     */
    private static long[] allocate(long need, long[] excess, long excessSum) {
        long[] out = new long[excess.length];
        long wanted = Math.min(Math.max(0, need), excessSum);
        if (wanted == 0) {
            return out;
        }
        long given = 0;
        for (int i = 0; i < excess.length; i++) {
            out[i] = Math.min(excess[i], wanted * excess[i] / excessSum);
            given += out[i];
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < excess.length; i++) {
            order.add(i);
        }
        order.sort(Comparator.comparingLong((Integer i) -> excess[i]).reversed());
        for (int pass = 0; given < wanted && pass < 2; pass++) {
            for (int i : order) {
                if (given >= wanted) {
                    break;
                }
                long more = Math.min(excess[i] - out[i], pass == 0 ? 1 : wanted - given);
                if (more > 0) {
                    out[i] += more;
                    given += more;
                }
            }
        }
        return out;
    }

    public int cap() {
        return cap;
    }

    public long totalOnSale() {
        return totalOnSale;
    }

    public long unassignedOnSale() {
        return unassignedOnSale;
    }

    /** Free places under the cap right now. */
    public long headroom() {
        return headroom;
    }

    public long overCap() {
        return overCap;
    }

    /** How many of the goods outside every segment must go to get back under the cap. */
    public long trimUnassigned() {
        return trimUnassigned;
    }

    public List<Line> lines() {
        return lines;
    }

    public Line line(String key) {
        for (Line l : lines) {
            if (l.key().equals(key)) {
                return l;
            }
        }
        return null;
    }

    /**
     * How many more items a segment may hold right now. Without borrowing: up to its own target.
     * With borrowing: anything still free under the cap (the reserve plus what others cannot fill).
     */
    public long roomFor(String key, boolean borrow) {
        Line l = line(key);
        if (l == null) {
            return 0;
        }
        return borrow ? headroom : l.room();
    }
}
