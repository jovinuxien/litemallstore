package org.linlinjava.litemall.goods.domain.quota;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.goods.domain.quota.QuotaPerformance.Bucket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Folding days into weeks and months. 2026-12-06 is a Sunday. */
public class QuotaPerformanceTest {

    private static LocalDate d(String s) {
        return LocalDate.parse(s);
    }

    @Test
    public void aWeekStartsOnMondayAndAMonthOnItsFirstDay() {
        assertEquals(d("2026-11-30"), Bucket.WEEK.startOf(d("2026-12-06")));
        assertEquals(d("2026-12-07"), Bucket.WEEK.startOf(d("2026-12-07")));
        assertEquals(d("2026-12-01"), Bucket.MONTH.startOf(d("2026-12-31")));
        assertEquals(Bucket.WEEK, Bucket.of(null));
        assertEquals(Bucket.WEEK, Bucket.of(" Week "));
        assertEquals(Bucket.MONTH, Bucket.of("MONTH"));
        assertNull(Bucket.of("day"));
    }

    @Test
    public void everyPeriodOfTheRangeIsListedEvenWhenEmpty() {
        QuotaPerformance p = new QuotaPerformance(d("2026-11-18"), d("2026-12-06"), Bucket.WEEK, List.of("men"));
        assertEquals(List.of(d("2026-11-16"), d("2026-11-23"), d("2026-11-30")), p.periods());
        assertEquals(3, p.periodsOf("men").size());
        assertTrue(p.periodsOf("men").get(d("2026-11-23")).empty());
        assertEquals(List.of(d("2026-10-01"), d("2026-11-01"), d("2026-12-01")),
                new QuotaPerformance(d("2026-10-15"), d("2026-12-06"), Bucket.MONTH, List.of()).periods());
    }

    @Test
    public void daysFoldIntoTheirPeriodAndTotalsAddUp() {
        QuotaPerformance p = new QuotaPerformance(d("2026-11-16"), d("2026-12-06"), Bucket.WEEK,
                List.of("men", "pet"));
        p.at("men", d("2026-11-17")).addSales(2, new BigDecimal("60.00"), 2, new BigDecimal("36.00"));
        p.at("men", d("2026-11-22")).addSales(1, new BigDecimal("30.00"), 0, null);
        p.at("men", d("2026-12-01")).addSales(5, new BigDecimal("100.005"), 5, new BigDecimal("50"));
        p.at("men", d("2026-12-01")).addViews(40);
        p.at("men", d("2026-12-02")).addSignedInViews(3);
        p.at("men", d("2026-12-02")).addAddToCart(4);

        QuotaPerformance.Figures first = p.periodsOf("men").get(d("2026-11-16"));
        assertEquals(3, first.units());
        assertEquals(2, first.costedUnits());
        assertEquals(new BigDecimal("90.00"), first.revenue());
        assertEquals(new BigDecimal("36.00"), first.grossProfit());

        QuotaPerformance.Figures total = p.totalOf("men");
        assertEquals(8, total.units());
        assertEquals(new BigDecimal("190.01"), total.revenue());
        assertEquals(new BigDecimal("86.00"), total.grossProfit());
        assertEquals(40, total.views());
        assertEquals(3, total.signedInViews());
        assertEquals(4, total.addToCart());
        assertEquals(d("2026-11-30"), p.bestPeriodOf("men"));
        assertNull(p.bestPeriodOf("pet"));
        assertTrue(p.totalOf("pet").empty());
    }

    @Test
    public void profitIsUnknownNotZeroWhenNoSoldUnitHasACost() {
        QuotaPerformance p = new QuotaPerformance(d("2026-12-01"), d("2026-12-06"), Bucket.MONTH, List.of("men"));
        p.at("men", d("2026-12-03")).addSales(4, new BigDecimal("80"), 0, null);
        assertNull(p.totalOf("men").grossProfit());
        assertEquals(new BigDecimal("80.00"), p.totalOf("men").revenue());
        assertEquals(new BigDecimal("0.00"), new QuotaPerformance.Figures().revenue());
    }

    @Test
    public void aDayOutsideTheRangeOrAnUnknownSegmentIsIgnored() {
        QuotaPerformance p = new QuotaPerformance(d("2026-12-01"), d("2026-12-06"), Bucket.WEEK, List.of("men"));
        assertNull(p.at("men", d("2026-11-22")));
        assertNull(p.at("men", d("2026-12-07")));
        assertNull(p.at("nope", d("2026-12-02")));
        assertNull(p.at("men", null));
        // 2026-11-30 is in the first (partial) week of the range
        assertTrue(p.at("men", d("2026-11-30")) != null);
        assertTrue(p.periodsOf("nope").values().stream().allMatch(QuotaPerformance.Figures::empty));
    }

    @Test
    public void onATieTheEarlierPeriodIsBest() {
        QuotaPerformance p = new QuotaPerformance(d("2026-10-01"), d("2026-12-06"), Bucket.MONTH, List.of("men"));
        p.at("men", d("2026-11-05")).addSales(3, BigDecimal.TEN, 0, null);
        p.at("men", d("2026-10-05")).addSales(3, BigDecimal.TEN, 0, null);
        assertEquals(d("2026-10-01"), p.bestPeriodOf("men"));
    }
}
