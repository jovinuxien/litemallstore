package org.linlinjava.litemall.db;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.MySQLContainer;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Validates every Flyway migration runs cleanly against a real MySQL
 * instance spun up in Docker via Testcontainers.
 *
 * Requirements: Docker daemon must be running — SKIPPED (not failed) when it isn't.
 * Does NOT need a local MySQL — fully self-contained.
 *
 * Run with: mvn test -pl litemall-db -Dtest=FlywayMigrationTest
 *
 * JUnit 5 (Wave 12): the module's other tests are legacy JUnit 4 and are NOT
 * discovered by the junit-platform provider (no vintage engine on the classpath) —
 * this class was converted to Jupiter so it actually executes; check the
 * "Tests run:" count, a 0 here means the provider regressed again.
 */
// The schema spot-checks assume allMigrationsRunClean already migrated the
// container; alphabetical order puts allMigrationsRunClean ahead of every spot-check.
@TestMethodOrder(MethodOrderer.MethodName.class)
public class FlywayMigrationTest {

    // Hand-maintained floor: V66 (category quota model — litemall_catalog_quota +
    // litemall_quota_fill); previously V65 (CJ deliverability capture — product_type + packing_weight_g on
    // litemall_cj_product); previously V64 (season candidacy — the season_rule + season_candidate
    // tables; previously V63, season page template, Wave 27
    // CJ delisting strikes, Wave 26) is the latest known migration ON THIS
    // BRANCH; numbering contiguous, so the SCRIPT COUNT equals the version: 63.
    // Being a floor it still passes when it drifts, so it only asserts what it
    // is raised to — bump it when you add a migration.
    private static final int MIN_EXPECTED_MIGRATIONS = 66;

    @SuppressWarnings("resource")
    private static final MySQLContainer<?> MYSQL =
            new MySQLContainer<>("mysql:8.0.33")
                    .withDatabaseName("litemall_test")
                    .withUsername("litemall_test")
                    .withPassword("litemall_test");

    @BeforeAll
    public static void startContainer() {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
                "Docker unavailable — skipping Flyway migration validation");
        MYSQL.start();
    }

    @AfterAll
    public static void stopContainer() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    // -------------------------------------------------------------------------
    // Core migration run
    // -------------------------------------------------------------------------

    @Test
    public void allMigrationsRunClean() {
        Flyway flyway = Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                // Fresh container — no baseline needed
                .baselineOnMigrate(false)
                .validateOnMigrate(true)
                .load();

        MigrateResult result = flyway.migrate();

        assertTrue(result.success, "Flyway migration failed: " + result.warnings);
        assertTrue(result.migrationsExecuted >= MIN_EXPECTED_MIGRATIONS,
                "Expected at least " + MIN_EXPECTED_MIGRATIONS + " migrations but only "
                        + result.migrationsExecuted + " ran");
    }

    // -------------------------------------------------------------------------
    // Schema spot-checks — run after migration to verify key structures exist
    // -------------------------------------------------------------------------

    @Test
    public void newColumnsExistOnExistingTables() throws Exception {
        // Verifies V2 was applied: spot-check one column on each altered table
        String[][] checks = {
            {"litemall_user",         "now_money"},
            {"litemall_user",         "integral"},
            {"litemall_user",         "is_promoter"},
            {"litemall_address",      "latitude"},
            {"litemall_goods",        "vip_price"},
            {"litemall_goods",        "spec_type"},
            {"litemall_goods_product","cost"},
            {"litemall_cart",         "seckill_id"},
            {"litemall_order",        "deduction_price"},
            {"litemall_coupon",       "last_total"},
            {"litemall_coupon_user",  "use_type"},
            // V2: freight-template binding / billing units on goods
            {"litemall_goods",        "temp_id"},
            // V2: landed wholesale cost (mapped + written since Wave 12)
            {"litemall_goods",        "cost"},
            // V34: internationalized freight-template rows + default-template flag
            {"litemall_shipping_templates",        "is_default"},
            {"litemall_shipping_templates_region", "country_code"},
            {"litemall_shipping_templates_region", "province_name"},
            {"litemall_shipping_templates_free",   "country_code"},
            {"litemall_shipping_templates_free",   "province_name"},
            // V38: flash-deal price-swap lifecycle state on the V9 seckill table
            {"litemall_seckill",      "original_retail_price"},
            {"litemall_seckill",      "price_swapped"},
            // V40: SKU-level swap capture + CJ suggested-retail anchor
            {"litemall_seckill",      "original_sku_prices"},
            {"litemall_cj_product",   "suggest_price"},
            // V35: in-store pickup / write-off columns on order
            {"litemall_order",        "delivery_type"},
            {"litemall_order",        "verify_code"},
            // V43: verified Stripe payment reference + tax at checkout (Wave 7)
            {"litemall_order",        "payment_intent_id"},
            {"litemall_order",        "tax_price"},
            {"litemall_order",        "tax_breakdown"},
            // V45: raw CJ wholesale cost captured at sync (Wave 12)
            {"litemall_cj_product",   "sell_price"},
            // V54: page category + seed-only template flag (Wave 20)
            {"litemall_page",         "category"},
            {"litemall_page",         "is_template"},
            // V55: Postiz ledger DIY-page source (Wave 20)
            {"litemall_postiz_post",  "page_id"},
            // V56: combination group-buy slot linkage on order (Wave 21)
            {"litemall_order",        "pink_id"},
            // V59: admin-gated CJ placement approval stamp (Wave 23)
            {"litemall_order",        "cj_placement_approved_time"},
            {"litemall_order",        "cj_placement_approved_by"},
            // V57: hit total on the search-history row (Wave 22 search stats)
            {"litemall_search_history", "result_count"},
            // V58: targeted coupon delivery run outcome columns (Wave 22)
            {"litemall_coupon_delivery", "segment_json"},
            {"litemall_coupon_delivery", "matched"},
            {"litemall_coupon_delivery", "granted"},
            {"litemall_coupon_delivery", "skipped"},
            // V60: brand attribution + curation gate, supplier capture (Wave 25)
            {"litemall_brand",        "external_id"},
            {"litemall_brand",        "kind"},
            {"litemall_brand",        "display_enabled"},
            {"litemall_cj_product",   "supplier_id"},
            {"litemall_cj_product",   "supplier_name"},
            // V61: EU warehouse capture (Wave 26 Phase 1b). Both NULLABLE on purpose —
            // NULL is "never probed", which must stay distinct from 0 = "no EU stock".
            {"litemall_cj_product",   "eu_stock_num"},
            {"litemall_cj_product",   "warehouse_countries"},
            // V62: authoritative delisting evidence (Wave 26)
            {"litemall_cj_product",   "delisted_strikes"},
            // V64: season candidacy. The candidate row carries BOTH the config hash and the
            // weights snapshot — the hash alone would resolve to nothing once a rule is edited.
            {"litemall_season_rule",      "season_key"},
            {"litemall_season_rule",      "weights"},
            {"litemall_season_candidate", "season_key"},
            {"litemall_season_candidate", "config_snapshot"},
            // V66: category quota model. A segment is a set of category NODES, hence the list
            // columns; the fill table is the audit a revert is driven by.
            {"litemall_catalog_quota",    "seg_key"},
            {"litemall_catalog_quota",    "share_pct"},
            {"litemall_catalog_quota",    "category_ids"},
            {"litemall_catalog_quota",    "keep_title_terms"},
            {"litemall_quota_fill",       "batch_id"},
            {"litemall_quota_fill",       "reverted_time"},
        };

        try (var conn = MYSQL.createConnection("")) {
            for (String[] check : checks) {
                String table = check[0];
                String column = check[1];
                var rs = conn.getMetaData().getColumns(
                        MYSQL.getDatabaseName(), null, table, column);
                assertTrue(rs.next(),
                        "Missing column: " + table + "." + column);
            }
        }
    }

    @Test
    public void newTablesExist() throws Exception {
        // Verifies V3-V14 tables were created
        String[] tables = {
            "litemall_user_bill",
            "litemall_user_recharge",
            "litemall_user_extract",
            "litemall_user_integral_record",
            "litemall_user_sign",
            "litemall_user_experience_record",
            "litemall_system_user_level",
            "litemall_user_level",
            "litemall_user_group",
            "litemall_user_tag",
            "litemall_user_token",
            "litemall_user_brokerage_record",
            "litemall_shipping_templates",
            "litemall_shipping_templates_free",
            "litemall_shipping_templates_region",
            "litemall_seckill_time",
            "litemall_seckill",
            "litemall_goods_related",
            "litemall_bargain",
            "litemall_bargain_user",
            "litemall_bargain_help",
            "litemall_order_status",
            "litemall_system_group",
            "litemall_system_group_data",
            "litemall_system_menu",
            "litemall_sms_template",
            "litemall_sms_record",
            "litemall_goods_rule",
            "litemall_goods_description",
            "litemall_goods_log",
            // V35: physical pickup stores
            "litemall_store",
            // V41: transactional customer mail outbox (Wave 6)
            "litemall_mail_outbox",
            // V43: Stripe webhook idempotency ledger (Wave 7)
            "litemall_stripe_event",
            // V45: CJ inventory intelligence (Wave 12)
            "litemall_cj_sync_run",
            "litemall_product_metric_daily",
            "litemall_deal_candidate",
            // V46: inventory governance (Wave 14)
            "litemall_retire_candidate",
            "litemall_category_margin",
            // V57: per-day per-keyword search demand rollup (Wave 22)
            "litemall_search_stat_daily",
            // V58: targeted coupon delivery runs (Wave 22)
            "litemall_coupon_delivery",
        };

        try (var conn = MYSQL.createConnection("")) {
            for (String table : tables) {
                var rs = conn.getMetaData().getTables(
                        MYSQL.getDatabaseName(), null, table, new String[]{"TABLE"});
                assertTrue(rs.next(), "Missing table: " + table);
            }
        }
    }

    @Test
    public void baselineTablesStillExist() throws Exception {
        // Sanity-check that V1 baseline tables were not accidentally dropped
        String[] v1Tables = {
            "litemall_user", "litemall_goods", "litemall_order",
            "litemall_cart", "litemall_coupon", "litemall_coupon_user",
            "litemall_address", "litemall_category", "litemall_brand",
            "litemall_groupon", "litemall_groupon_rules",
            "litemall_recommendation", "litemall_recommendation_item",
            "litemall_user_behavior",
        };

        try (var conn = MYSQL.createConnection("")) {
            for (String table : v1Tables) {
                var rs = conn.getMetaData().getTables(
                        MYSQL.getDatabaseName(), null, table, new String[]{"TABLE"});
                assertTrue(rs.next(), "Baseline table missing: " + table);
            }
        }
    }
}
