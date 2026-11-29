package org.linlinjava.litemall.goods.application.search;

import org.linlinjava.litemall.db.domain.LitemallKeyword;
import org.linlinjava.litemall.db.domain.LitemallSearchHistory;
import org.linlinjava.litemall.db.service.LitemallKeywordService;
import org.linlinjava.litemall.db.service.LitemallSearchHistoryService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Search keyword helpers (litemall-wx-api {@code WxSearchController} parity) — the default/hot
 * keyword chrome and the keyword autocomplete. Distinct from the OCS full-text search/suggest
 * ({@link SearchService}); these are backed by the curated {@code litemall_keyword} table (managed
 * by the admin keyword controller) + the per-user search history.
 *
 * <p>Anonymous-first: {@code index} returns an empty history for visitors (userId null); the
 * authenticated clear-history action is intentionally NOT here (user-service follow-up).
 */
@Service
public class SearchKeywordService {

    private final LitemallKeywordService keywordService;
    private final LitemallSearchHistoryService searchHistoryService;

    public SearchKeywordService(LitemallKeywordService keywordService,
                                LitemallSearchHistoryService searchHistoryService) {
        this.keywordService = keywordService;
        this.searchHistoryService = searchHistoryService;
    }

    /**
     * {defaultKeyword, hotKeywordList, historyKeywordList} — history empty when anonymous.
     *
     * <p>The hot list is served in trust order ({@code sort_order} asc: admin 100, demand 999,
     * catalogue 1000), so a client that shows only the first few takes curation first. The
     * default keyword is the {@code is_default} row while that row is still served as hot;
     * once the refresh has un-hotted it (it no longer returns a real result page) the first
     * served hot keyword takes its place. With no hot rows at all the {@code is_default} row
     * is still returned, so the field is never null while the table has one.
     */
    public Map<String, Object> index(Integer userId) {
        LitemallKeyword markedDefault = keywordService.queryDefault();
        List<LitemallKeyword> queried = keywordService.queryHots();
        List<LitemallKeyword> hotKeywordList = new ArrayList<>(queried == null ? List.of() : queried);
        hotKeywordList.sort(SERVED_ORDER);
        List<LitemallSearchHistory> historyList =
                userId != null ? searchHistoryService.queryByUid(userId) : new ArrayList<>(0);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("defaultKeyword", defaultOf(markedDefault, hotKeywordList));
        data.put("historyKeywordList", historyList);
        data.put("hotKeywordList", hotKeywordList);
        return data;
    }

    private static final Comparator<LitemallKeyword> SERVED_ORDER =
            Comparator.comparing((LitemallKeyword k) -> k.getSortOrder() == null ? Integer.MAX_VALUE : k.getSortOrder())
                    .thenComparing(k -> k.getId() == null ? Integer.MAX_VALUE : k.getId());

    private static LitemallKeyword defaultOf(LitemallKeyword markedDefault, List<LitemallKeyword> served) {
        if (served.isEmpty()) {
            return markedDefault;
        }
        if (markedDefault != null && markedDefault.getId() != null) {
            for (LitemallKeyword hot : served) {
                if (markedDefault.getId().equals(hot.getId())) {
                    return markedDefault;
                }
            }
        }
        return served.get(0);
    }

    /** Keyword autocomplete: the matching keyword phrases for a prefix. */
    public List<String> helper(String keyword, Integer page, Integer limit) {
        List<LitemallKeyword> matches = keywordService.queryByKeyword(keyword, page, limit);
        List<String> keys = new ArrayList<>(matches.size());
        for (LitemallKeyword k : matches) {
            keys.add(k.getKeyword());
        }
        return keys;
    }
}
