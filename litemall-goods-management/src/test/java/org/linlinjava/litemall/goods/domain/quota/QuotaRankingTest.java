package org.linlinjava.litemall.goods.domain.quota;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.goods.domain.deliverability.Deliverability.Status;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One order for fill (best first) and trim (worst first). */
public class QuotaRankingTest {

    private static QuotaRanking.Item item(int id, int origin, Status status, boolean band, long listed, long stock) {
        return new QuotaRanking.Item(id, "g" + id, new BigDecimal("30"), new BigDecimal("12"), listed, stock,
                origin, status, band);
    }

    private static List<Integer> order(QuotaRanking.Item... items) {
        List<QuotaRanking.Item> list = new ArrayList<>(List.of(items));
        list.sort(QuotaRanking.bestFirst());
        return list.stream().map(QuotaRanking.Item::goodsId).toList();
    }

    @Test
    public void europeThenChinaThenElsewhere() {
        assertEquals(QuotaRanking.ORIGIN_EUROPE, QuotaRanking.originRank(230, "DE"));
        assertEquals(QuotaRanking.ORIGIN_EUROPE, QuotaRanking.originRank(5, "DE,US"));
        assertEquals(QuotaRanking.ORIGIN_CHINA_OR_UNKNOWN, QuotaRanking.originRank(null, null));
        assertEquals(QuotaRanking.ORIGIN_CHINA_OR_UNKNOWN, QuotaRanking.originRank(0, "CN"));
        assertEquals(QuotaRanking.ORIGIN_CHINA_OR_UNKNOWN, QuotaRanking.originRank(0, "cn, us"),
                "stock in China AND the US still ships from China");
        assertEquals(QuotaRanking.ORIGIN_ELSEWHERE, QuotaRanking.originRank(0, "US"));
        assertEquals(QuotaRanking.ORIGIN_ELSEWHERE, QuotaRanking.originRank(0, "CA,US"));
        assertEquals(QuotaRanking.ORIGIN_ELSEWHERE, QuotaRanking.originRank(null, "GB"));
    }

    @Test
    public void chinaRanksBetweenEuropeAndUsOnlyStock() {
        // user decision 2026-12-06: China in the middle; US/CA-only below it until a lane is measured
        assertEquals(List.of(1, 2, 3), order(
                item(3, QuotaRanking.ORIGIN_ELSEWHERE, Status.UNKNOWN, true, 999, 999),
                item(2, QuotaRanking.ORIGIN_CHINA_OR_UNKNOWN, Status.UNKNOWN, false, 0, 1),
                item(1, QuotaRanking.ORIGIN_EUROPE, Status.UNKNOWN, false, 0, 1)));
    }

    @Test
    public void whatWeCannotSellGoesLastWhereverItIs() {
        assertEquals(List.of(1, 3, 4, 5), order(
                item(5, QuotaRanking.ORIGIN_EUROPE, Status.REMOVED, true, 9, 9),
                item(4, QuotaRanking.ORIGIN_EUROPE, Status.UNDELIVERABLE, true, 9, 9),
                item(3, QuotaRanking.ORIGIN_EUROPE, Status.RESTRICTED, true, 9, 9),
                item(1, QuotaRanking.ORIGIN_ELSEWHERE, Status.UNKNOWN, false, 0, 1)));
    }

    @Test
    public void originOutranksWhetherTheTypeIsClassifiedYet() {
        // four in five goods are unclassified: "known deliverable" must not push Europe down
        assertEquals(List.of(2, 1, 3), order(
                item(3, QuotaRanking.ORIGIN_CHINA_OR_UNKNOWN, Status.UNKNOWN, true, 99, 99),
                item(1, QuotaRanking.ORIGIN_CHINA_OR_UNKNOWN, Status.DELIVERABLE, false, 0, 1),
                item(2, QuotaRanking.ORIGIN_EUROPE, Status.UNKNOWN, false, 0, 1)));
    }

    @Test
    public void thenPriceBandThenPopularityThenStockThenId() {
        assertEquals(List.of(1, 2, 3, 4, 5), order(
                item(5, 1, Status.DELIVERABLE, false, 50, 50),
                item(4, 1, Status.DELIVERABLE, true, 10, 5),
                item(3, 1, Status.DELIVERABLE, true, 10, 6),
                item(2, 1, Status.DELIVERABLE, true, 20, 1),
                item(1, 1, Status.DELIVERABLE, true, 20, 1)));
    }

    @Test
    public void onlyDeliverableOrUnclassifiedGoodsMayBeFilled() {
        assertTrue(QuotaRanking.sellable(Status.DELIVERABLE));
        assertTrue(QuotaRanking.sellable(Status.UNKNOWN));
        assertTrue(QuotaRanking.sellable(null));
        assertFalse(QuotaRanking.sellable(Status.RESTRICTED));
        assertFalse(QuotaRanking.sellable(Status.UNDELIVERABLE));
        assertFalse(QuotaRanking.sellable(Status.REMOVED));
    }

    @Test
    public void bandBoundsAreInclusiveAndZeroMeansNoBound() {
        BigDecimal min = new BigDecimal("25");
        BigDecimal max = new BigDecimal("80");
        assertTrue(QuotaRanking.inBand(new BigDecimal("25.00"), min, max));
        assertTrue(QuotaRanking.inBand(new BigDecimal("80.00"), min, max));
        assertFalse(QuotaRanking.inBand(new BigDecimal("24.99"), min, max));
        assertFalse(QuotaRanking.inBand(new BigDecimal("80.01"), min, max));
        assertFalse(QuotaRanking.inBand(null, min, max));
        assertTrue(QuotaRanking.inBand(new BigDecimal("900"), min, BigDecimal.ZERO));
        assertTrue(QuotaRanking.inBand(new BigDecimal("1"), null, null));
    }
}
