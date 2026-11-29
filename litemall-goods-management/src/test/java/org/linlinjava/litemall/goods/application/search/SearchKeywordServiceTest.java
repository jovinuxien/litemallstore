package org.linlinjava.litemall.goods.application.search;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.domain.LitemallKeyword;
import org.linlinjava.litemall.db.service.LitemallKeywordService;
import org.linlinjava.litemall.db.service.LitemallSearchHistoryService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class SearchKeywordServiceTest {

    private LitemallKeywordService keywordService;
    private SearchKeywordService service;

    @BeforeEach
    public void setUp() {
        keywordService = mock(LitemallKeywordService.class);
        service = new SearchKeywordService(keywordService, mock(LitemallSearchHistoryService.class));
    }

    private static LitemallKeyword row(int id, String keyword, Integer sortOrder) {
        LitemallKeyword row = new LitemallKeyword();
        row.setId(id);
        row.setKeyword(keyword);
        row.setSortOrder(sortOrder);
        return row;
    }

    @SuppressWarnings("unchecked")
    private static List<Integer> servedIds(Map<String, Object> data) {
        return ((List<LitemallKeyword>) data.get("hotKeywordList")).stream().map(LitemallKeyword::getId).toList();
    }

    @Test
    public void hotListIsServedAdminThenDemandThenCatalogue() {
        when(keywordService.queryHots()).thenReturn(List.of(
                row(20, "planter", 1000), row(12, "dresses", 999), row(30, "autumn", 100), row(9, "garden", 100)));

        assertEquals(List.of(9, 30, 12, 20), servedIds(service.index(null)));
    }

    @Test
    public void markedDefaultIsServedWhileItIsStillHot() {
        LitemallKeyword marked = row(30, "autumn", 100);
        when(keywordService.queryDefault()).thenReturn(marked);
        when(keywordService.queryHots()).thenReturn(List.of(row(9, "garden", 100), row(30, "autumn", 100)));

        assertEquals(marked, service.index(null).get("defaultKeyword"));
    }

    @Test
    public void unhottedDefaultGivesWayToTheFirstServedKeyword() {
        when(keywordService.queryDefault()).thenReturn(row(6, "Gift Pack Early Access", 1));
        when(keywordService.queryHots()).thenReturn(List.of(row(20, "planter", 1000), row(9, "garden", 100)));

        assertEquals(9, ((LitemallKeyword) service.index(null).get("defaultKeyword")).getId());
    }

    @Test
    public void withNoHotRowsTheMarkedDefaultIsStillReturned() {
        LitemallKeyword marked = row(6, "Gift Pack Early Access", 1);
        when(keywordService.queryDefault()).thenReturn(marked);
        when(keywordService.queryHots()).thenReturn(List.of());

        Map<String, Object> data = service.index(null);
        assertEquals(marked, data.get("defaultKeyword"));
        assertEquals(List.of(), data.get("hotKeywordList"));
    }

    @Test
    public void anEmptyTableServesNullDefaultWithoutFailing() {
        when(keywordService.queryDefault()).thenReturn(null);
        when(keywordService.queryHots()).thenReturn(null);

        assertNull(service.index(null).get("defaultKeyword"));
    }
}
