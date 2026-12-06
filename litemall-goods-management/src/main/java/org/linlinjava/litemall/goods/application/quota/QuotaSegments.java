package org.linlinjava.litemall.goods.application.quota;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.linlinjava.litemall.db.dao.CatalogQuotaMapper;
import org.linlinjava.litemall.db.domain.LitemallCatalogQuota;
import org.linlinjava.litemall.db.domain.LitemallCategory;
import org.linlinjava.litemall.db.service.LitemallCategoryService;
import org.linlinjava.litemall.goods.infrastructure.configuration.InventoryFlowProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The quota segments as the rest of the module needs them: which segment a category belongs to,
 * whether a title is allowed in it, and which margin it prices at.
 *
 * <p>A segment row lists category NODES of any level; here each is expanded to its whole subtree
 * (minus the excluded nodes' subtrees), so every lookup is a set membership. Segments are checked
 * in display order and the first match wins, so a category can belong to one segment only.
 *
 * <p>Cached for a minute and invalidated by the admin edits. A failed read keeps the previous
 * snapshot: a database hiccup must not flip pricing or the on-sale rule for a night.
 */
@Component
public class QuotaSegments {

    private static final Logger log = LoggerFactory.getLogger(QuotaSegments.class);
    private static final long TTL_MS = 60 * 1000L;
    private static final ObjectMapper JSON = new ObjectMapper();

    /** One segment, expanded. {@code categories} holds every category id that belongs to it. */
    public record Segment(String key, String name, BigDecimal sharePct, BigDecimal margin,
                          List<Integer> nodeIds, List<Integer> excludedNodeIds, Set<Integer> categories,
                          List<String> excludeTitleTerms, List<String> keepTitleTerms, boolean enabled) {

        /** False when the title names something the segment keeps out (girls' items in boys'). */
        public boolean titleAllowed(String title) {
            if (excludeTitleTerms.isEmpty() || title == null) {
                return true;
            }
            String lower = title.toLowerCase(Locale.ROOT);
            boolean excluded = false;
            for (String term : excludeTitleTerms) {
                if (lower.contains(term)) {
                    excluded = true;
                    break;
                }
            }
            if (!excluded) {
                return true;
            }
            for (String term : keepTitleTerms) {
                if (lower.contains(term)) {
                    return true;
                }
            }
            return false;
        }
    }

    private final CatalogQuotaMapper quotaMapper;
    private final LitemallCategoryService categoryService;
    private final InventoryFlowProperties properties;

    private volatile List<Segment> snapshot = List.of();
    private volatile long loadedAt = 0L;

    public QuotaSegments(CatalogQuotaMapper quotaMapper, LitemallCategoryService categoryService,
                         InventoryFlowProperties properties) {
        this.quotaMapper = quotaMapper;
        this.categoryService = categoryService;
        this.properties = properties;
    }

    /** Is the model switched on AND is there at least one enabled segment to act on? */
    public boolean active() {
        return properties.isQuotaEnabled() && !enabled().isEmpty();
    }

    /** Every segment row, disabled ones included, in display order. */
    public List<Segment> all() {
        long now = System.currentTimeMillis();
        if (now - loadedAt < TTL_MS) {
            return snapshot;
        }
        synchronized (this) {
            if (System.currentTimeMillis() - loadedAt < TTL_MS) {
                return snapshot;
            }
            try {
                List<Segment> fresh = new ArrayList<>();
                for (LitemallCatalogQuota row : quotaMapper.selectAll()) {
                    fresh.add(expand(row));
                }
                snapshot = List.copyOf(fresh);
            } catch (RuntimeException e) {
                log.warn("quota segments unreadable — keeping the previous snapshot: {}", e.getMessage());
            }
            loadedAt = System.currentTimeMillis();
            return snapshot;
        }
    }

    public List<Segment> enabled() {
        List<Segment> out = new ArrayList<>();
        for (Segment s : all()) {
            if (s.enabled()) {
                out.add(s);
            }
        }
        return out;
    }

    public Segment byKey(String key) {
        for (Segment s : all()) {
            if (s.key().equals(key)) {
                return s;
            }
        }
        return null;
    }

    /** The enabled segment a category belongs to, or null. */
    public Segment ofCategory(Integer categoryId) {
        if (categoryId == null) {
            return null;
        }
        for (Segment s : enabled()) {
            if (s.categories().contains(categoryId)) {
                return s;
            }
        }
        return null;
    }

    /**
     * The margin the quota model sets for a category, or null when it sets none (model off, the
     * category is in no segment, or its segment leaves pricing to the category override).
     */
    public BigDecimal marginForCategory(Integer categoryId) {
        if (!properties.isQuotaEnabled()) {
            return null;
        }
        Segment s = ofCategory(categoryId);
        return s == null ? null : s.margin();
    }

    /** Does any enabled segment set a margin while the model is on? */
    public boolean setsMargins() {
        if (!properties.isQuotaEnabled()) {
            return false;
        }
        for (Segment s : enabled()) {
            if (s.margin() != null) {
                return true;
            }
        }
        return false;
    }

    /** Every category id that belongs to some enabled segment. */
    public Set<Integer> allCategories() {
        Set<Integer> out = new LinkedHashSet<>();
        for (Segment s : enabled()) {
            out.addAll(s.categories());
        }
        return out;
    }

    public void invalidate() {
        loadedAt = 0L;
    }

    private Segment expand(LitemallCatalogQuota row) {
        List<Integer> nodes = ints(row.getCategoryIds());
        List<Integer> excluded = ints(row.getExcludeCategoryIds());
        Set<Integer> cut = new LinkedHashSet<>();
        for (Integer id : excluded) {
            collect(id, cut, 0);
        }
        Set<Integer> categories = new LinkedHashSet<>();
        for (Integer id : nodes) {
            collect(id, categories, 0);
        }
        categories.removeAll(cut);
        return new Segment(row.getSegKey(), row.getName(), row.getSharePct(), row.getMargin(),
                List.copyOf(nodes), List.copyOf(excluded), Set.copyOf(categories),
                lower(strings(row.getExcludeTitleTerms())), lower(strings(row.getKeepTitleTerms())),
                !Boolean.FALSE.equals(row.getEnabled()));
    }

    private void collect(Integer id, Set<Integer> acc, int depth) {
        if (id == null || depth > 6 || !acc.add(id)) {
            return;
        }
        for (LitemallCategory child : categoryService.queryByPid(id)) {
            collect(child.getId(), acc, depth + 1);
        }
    }

    static List<Integer> ints(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Integer> parsed = JSON.readValue(json, new TypeReference<List<Integer>>() { });
            List<Integer> out = new ArrayList<>();
            for (Integer i : parsed) {
                if (i != null) {
                    out.add(i);
                }
            }
            return out;
        } catch (Exception e) {
            log.warn("quota segment list is not a JSON array of numbers ({}): treated as empty", json);
            return List.of();
        }
    }

    static List<String> strings(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> parsed = JSON.readValue(json, new TypeReference<List<String>>() { });
            List<String> out = new ArrayList<>();
            for (String s : parsed) {
                if (s != null && !s.isBlank()) {
                    out.add(s.trim());
                }
            }
            return out;
        } catch (Exception e) {
            log.warn("quota segment list is not a JSON array of strings ({}): treated as empty", json);
            return List.of();
        }
    }

    private static List<String> lower(List<String> terms) {
        List<String> out = new ArrayList<>();
        for (String t : terms) {
            out.add(t.toLowerCase(Locale.ROOT));
        }
        return List.copyOf(out);
    }
}
