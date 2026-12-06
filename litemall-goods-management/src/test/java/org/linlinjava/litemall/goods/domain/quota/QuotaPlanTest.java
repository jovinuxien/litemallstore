package org.linlinjava.litemall.goods.domain.quota;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The arithmetic of the quota model: targets, band, room, and where an excess is taken from. */
public class QuotaPlanTest {

    private static QuotaPlan.Segment seg(String key, String share, long onSale) {
        return new QuotaPlan.Segment(key, new BigDecimal(share), onSale);
    }

    /** The store as measured on prod 2026-12-06: everything on sale sits in the two home segments. */
    private static List<QuotaPlan.Segment> prodToday() {
        return List.of(seg("men", "20", 0), seg("boys", "20", 0), seg("pet", "20", 0),
                seg("home-garden", "15", 17839), seg("home-improvement", "15", 7956));
    }

    @Test
    public void targetsAreSharesOfTheCap() {
        QuotaPlan plan = QuotaPlan.of(20000, prodToday(), 0, 0.10);
        assertEquals(4000, plan.line("men").target());
        assertEquals(3000, plan.line("home-garden").target());
        assertEquals(3600, plan.line("men").low());
        assertEquals(4400, plan.line("men").high());
        assertEquals(2700, plan.line("home-improvement").low());
        assertEquals(3300, plan.line("home-improvement").high());
    }

    @Test
    public void statusFollowsTheBand() {
        QuotaPlan plan = QuotaPlan.of(20000, List.of(seg("a", "20", 3599), seg("b", "20", 3600),
                seg("c", "20", 4400), seg("d", "20", 4401)), 0, 0.10);
        assertEquals(QuotaPlan.Status.UNDER, plan.line("a").status());
        assertEquals(QuotaPlan.Status.ON_TARGET, plan.line("b").status());
        assertEquals(QuotaPlan.Status.ON_TARGET, plan.line("c").status());
        assertEquals(QuotaPlan.Status.OVER, plan.line("d").status());
    }

    @Test
    public void overCapExcessComesFromSegmentsAboveTargetInProportion() {
        QuotaPlan plan = QuotaPlan.of(20000, prodToday(), 0, 0.10);
        assertEquals(25795, plan.totalOnSale());
        assertEquals(5795, plan.overCap());
        assertEquals(0, plan.headroom());
        long hg = plan.line("home-garden").trim();
        long hi = plan.line("home-improvement").trim();
        assertEquals(5795, hg + hi, "the parts add up to exactly the excess over the cap");
        // excess over target: 14,839 and 4,956 — the larger gives proportionally more
        assertEquals(14839, plan.line("home-garden").excess());
        assertEquals(4956, plan.line("home-improvement").excess());
        assertEquals(Math.round(5795.0 * 14839 / 19795), hg, 1);
        assertEquals(0, plan.line("men").trim());
    }

    @Test
    public void nothingIsTrimmedAtOrUnderTheCap() {
        QuotaPlan plan = QuotaPlan.of(20000, List.of(seg("men", "20", 0), seg("home", "15", 9000)), 0, 0.10);
        assertEquals(0, plan.overCap());
        assertEquals(0, plan.line("home").trim(), "over its own target, but the store is under its cap");
        assertEquals(6000, plan.line("home").excess());
        assertEquals(QuotaPlan.Status.OVER, plan.line("home").status());
    }

    @Test
    public void unassignedGoodsGoBeforeAnySegment() {
        QuotaPlan plan = QuotaPlan.of(1000, List.of(seg("a", "50", 700), seg("b", "40", 300)), 200, 0.10);
        assertEquals(1200, plan.totalOnSale());
        assertEquals(200, plan.overCap());
        assertEquals(200, plan.trimUnassigned());
        assertEquals(0, plan.line("a").trim());
    }

    @Test
    public void aSegmentIsNeverTrimmedBelowItsTarget() {
        // 300 over the cap, 100 unassigned; only "a" is above target, by 250.
        QuotaPlan plan = QuotaPlan.of(1000, List.of(seg("a", "50", 750), seg("b", "50", 450)), 100, 0.10);
        assertEquals(300, plan.overCap());
        assertEquals(100, plan.trimUnassigned());
        assertEquals(200, plan.line("a").trim());
        assertEquals(0, plan.line("b").trim());
    }

    @Test
    public void roomIsOwnTargetWithoutBorrowingAndHeadroomWithIt() {
        // cap 20,000; home cut to 3,000 each, men's filled to 4,000, boys' cannot fill.
        QuotaPlan plan = QuotaPlan.of(20000, List.of(seg("men", "20", 4000), seg("boys", "20", 800),
                seg("pet", "20", 1000), seg("home-garden", "15", 3000), seg("home-improvement", "15", 3000)),
                0, 0.10);
        assertEquals(8200, plan.headroom());
        assertEquals(0, plan.roomFor("men", false), "at its target");
        assertEquals(8200, plan.roomFor("men", true), "may borrow the reserve and what others cannot fill");
        assertEquals(3000, plan.roomFor("pet", false));
        assertEquals(0, plan.roomFor("nope", true));
        assertNull(plan.line("nope"));
    }

    @Test
    public void roomNeverExceedsWhatIsFreeUnderTheCap() {
        QuotaPlan plan = QuotaPlan.of(1000, List.of(seg("a", "50", 100), seg("b", "50", 850)), 0, 0.10);
        assertEquals(50, plan.headroom());
        assertEquals(50, plan.roomFor("a", false), "400 short of target, but only 50 places are free");
    }

    @Test
    public void sharesBelowHundredLeaveAReserve() {
        QuotaPlan plan = QuotaPlan.of(20000, prodToday(), 0, 0.10);
        int targets = plan.lines().stream().mapToInt(QuotaPlan.Line::target).sum();
        assertEquals(18000, targets, "90% assigned; 2,000 stay a shared reserve");
    }

    @Test
    public void degenerateInputsDoNotThrow() {
        QuotaPlan plan = QuotaPlan.of(-5, List.of(new QuotaPlan.Segment("a", null, 10)), -3, 9.0);
        assertEquals(0, plan.cap());
        assertEquals(0, plan.line("a").target());
        assertEquals(10, plan.overCap());
        assertEquals(10, plan.line("a").trim());
    }
}
