package org.linlinjava.litemall.db.dao;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.LitemallCatalogQuota;

/**
 * Category quota model (V66): segment rows, the per-category counts they are measured against,
 * the goods rows a fill or trim ranks, and the fill audit. Hand-written, no {@code Example}
 * machinery. Every read is over local tables; nothing here calls CJ.
 */
public interface CatalogQuotaMapper {

    /** Every segment row that is not deleted, in display order (disabled rows included). */
    List<LitemallCatalogQuota> selectAll();

    LitemallCatalogQuota selectByKey(@Param("segKey") String segKey);

    /** Selective update by key: only non-null fields are written. Returns affected rows. */
    int updateByKey(LitemallCatalogQuota quota);

    /** One row per category holding CJ goods: {@code categoryId, mirrored, onSale}. */
    List<Map<String, Object>> countCjByCategory();

    /**
     * CJ goods of the given categories, on sale or off sale, with what ranking needs:
     * {@code goodsId, categoryId, name, retailPrice, cost, listedNum, stockTotal, euStockNum,
     * warehouseCountries, productType, delistedStrikes, mirrorGone, retired}. {@code retired} is 1
     * when an admin-approved retirement took the good off sale for a reason other than
     * narrowing or a quota trim — such a good must not be put back by a fill.
     */
    List<Map<String, Object>> selectSegmentGoods(@Param("categoryIds") List<Integer> categoryIds,
                                                 @Param("onSale") boolean onSale,
                                                 @Param("limit") int limit);

    /** On-sale CJ goods whose category is in none of the given ids: {@code goodsId, categoryId}. */
    List<Map<String, Object>> selectOnSaleOutside(@Param("categoryIds") List<Integer> categoryIds,
                                                  @Param("limit") int limit);

    /** Flip on-sale for a batch of goods; only rows whose flag actually differs are touched. */
    int setOnSale(@Param("ids") List<Integer> ids, @Param("onSale") boolean onSale);

    int insertFillBatch(@Param("batchId") String batchId, @Param("segKey") String segKey,
                        @Param("rows") List<Map<String, Object>> rows);

    /** Goods ids of a fill batch that have not been reverted. */
    List<Integer> selectFillBatchGoods(@Param("batchId") String batchId);

    int markFillReverted(@Param("batchId") String batchId);

    /** Recent batches: {@code batchId, segKey, goods, reverted, addTime}. */
    List<Map<String, Object>> selectFillBatches(@Param("limit") int limit);

    /**
     * Soft-delete retirement proposals nobody decided within {@code days}. The governor files
     * proposals daily; without this the list only grows (537,855 open rows on prod, 2026-12-06).
     * Decided rows are never touched. Bounded per call.
     */
    int expireStaleProposals(@Param("days") int days, @Param("limit") int limit);

    /** Paid, not refunded sales by pay day and category: {@code day, categoryId, units, revenue, grossProfit, costedUnits}. */
    List<Map<String, Object>> selectSalesByDayCategory(@Param("from") java.time.LocalDateTime from,
                                                       @Param("to") java.time.LocalDateTime to);

    /** Event-log product views and add-to-cart: {@code day, categoryId, eventType, n}. */
    List<Map<String, Object>> selectEventsByDayCategory(@Param("from") java.time.LocalDateTime from,
                                                        @Param("to") java.time.LocalDateTime to);

    /** Signed-in product views (footprints): {@code day, categoryId, n}. */
    List<Map<String, Object>> selectFootprintsByDayCategory(@Param("from") java.time.LocalDateTime from,
                                                            @Param("to") java.time.LocalDateTime to);
}
