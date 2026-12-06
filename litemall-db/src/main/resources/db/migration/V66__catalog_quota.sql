-- Category quota model (2026-12-06): the on-sale catalogue as a set of SEGMENTS with shares.
--
-- Until now the store had one size target for the whole catalogue (Wave 14) and one
-- "which top-level categories are on sale" list (Wave 26). The user asked for a fixed mix:
-- 20,000 items, 20% men's, 20% boys', 20% pet supplies, 15% Home, Garden & Furniture,
-- 15% Home Improvement, the last 10% a reserve any segment may borrow.
--
-- A segment is NOT one category. "Men's" is everything for men (the Men's Clothing tree, plus
-- men's shoes, bags, watches and jewellery that CJ files under other trees), and "boys'" is a
-- sub-group of "Toys, Kids & Babies" plus toys. So a segment is a set of category NODES at any
-- level, with optional excluded nodes and title terms.
--
-- Shares are TARGETS, not hard limits (user decision): the overall cap is the hard number
-- (litemall.inventoryflow.catalog-target); a segment that cannot fill lends its room.
--
-- The whole model is OFF until litemall.inventoryflow.quota-enabled is set: these rows change
-- nothing by existing.

CREATE TABLE litemall_catalog_quota (
    id INT(11) NOT NULL AUTO_INCREMENT,
    seg_key VARCHAR(31) NOT NULL COMMENT 'stable key: men | boys | pet | home-garden | home-improvement | anything added later',
    name VARCHAR(63) NOT NULL COMMENT 'display name',
    share_pct DECIMAL(5,2) NOT NULL DEFAULT 0.00 COMMENT 'share of the overall cap, percent; shares may sum to less than 100 (the rest is a reserve), never more',
    margin DECIMAL(4,2) NULL COMMENT 'retail = cost x margin for goods in this segment; NULL = the category override / global margin applies',
    category_ids VARCHAR(2047) NOT NULL DEFAULT '[]' COMMENT 'category nodes of ANY level that belong to the segment, JSON array of ints; a node brings its whole subtree',
    exclude_category_ids VARCHAR(1023) NOT NULL DEFAULT '[]' COMMENT 'nodes cut back out of the subtrees above, JSON array of ints',
    exclude_title_terms VARCHAR(511) NOT NULL DEFAULT '[]' COMMENT 'a title containing one of these words is kept out of the segment, JSON array of strings',
    keep_title_terms VARCHAR(511) NOT NULL DEFAULT '[]' COMMENT 'unless the title also contains one of these, JSON array of strings',
    sort_order INT(11) NOT NULL DEFAULT 0,
    enabled TINYINT(1) NOT NULL DEFAULT 1,
    add_time DATETIME NULL DEFAULT NULL,
    update_time DATETIME NULL DEFAULT NULL,
    deleted TINYINT(1) NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_catalog_quota_key (seg_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='catalogue segments and their share of the on-sale cap. Adding a segment is a row, never a code edit.';

-- One row per good a fill put on sale. This is the audit that makes a fill reversible: a
-- revert is driven by these rows, never by category, so it can only take back what a fill did.
CREATE TABLE litemall_quota_fill (
    id BIGINT NOT NULL AUTO_INCREMENT,
    batch_id VARCHAR(31) NOT NULL COMMENT 'one fill call = one batch',
    seg_key VARCHAR(31) NOT NULL,
    goods_id INT(11) NOT NULL,
    origin_rank TINYINT NOT NULL DEFAULT 1 COMMENT '0 Europe-stocked, 1 China or not yet known, 2 stock only elsewhere',
    add_time DATETIME NOT NULL,
    reverted_time DATETIME NULL DEFAULT NULL,
    PRIMARY KEY (id),
    KEY idx_quota_fill_batch (batch_id),
    KEY idx_quota_fill_goods (goods_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='goods put on sale by a quota fill, per batch; drives the revert';

-- Seeds. Category ids are looked up BY NAME in the mirrored CJ tree, so the same script is right
-- on every database; on an empty database the lists are simply empty and an admin fills them in.

INSERT INTO litemall_catalog_quota
    (seg_key, name, share_pct, margin, category_ids, exclude_category_ids, exclude_title_terms, keep_title_terms, sort_order, enabled, add_time, update_time, deleted)
SELECT 'men', 'Men''s', 20.00, 2.50,
    COALESCE((SELECT CONCAT('[', GROUP_CONCAT(t.id ORDER BY t.id), ']') FROM (
        SELECT c1.id FROM litemall_category c1
         WHERE c1.deleted = 0 AND c1.pid = 0 AND c1.name = 'Men''s Clothing'
        UNION
        SELECT c2.id FROM litemall_category c2
          JOIN litemall_category c1 ON c1.id = c2.pid AND c1.pid = 0 AND c1.deleted = 0
         WHERE c2.deleted = 0
           AND ((c1.name = 'Bags & Shoes' AND c2.name IN ('Men''s Shoes', 'Men''s Luggage & Bags'))
             OR (c1.name = 'Jewelry & Watches' AND c2.name = 'Men''s Watches'))
        UNION
        SELECT c3.id FROM litemall_category c3
          JOIN litemall_category c2 ON c2.id = c3.pid AND c2.deleted = 0
          JOIN litemall_category c1 ON c1.id = c2.pid AND c1.pid = 0 AND c1.deleted = 0
         WHERE c3.deleted = 0
           AND c3.name IN ('Men''s Cuff Links', 'Men''s Fine Jewelry', 'Men''s Swimwear')
    ) t), '[]'),
    COALESCE((SELECT CONCAT('[', GROUP_CONCAT(c3.id ORDER BY c3.id), ']') FROM litemall_category c3
          JOIN litemall_category c2 ON c2.id = c3.pid AND c2.deleted = 0 AND c2.name = 'Men''s Luggage & Bags'
         WHERE c3.deleted = 0 AND c3.name = 'Girls Bags'), '[]'),
    '[]', '[]', 10, 1, NOW(), NOW(), 0;

INSERT INTO litemall_catalog_quota
    (seg_key, name, share_pct, margin, category_ids, exclude_category_ids, exclude_title_terms, keep_title_terms, sort_order, enabled, add_time, update_time, deleted)
SELECT 'boys', 'Boys'' & toys', 20.00, 2.50,
    COALESCE((SELECT CONCAT('[', GROUP_CONCAT(t.id ORDER BY t.id), ']') FROM (
        SELECT c2.id FROM litemall_category c2
          JOIN litemall_category c1 ON c1.id = c2.pid AND c1.pid = 0 AND c1.deleted = 0
         WHERE c2.deleted = 0 AND c1.name = 'Toys, Kids & Babies'
           AND c2.name IN ('Boys Clothing', 'Toys & Hobbies')
        UNION
        SELECT c3.id FROM litemall_category c3
          JOIN litemall_category c2 ON c2.id = c3.pid AND c2.deleted = 0
          JOIN litemall_category c1 ON c1.id = c2.pid AND c1.pid = 0 AND c1.deleted = 0
         WHERE c3.deleted = 0
           AND c3.name IN ('Boys Shoes', 'Boys Bags', 'Children''s Shoes', 'School Bags',
                           'Kids Wallets', 'Children''s Watches', 'Children''s Swimwear')
    ) t), '[]'),
    '[]', '["girl"]', '["boy"]', 20, 1, NOW(), NOW(), 0;

INSERT INTO litemall_catalog_quota
    (seg_key, name, share_pct, margin, category_ids, exclude_category_ids, exclude_title_terms, keep_title_terms, sort_order, enabled, add_time, update_time, deleted)
SELECT 'pet', 'Pet supplies', 20.00, 2.50,
    COALESCE((SELECT CONCAT('[', GROUP_CONCAT(c1.id ORDER BY c1.id), ']') FROM litemall_category c1
         WHERE c1.deleted = 0 AND c1.pid = 0 AND c1.name = 'Pet Supplies'), '[]'),
    '[]', '[]', '[]', 30, 1, NOW(), NOW(), 0;

-- The two home categories keep their margin where it already lives (the Wave-14 per-category
-- override, 2.5 on prod), hence margin NULL here.
INSERT INTO litemall_catalog_quota
    (seg_key, name, share_pct, margin, category_ids, exclude_category_ids, exclude_title_terms, keep_title_terms, sort_order, enabled, add_time, update_time, deleted)
SELECT 'home-garden', 'Home, Garden & Furniture', 15.00, NULL,
    COALESCE((SELECT CONCAT('[', GROUP_CONCAT(c1.id ORDER BY c1.id), ']') FROM litemall_category c1
         WHERE c1.deleted = 0 AND c1.pid = 0 AND c1.name = 'Home, Garden & Furniture'), '[]'),
    '[]', '[]', '[]', 40, 1, NOW(), NOW(), 0;

INSERT INTO litemall_catalog_quota
    (seg_key, name, share_pct, margin, category_ids, exclude_category_ids, exclude_title_terms, keep_title_terms, sort_order, enabled, add_time, update_time, deleted)
SELECT 'home-improvement', 'Home Improvement', 15.00, NULL,
    COALESCE((SELECT CONCAT('[', GROUP_CONCAT(c1.id ORDER BY c1.id), ']') FROM litemall_category c1
         WHERE c1.deleted = 0 AND c1.pid = 0 AND c1.name = 'Home Improvement'), '[]'),
    '[]', '[]', '[]', 50, 1, NOW(), NOW(), 0;
