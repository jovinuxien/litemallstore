-- Deliverability capture (landed-cost plan, "stop selling what cannot be delivered").
--
-- WHY: the 2026-11-15 freight probe found that CJ's product type decides whether a product can
-- reach our customers at all. A SUPPLIER_SHIPPED_PRODUCT leaves from the supplier's own warehouse
-- on that warehouse's domestic lanes only: US/GB/CA stock has no courier to SE/DE/DK/FR, German
-- stock reaches Germany only. The checkout charged the flat fee and took payment anyway.
--
-- Both values ride the product detail response enrichment ALREADY fetches (CJProductDetailData
-- parsed productType and packingWeight and threw them away) — zero additional CJ calls. Together
-- with warehouse_countries (V61) they let the catalogue say, before an order exists, where a
-- product can be delivered.
--
-- NULL = never enriched since this migration. It is NOT "ordinary product" and NOT "0 g": every
-- report over these columns must show its classified denominator.
ALTER TABLE `litemall_cj_product`
    ADD COLUMN `product_type` VARCHAR(63) NULL DEFAULT NULL
        COMMENT 'CJ productType at last enrichment (ORDINARY_PRODUCT, SUPPLIER_PRODUCT, SUPPLIER_SHIPPED_PRODUCT, ...). NULL = not captured yet.',
    ADD COLUMN `packing_weight_g` INT NULL DEFAULT NULL
        COMMENT 'CJ packing weight in grams at last enrichment (upper bound when CJ gives a range). NULL = not captured (NOT zero).';
