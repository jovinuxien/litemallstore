package org.linlinjava.litemall.goods.application.quota;

import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.domain.LitemallCatalogQuota;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The quota statements are hand-written mapper XML that no other unit test loads; a typo there
 * only shows when the service boots. This parses the file as MyBatis does and renders the SQL.
 */
public class CatalogQuotaMapperXmlTest {

    private static final String NS = "org.linlinjava.litemall.db.dao.CatalogQuotaMapper.";

    private Configuration parse() throws Exception {
        String resource = "org/linlinjava/litemall/db/dao/CatalogQuotaMapper.xml";
        Configuration configuration = new Configuration();
        configuration.setMapUnderscoreToCamelCase(true);
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertTrue(in != null, "mapper XML not on the classpath: " + resource);
            new XMLMapperBuilder(in, configuration, resource, configuration.getSqlFragments()).parse();
        }
        return configuration;
    }

    private String sql(String id, Object parameter) throws Exception {
        BoundSql bound = parse().getMappedStatement(NS + id).getBoundSql(parameter);
        return bound.getSql().replaceAll("\\s+", " ");
    }

    @Test
    public void everyStatementOfTheInterfaceExists() throws Exception {
        Configuration configuration = parse();
        for (java.lang.reflect.Method m : org.linlinjava.litemall.db.dao.CatalogQuotaMapper.class.getMethods()) {
            assertTrue(configuration.hasStatement(NS + m.getName()), "missing statement " + m.getName());
        }
    }

    @Test
    public void segmentGoodsSelectsOnSaleOrOffSaleAndNeverBoth() throws Exception {
        Map<String, Object> p = new HashMap<>();
        p.put("categoryIds", List.of(1, 2, 3));
        p.put("limit", 10);
        p.put("onSale", false);
        String off = sql("selectSegmentGoods", p);
        assertTrue(off.contains("g.is_on_sale = 0"), off);
        assertTrue(off.contains("g.category_id in ( ? , ? , ? )"), off);
        assertTrue(off.contains("not like '%quota:%'"), off);
        assertTrue(off.contains("not like '%non-anchor category%'"), off);
        p.put("onSale", true);
        assertTrue(sql("selectSegmentGoods", p).contains("g.is_on_sale = 1"));
    }

    @Test
    public void setOnSaleTouchesOnlyRowsWhoseFlagDiffers() throws Exception {
        Map<String, Object> p = new HashMap<>();
        p.put("ids", List.of(7, 8));
        p.put("onSale", true);
        String on = sql("setOnSale", p);
        assertTrue(on.contains("set is_on_sale = 1"), on);
        assertTrue(on.contains("and is_on_sale = 0"), on);
        p.put("onSale", false);
        String off = sql("setOnSale", p);
        assertTrue(off.contains("set is_on_sale = 0"), off);
        assertTrue(off.contains("and is_on_sale = 1"), off);
    }

    @Test
    public void updateWritesOnlyTheFieldsThatWereSent() throws Exception {
        LitemallCatalogQuota change = new LitemallCatalogQuota();
        change.setSegKey("men");
        change.setSharePct(new java.math.BigDecimal("25"));
        String update = sql("updateByKey", change);
        assertTrue(update.contains("share_pct = ?"), update);
        assertFalse(update.contains("margin = ?"), update);
        assertFalse(update.contains("category_ids = ?"), update);
        assertTrue(update.contains("where deleted = 0 and seg_key = ?"), update);
    }

    @Test
    public void expiringProposalsNeverTouchesADecidedRow() throws Exception {
        String expire = sql("expireStaleProposals", Map.of("days", 14, "limit", 100));
        assertTrue(expire.contains("status = 'proposed'"), expire);
        assertTrue(expire.contains("set deleted = 1"), expire);
        assertEquals(2, parse().getMappedStatement(NS + "expireStaleProposals")
                .getBoundSql(Map.of("days", 14, "limit", 100)).getParameterMappings().size());
    }

    @Test
    public void outsideSelectionRequiresAKnownCategoryList() throws Exception {
        Map<String, Object> p = new HashMap<>();
        p.put("categoryIds", List.of(1, 2));
        p.put("limit", 5);
        String outside = sql("selectOnSaleOutside", p);
        assertTrue(outside.contains("g.category_id not in ( ? , ? )"), outside);
        assertTrue(outside.contains("g.category_id is null or"), outside);
    }

    @Test
    public void salesCountOnlyPaidUnrefundedUndeletedOrders() throws Exception {
        Map<String, Object> p = new HashMap<>();
        p.put("from", java.time.LocalDateTime.parse("2026-12-01T00:00:00"));
        p.put("to", java.time.LocalDateTime.parse("2026-12-07T00:00:00"));
        String sales = sql("selectSalesByDayCategory", p);
        assertTrue(sales.contains("o.order_status in (201, 202, 301, 401, 402)"), sales);
        assertTrue(sales.contains("o.deleted = 0"), sales);
        assertTrue(sales.contains("coalesce(o.pay_time, o.add_time) >= ? and coalesce(o.pay_time, o.add_time) < ?"), sales);
        String events = sql("selectEventsByDayCategory", p);
        assertTrue(events.contains("e.event_type in ('view_item', 'add_to_cart')"), events);
        assertTrue(events.contains("e.origin = 1"), events);
        assertTrue(sql("selectFootprintsByDayCategory", p).contains("litemall_footprint"));
    }
}
