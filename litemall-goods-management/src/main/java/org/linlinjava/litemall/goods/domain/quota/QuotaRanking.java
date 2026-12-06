package org.linlinjava.litemall.goods.domain.quota;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.Locale;
import org.linlinjava.litemall.goods.domain.deliverability.Deliverability;

/**
 * One ordering for both directions of the quota model: a fill takes the BEST off-sale goods of a
 * segment, a trim removes the WORST on-sale ones. Using the same order for both means a good
 * that a trim removed is not the first one a later fill brings back.
 *
 * <p>Best first:
 * <ol>
 *   <li>whether we can sell it at all: deliverable or not yet classified, then restricted to
 *       some of our countries, then undeliverable, then removed from CJ;</li>
 *   <li>where the stock is (user decision 2026-12-06): Europe first; China — and stock whose
 *       country is not known yet, which in practice is China — in the middle; stock that sits
 *       only somewhere else (USA, Canada, Britain …) last, because no delivery lane from there to
 *       the countries we sell to has been measured. A ranking, never an exclusion;</li>
 *   <li>a product whose type is known to be deliverable before one not yet classified (four in
 *       five goods are unclassified today, so this must not outrank the origin);</li>
 *   <li>a price inside the band that can carry advertising;</li>
 *   <li>how many other CJ shops list it, then stock depth, then the lower id (stable).</li>
 * </ol>
 */
public final class QuotaRanking {

    public static final int ORIGIN_EUROPE = 0;
    public static final int ORIGIN_CHINA_OR_UNKNOWN = 1;
    public static final int ORIGIN_ELSEWHERE = 2;

    /** One good as the ranking sees it. */
    public record Item(int goodsId, String name, BigDecimal retailPrice, BigDecimal cost, long listedNum,
                       long stockTotal, int originRank, Deliverability.Status deliverability,
                       boolean inPreferredBand) {
    }

    private QuotaRanking() {
    }

    /**
     * @param euStockNum         measured units in a European warehouse; null = never probed
     * @param warehouseCountries comma-separated stock countries; null/blank = not known yet
     */
    public static int originRank(Integer euStockNum, String warehouseCountries) {
        if (euStockNum != null && euStockNum > 0) {
            return ORIGIN_EUROPE;
        }
        if (warehouseCountries == null || warehouseCountries.isBlank()) {
            return ORIGIN_CHINA_OR_UNKNOWN;
        }
        for (String part : warehouseCountries.split(",")) {
            if ("CN".equals(part.trim().toUpperCase(Locale.ROOT))) {
                return ORIGIN_CHINA_OR_UNKNOWN;
            }
        }
        return ORIGIN_ELSEWHERE;
    }

    /** 0 sellable (deliverable or not yet classified), 1 restricted, 2 undeliverable, 3 removed. */
    public static int deliverabilityRank(Deliverability.Status status) {
        if (status == null) {
            return 0;
        }
        return switch (status) {
            case DELIVERABLE, UNKNOWN -> 0;
            case RESTRICTED -> 1;
            case UNDELIVERABLE -> 2;
            case REMOVED -> 3;
        };
    }

    /** Can a fill put this on sale at all? Undeliverable, restricted and removed goods cannot. */
    public static boolean sellable(Deliverability.Status status) {
        return status == null || status == Deliverability.Status.DELIVERABLE
                || status == Deliverability.Status.UNKNOWN;
    }

    public static boolean inBand(BigDecimal price, BigDecimal min, BigDecimal max) {
        if (price == null) {
            return false;
        }
        if (min != null && min.signum() > 0 && price.compareTo(min) < 0) {
            return false;
        }
        return max == null || max.signum() <= 0 || price.compareTo(max) <= 0;
    }

    /** Best first. Reverse it for "worst first". */
    public static Comparator<Item> bestFirst() {
        return Comparator
                .comparingInt((Item i) -> deliverabilityRank(i.deliverability()))
                .thenComparingInt(Item::originRank)
                .thenComparingInt(i -> i.deliverability() == Deliverability.Status.DELIVERABLE ? 0 : 1)
                .thenComparingInt(i -> i.inPreferredBand() ? 0 : 1)
                .thenComparing(Comparator.comparingLong(Item::listedNum).reversed())
                .thenComparing(Comparator.comparingLong(Item::stockTotal).reversed())
                .thenComparingInt(Item::goodsId);
    }
}
