package org.linlinjava.litemall.goods.application.season;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.dao.LitemallSeasonRuleMapper;
import org.linlinjava.litemall.db.dao.PageMapper;
import org.linlinjava.litemall.db.domain.LitemallPage;
import org.linlinjava.litemall.goods.application.content.PageService;
import org.linlinjava.litemall.goods.domain.service.elastic.SeasonSignalResolver;
import org.linlinjava.litemall.goods.infrastructure.configuration.LitemallSeasonProperties;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class SeasonPageResolverTest {

    private PageMapper pageMapper;
    private LitemallSeasonRuleMapper ruleMapper;
    private LitemallSeasonProperties properties;
    private SeasonPageResolver resolver;

    @BeforeEach
    public void setUp() {
        pageMapper = mock(PageMapper.class);
        ruleMapper = mock(LitemallSeasonRuleMapper.class);
        properties = new LitemallSeasonProperties();
        properties.setAutoSwitchEnabled(true);
        when(ruleMapper.selectAll(anyBoolean())).thenReturn(SeasonCalendarTest.seeded());
        resolver = new SeasonPageResolver(pageMapper, ruleMapper, properties, new ObjectMapper());
        at("2026-12-08T10:00:00Z");
    }

    private void at(String instant) {
        resolver.setClock(Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    private static LitemallPage page(int id, String name, String componentsJson) {
        LitemallPage page = new LitemallPage();
        page.setId(id);
        page.setName(name);
        page.setCategory("season");
        page.setStatus("active");
        page.setDeleted(false);
        page.setConfig("{\"version\":\"1.1\",\"components\":" + componentsJson + "}");
        return page;
    }

    private static LitemallPage seasonPage(int id, String key) {
        return page(id, key + " page", "[{\"type\":\"rich-text\",\"config\":{\"html\":\"x\"}},"
                + "{\"type\":\"goods-list\",\"config\":{\"mode\":\"season\",\"seasonKey\":\"" + key + "\"}}]");
    }

    private void active(LitemallPage... pages) {
        when(pageMapper.selectActiveListByCategory("season")).thenReturn(List.of(pages));
    }

    @Test
    public void theCalendarPicksTheWinterPageEvenWhenAutumnWasActivatedLast() {
        active(seasonPage(5, "autumn"), seasonPage(9, "winter"));
        SeasonPageResolver.Resolution r = resolver.resolve();
        assertEquals("winter", r.calendarSeason());
        assertEquals(9, r.page().getId());
        assertEquals(SeasonPageResolver.REASON_CALENDAR, r.reason());
    }

    @Test
    public void theServedPageChangesAtTheWindowBoundary() {
        active(seasonPage(5, "autumn"), seasonPage(9, "winter"));
        at("2026-11-30T12:00:00Z");
        assertEquals(5, resolver.currentPage().getId());
        at("2026-12-01T12:00:00Z");
        assertEquals(9, resolver.currentPage().getId());
    }

    @Test
    public void todayIsReadInTheConfiguredZoneNotUtc() {
        active(seasonPage(5, "autumn"), seasonPage(9, "winter"));
        // 23:30 UTC on 30 Nov is already 1 Dec in Stockholm.
        at("2026-11-30T23:30:00Z");
        assertEquals(9, resolver.resolve().page().getId());
        properties.setZone("UTC");
        assertEquals(5, resolver.resolve().page().getId());
    }

    @Test
    public void anUnknownZoneFallsBackToStockholm() {
        active(seasonPage(9, "winter"));
        properties.setZone("Mars/Olympus");
        assertEquals("Europe/Stockholm", resolver.resolve().zone());
    }

    @Test
    public void noPageForTodaysSeasonMeansNoSeasonNotAnotherSeasonsPage() {
        active(seasonPage(5, "autumn"));
        SeasonPageResolver.Resolution r = resolver.resolve();
        assertNull(r.page());
        assertEquals("winter", r.calendarSeason());
        assertEquals(SeasonPageResolver.REASON_NO_PAGE_FOR_SEASON, r.reason());
        assertTrue(r.activePagesBySeason().containsKey("autumn"));
    }

    @Test
    public void noWindowForTodayMeansNoSeason() {
        when(ruleMapper.selectAll(anyBoolean())).thenReturn(List.of());
        active(seasonPage(9, "winter"));
        SeasonPageResolver.Resolution r = resolver.resolve();
        assertNull(r.page());
        assertEquals(SeasonPageResolver.REASON_NO_SEASON_TODAY, r.reason());
    }

    @Test
    public void aHandCuratedPageIsNeverPickedByTheCalendar() {
        LitemallPage curated = page(7, "Hand picked", "[{\"type\":\"goods-list\","
                + "\"config\":{\"mode\":\"byIds\",\"goodsIds\":[1,2],\"seasonKey\":\"winter\"}}]");
        active(curated);
        SeasonPageResolver.Resolution r = resolver.resolve();
        assertNull(r.page());
        assertEquals(1, r.pagesWithoutSeason().size());
    }

    @Test
    public void twoPagesForOneSeasonGoToTheLastActivated() {
        active(seasonPage(12, "winter"), seasonPage(9, "winter"));
        assertEquals(12, resolver.resolve().page().getId());
    }

    @Test
    public void anUnreadableConfigCostsThatPageOnly() {
        LitemallPage broken = page(3, "Broken", "[");
        active(broken, seasonPage(9, "winter"));
        assertEquals(9, resolver.resolve().page().getId());
    }

    @Test
    public void switchOffServesTheLastActivatedPageWhateverTheDate() {
        properties.setAutoSwitchEnabled(false);
        active(seasonPage(5, "autumn"), seasonPage(9, "winter"));
        SeasonPageResolver.Resolution r = resolver.resolve();
        assertEquals(5, r.page().getId());
        assertEquals(SeasonPageResolver.REASON_SWITCH_OFF, r.reason());
        assertEquals("winter", r.calendarSeason());
        assertFalse(r.autoSwitch());
    }

    @Test
    public void switchOffWithNoActivePageIsNoSeason() {
        properties.setAutoSwitchEnabled(false);
        active();
        assertNull(resolver.resolve().page());
    }

    @Test
    public void theStorefrontDecisionIsReusedForAMinuteThenTakenAgain() {
        active(seasonPage(9, "winter"));
        resolver.currentPage();
        resolver.currentPage();
        verify(pageMapper, times(1)).selectActiveListByCategory("season");
        at("2026-12-08T10:01:01Z");
        // setClock drops the cache; a second call inside the new minute must not re-read.
        resolver.currentPage();
        resolver.currentPage();
        verify(pageMapper, times(2)).selectActiveListByCategory("season");
    }

    @Test
    public void pageServiceServesTheResolversPageAndNeverTheLastActivatedQuery() {
        active(seasonPage(5, "autumn"), seasonPage(9, "winter"));
        SeasonSignalResolver signals = mock(SeasonSignalResolver.class);
        when(signals.publishedGoodsIds(anyString(), anyInt())).thenReturn(List.of(1, 2, 3));
        PageService service = new PageService(pageMapper, new ObjectMapper(), signals, properties);
        service.setSeasonPageResolver(resolver);
        Map<String, Object> view = service.activeByCategory("season");
        assertEquals(9, view.get("id"));
        verify(pageMapper, never()).selectActiveByCategory(anyString());
    }

    @Test
    public void pageServiceAnswersNoSeasonWhenTheResolverHasNone() {
        active(seasonPage(5, "autumn"));
        PageService service = new PageService(pageMapper, new ObjectMapper(),
                mock(SeasonSignalResolver.class), properties);
        service.setSeasonPageResolver(resolver);
        assertNull(service.activeByCategory("season"));
    }
}
