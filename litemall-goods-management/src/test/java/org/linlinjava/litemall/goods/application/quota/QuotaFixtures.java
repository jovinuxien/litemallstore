package org.linlinjava.litemall.goods.application.quota;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.linlinjava.litemall.db.dao.CatalogQuotaMapper;
import org.linlinjava.litemall.db.domain.LitemallCatalogQuota;
import org.linlinjava.litemall.db.domain.LitemallCategory;
import org.linlinjava.litemall.db.service.LitemallCategoryService;
import org.linlinjava.litemall.goods.infrastructure.configuration.InventoryFlowProperties;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A small category tree and two segment rows shared by the quota tests.
 *
 * <pre>
 *   1 Men's Clothing ── 11 Shirts, 12 Pants
 *   2 Toys, Kids      ── 21 Boys Clothing ── 211 Boy T-Shirts
 *                     ── 22 Girls Clothing ── 221 Girl Dresses
 *   3 Bags & Shoes    ── 31 Men's Bags ── 311 Wallets, 312 Girls Bags
 *   9 Other           ── 91 Stuff
 * </pre>
 * men = nodes [1, 31] minus [312]; boys = node [21] with title rule girl/boy.
 */
final class QuotaFixtures {

    private QuotaFixtures() {
    }

    static LitemallCategoryService tree() {
        LitemallCategoryService service = mock(LitemallCategoryService.class);
        when(service.queryByPid(anyInt())).thenReturn(List.of());
        children(service, 1, 11, 12);
        children(service, 2, 21, 22);
        children(service, 21, 211);
        children(service, 22, 221);
        children(service, 3, 31);
        children(service, 31, 311, 312);
        children(service, 9, 91);
        return service;
    }

    private static void children(LitemallCategoryService service, int pid, int... ids) {
        List<LitemallCategory> list = new ArrayList<>();
        for (int id : ids) {
            LitemallCategory c = new LitemallCategory();
            c.setId(id);
            c.setPid(pid);
            list.add(c);
        }
        when(service.queryByPid(pid)).thenReturn(list);
    }

    static LitemallCatalogQuota row(String key, String share, String margin, String nodes, String excluded,
                                    String excludeTerms, String keepTerms, boolean enabled) {
        LitemallCatalogQuota q = new LitemallCatalogQuota();
        q.setSegKey(key);
        q.setName(key);
        q.setSharePct(new BigDecimal(share));
        q.setMargin(margin == null ? null : new BigDecimal(margin));
        q.setCategoryIds(nodes);
        q.setExcludeCategoryIds(excluded);
        q.setExcludeTitleTerms(excludeTerms);
        q.setKeepTitleTerms(keepTerms);
        q.setEnabled(enabled);
        return q;
    }

    static List<LitemallCatalogQuota> menAndBoys() {
        return List.of(
                row("men", "50", "2.5", "[1,31]", "[312]", "[]", "[]", true),
                row("boys", "40", null, "[21]", "[]", "[\"girl\"]", "[\"boy\"]", true));
    }

    static InventoryFlowProperties properties(boolean enabled, int cap) {
        InventoryFlowProperties p = new InventoryFlowProperties();
        p.setQuotaEnabled(enabled);
        p.setCatalogTarget(cap);
        return p;
    }

    static QuotaSegments segments(CatalogQuotaMapper mapper, InventoryFlowProperties properties) {
        return new QuotaSegments(mapper, tree(), properties);
    }

    static Map<String, Object> count(int categoryId, long mirrored, long onSale) {
        Map<String, Object> row = new HashMap<>();
        row.put("categoryId", categoryId);
        row.put("mirrored", mirrored);
        row.put("onSale", onSale);
        return row;
    }
}
