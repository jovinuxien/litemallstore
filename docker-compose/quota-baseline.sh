#!/bin/bash
#
# Category quota model, Stage 0 — prod baseline counts (READ-ONLY).
#
# Prints, per quota segment (men's clothing, boys' clothing, pet supplies, the two home
# categories, everything else), what the store database holds today: mirrored goods, on sale,
# price bands, cost coverage, stock countries, CJ product types and recent demand.
#
# Every statement runs inside START TRANSACTION READ ONLY. Nothing is written, no container is
# touched, no CJ call is made.
#
# USAGE (from the workstation):
#   ssh -o ServerAliveInterval=10 root@178.105.153.255 'bash -s' \
#       < docker-compose/quota-baseline.sh > quota-baseline-$(date +%Y%m%d).txt
#
set -uo pipefail
MYSQL=litemall-prod-mysql-1
sql() {
  docker exec -i $MYSQL sh -c 'exec mysql -t -uroot -p"$MYSQL_ROOT_PASSWORD" litemall 2>/dev/null' \
    <<<"START TRANSACTION READ ONLY; $1; COMMIT;"
}

# One row per CJ good with its segment. "Men's" means everything for men (clothing, shoes, bags,
# watches, men's jewellery, swimwear) and "boys'" likewise, so both segments span several
# top-level categories and are decided on all three category levels. Unisex children's leaves
# are counted on their own line so they can be added to boys' or left out.
SEG="
  SELECT g.id, g.cj_pid, g.name, g.is_on_sale, g.retail_price, g.cost,
    CASE
      WHEN c1.name = 'Men''s Clothing'
        OR c2.name IN ('Men''s Shoes', 'Men''s Watches')
        OR (c2.name = 'Men''s Luggage & Bags' AND c3.name <> 'Girls Bags')
        OR c3.name IN ('Men''s Cuff Links', 'Men''s Fine Jewelry', 'Men''s Swimwear') THEN '1 men'
      WHEN c2.name = 'Boys Clothing' OR c3.name IN ('Boys Shoes', 'Boys Bags') THEN '2 boys'
      WHEN c1.name = 'Toys, Kids & Babies' AND c2.name = 'Toys & Hobbies' THEN '2c toys'
      WHEN c3.name IN ('Children''s Shoes', 'School Bags', 'Kids Wallets', 'Children''s Watches',
                       'Children''s Swimwear') THEN '2b kids-unisex'
      WHEN c1.name = 'Pet Supplies' THEN '3 pet'
      WHEN c1.name = 'Home, Garden & Furniture' THEN '4 home-garden'
      WHEN c1.name = 'Home Improvement' THEN '5 home-improvement'
      ELSE '9 other'
    END AS seg
  FROM litemall_goods g
  LEFT JOIN litemall_category c3 ON c3.id = g.category_id
  LEFT JOIN litemall_category c2 ON c2.id = c3.pid
  LEFT JOIN litemall_category c1 ON c1.id = c2.pid
  WHERE g.deleted = 0 AND g.source = 'cj'
"

echo "== quota baseline, $(date -u +%Y-%m-%dT%H:%MZ)"
sql "SELECT MAX(CAST(version AS UNSIGNED)) AS flyway_version FROM flyway_schema_history WHERE success = 1"

echo "== 1. size and cost coverage per segment"
sql "SELECT seg, COUNT(*) AS mirrored, SUM(is_on_sale) AS on_sale,
       SUM(cost > 0) AS costed, SUM(is_on_sale = 1 AND cost > 0) AS on_sale_costed
     FROM ($SEG) s GROUP BY seg ORDER BY seg"

echo "== 2. retail price bands at the STORED price (all mirrored goods, on sale or not)"
sql "SELECT seg, SUM(retail_price < 5) AS under_5, SUM(retail_price >= 5 AND retail_price < 15) AS r5_15,
       SUM(retail_price >= 15 AND retail_price < 25) AS r15_25,
       SUM(retail_price >= 25 AND retail_price <= 80) AS r25_80, SUM(retail_price > 80) AS over_80,
       ROUND(AVG(retail_price), 2) AS avg_retail
     FROM ($SEG) s GROUP BY seg ORDER BY seg"

echo "== 3. what the bands would be at margin 2.5 (costed goods only, retail = cost x 2.5)"
sql "SELECT seg, COUNT(*) AS costed, SUM(cost * 2.5 < 5) AS under_5,
       SUM(cost * 2.5 >= 5 AND cost * 2.5 < 25) AS r5_25,
       SUM(cost * 2.5 >= 25 AND cost * 2.5 <= 80) AS r25_80, SUM(cost * 2.5 > 80) AS over_80,
       ROUND(AVG(cost), 2) AS avg_cost
     FROM ($SEG) s WHERE cost > 0 GROUP BY seg ORDER BY seg"

echo "== 4. stock countries per segment (top 12 values of warehouse_countries each; NULL = not yet probed)"
sql "SELECT seg, wc AS warehouse_countries, n, with_eu_stock FROM (
       SELECT s.seg, cp.warehouse_countries AS wc, COUNT(*) AS n, SUM(cp.eu_stock_num > 0) AS with_eu_stock,
         ROW_NUMBER() OVER (PARTITION BY s.seg ORDER BY COUNT(*) DESC) AS rn
       FROM ($SEG) s LEFT JOIN litemall_cj_product cp ON cp.pid = s.cj_pid
       GROUP BY s.seg, cp.warehouse_countries) t
     WHERE rn <= 12 ORDER BY seg, n DESC"

echo "== 5. CJ product type per segment (NULL = not captured yet)"
sql "SELECT s.seg, cp.product_type, COUNT(*) AS n, SUM(s.is_on_sale) AS on_sale
     FROM ($SEG) s LEFT JOIN litemall_cj_product cp ON cp.pid = s.cj_pid
     GROUP BY s.seg, cp.product_type ORDER BY s.seg, n DESC"

echo "== 6. boys' segment: titles that name girls (candidates to exclude)"
sql "SELECT COUNT(*) AS boys_goods, SUM(LOWER(name) REGEXP 'girl') AS title_says_girl,
       SUM(LOWER(name) REGEXP 'girl' AND LOWER(name) NOT REGEXP 'boy') AS girl_without_boy
     FROM ($SEG) s WHERE seg IN ('2 boys', '2b kids-unisex', '2c toys')"

echo "== 7. demand per segment, last 30 and 90 days (daily metric rows)"
sql "SELECT s.seg,
       SUM(CASE WHEN m.day >= CURDATE() - INTERVAL 30 DAY THEN m.views ELSE 0 END) AS views_30d,
       SUM(CASE WHEN m.day >= CURDATE() - INTERVAL 30 DAY THEN m.sales_qty ELSE 0 END) AS sold_30d,
       SUM(m.views) AS views_90d, SUM(m.sales_qty) AS sold_90d
     FROM ($SEG) s JOIN litemall_product_metric_daily m
       ON m.goods_id = s.id AND m.day >= CURDATE() - INTERVAL 90 DAY
     GROUP BY s.seg ORDER BY s.seg"

echo "== 8. open retirement proposals (the governor's backlog)"
sql "SELECT status, COUNT(*) AS n FROM litemall_retire_candidate GROUP BY status"
echo "== done"
