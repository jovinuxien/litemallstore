package org.linlinjava.litemall.db;

import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.dao.LitemallCjProductMapper;
import org.linlinjava.litemall.db.domain.LitemallCjProduct;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.MySQLContainer;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * V65 against real MySQL (Testcontainers, migrated by Flyway — SKIPPED, not failed, without
 * Docker). What a mock cannot show: that product_type / packing_weight_g survive the enrich
 * statement's COALESCE, come back through Base_Column_List, and that the on-sale read returns
 * exactly the on-sale CJ goods — including one whose snapshot row is missing.
 */
public class CjDeliverabilityMapperTest {

    @SuppressWarnings("resource")
    private static final MySQLContainer<?> MYSQL =
            new MySQLContainer<>("mysql:8.0.33")
                    .withDatabaseName("litemall_test")
                    .withUsername("litemall_test")
                    .withPassword("litemall_test");

    private static SqlSessionFactory factory;

    @BeforeAll
    public static void setUp() throws Exception {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
                "Docker unavailable — skipping deliverability mapper validation");
        MYSQL.start();
        Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .baselineOnMigrate(false)
                .load()
                .migrate();

        UnpooledDataSource ds = new UnpooledDataSource(
                MYSQL.getDriverClassName(), MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Configuration configuration = new Configuration(new Environment("test", new JdbcTransactionFactory(), ds));
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(LitemallCjProductMapper.class);
        factory = new SqlSessionFactoryBuilder().build(configuration);

        try (Connection c = MYSQL.createConnection(""); Statement st = c.createStatement()) {
            // The seed catalogue is not part of this fixture.
            st.executeUpdate("update litemall_goods set is_on_sale = 0");
            for (String pid : List.of("p-ordinary", "p-supplier", "p-offsale")) {
                st.executeUpdate("insert into litemall_cj_product (pid, source, title, add_time, update_time, deleted)"
                        + " values ('" + pid + "', 'cj', 'Title " + pid + "', now(), now(), 0)");
            }
            goods(st, 900001, "p-ordinary", 1);
            goods(st, 900002, "p-supplier", 1);
            goods(st, 900003, "p-offsale", 0);   // off sale: must not appear
            goods(st, 900004, "p-missing", 1);   // on sale, snapshot row gone: appears with NULLs
            st.executeUpdate("insert into litemall_goods (id, goods_sn, name, source, is_on_sale, retail_price,"
                    + " add_time, update_time, deleted) values (900005, 'sn900005', 'Local goods', 'local', 1,"
                    + " 9.90, now(), now(), 0)"); // not a CJ good: must not appear
        }
    }

    private static void goods(Statement st, int id, String pid, int onSale) throws Exception {
        st.executeUpdate("insert into litemall_goods (id, goods_sn, name, source, cj_pid, is_on_sale, retail_price,"
                + " pic_url, add_time, update_time, deleted) values (" + id + ", 'sn" + id + "', 'Goods " + id
                + "', 'cj', '" + pid + "', " + onSale + ", 19.90, '/pic/" + id + ".jpg', now(), now(), 0)");
    }

    @AfterAll
    public static void tearDown() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    private static LitemallCjProduct enrichRow(String pid, String type, Integer grams, String warehouses, Integer eu) {
        LitemallCjProduct row = new LitemallCjProduct();
        row.setPid(pid);
        row.setVariantsJson("[]");
        row.setAttributesJson("{}");
        row.setImagesJson("[]");
        row.setProductType(type);
        row.setPackingWeightG(grams);
        row.setWarehouseCountries(warehouses);
        row.setEuStockNum(eu);
        return row;
    }

    @Test
    public void captureSurvivesALaterPassThatReadNothing() {
        try (SqlSession session = factory.openSession(true)) {
            // p-offsale: a row no other test writes, so the "NULL before" reading is order-independent.
            LitemallCjProductMapper mapper = session.getMapper(LitemallCjProductMapper.class);
            assertNull(mapper.selectByPid("p-offsale").getProductType(), "NULL before the first capture");

            mapper.enrich(enrichRow("p-offsale", "SUPPLIER_SHIPPED_PRODUCT", 5500, "GB,US", 0));
            mapper.enrich(enrichRow("p-offsale", null, null, null, null)); // a pass that captured nothing

            LitemallCjProduct read = mapper.selectByPid("p-offsale");
            assertEquals("SUPPLIER_SHIPPED_PRODUCT", read.getProductType());
            assertEquals(5500, read.getPackingWeightG());
            assertEquals("GB,US", read.getWarehouseCountries());
        }
    }

    @Test
    public void onSaleReadReturnsOnSaleCjGoodsOnlyWithTheirCapture() {
        try (SqlSession session = factory.openSession(true)) {
            LitemallCjProductMapper mapper = session.getMapper(LitemallCjProductMapper.class);
            mapper.enrich(enrichRow("p-ordinary", "ORDINARY_PRODUCT", 160, "CN", 0));
            mapper.enrich(enrichRow("p-supplier", "SUPPLIER_SHIPPED_PRODUCT", 5500, "GB,US", 0));
            mapper.recordDelistedStrike("p-ordinary");

            List<Map<String, Object>> rows = mapper.selectOnSaleDeliverabilityRows();
            Map<Integer, Map<String, Object>> byId = rows.stream()
                    .collect(Collectors.toMap(r -> ((Number) r.get("goodsId")).intValue(), r -> r));

            assertEquals(List.of(900001, 900002, 900004),
                    rows.stream().map(r -> ((Number) r.get("goodsId")).intValue()).toList());

            Map<String, Object> ordinary = byId.get(900001);
            assertEquals("ORDINARY_PRODUCT", ordinary.get("productType"));
            assertEquals("CN", ordinary.get("warehouseCountries"));
            assertEquals(160, ((Number) ordinary.get("packingWeightG")).intValue());
            assertEquals(1, ((Number) ordinary.get("delistedStrikes")).intValue());
            assertEquals("Goods 900001", ordinary.get("name"));
            assertNotNull(ordinary.get("enrichedTime"));
            assertNotNull(ordinary.get("retailPrice"));

            Map<String, Object> missing = byId.get(900004);
            assertNull(missing.get("productType"), "no snapshot row ⇒ unknown, not dropped");
            assertNull(missing.get("warehouseCountries"));
            assertNull(missing.get("euStockNum"));
        }
    }

    @Test
    public void listSyncCapturesTheTypeAndNeverErasesIt() {
        try (SqlSession session = factory.openSession(true)) {
            LitemallCjProductMapper mapper = session.getMapper(LitemallCjProductMapper.class);
            LitemallCjProduct row = new LitemallCjProduct();
            row.setPid("p-listed");
            row.setSource("cj");
            row.setTitle("Listed");
            row.setProductType("SUPPLIER_SHIPPED_PRODUCT");
            mapper.upsert(row);
            assertEquals("SUPPLIER_SHIPPED_PRODUCT", mapper.selectByPid("p-listed").getProductType());

            row.setProductType(null); // tonight's list row omits it
            mapper.upsert(row);
            assertEquals("SUPPLIER_SHIPPED_PRODUCT", mapper.selectByPid("p-listed").getProductType());
        }
    }
}
