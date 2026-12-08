package org.linlinjava.litemall.goods.application.season;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.linlinjava.litemall.db.dao.LitemallSeasonRuleMapper;
import org.linlinjava.litemall.db.dao.PageMapper;
import org.linlinjava.litemall.db.domain.LitemallPage;
import org.linlinjava.litemall.goods.infrastructure.configuration.LitemallSeasonProperties;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Decides which season page the storefront is served.
 *
 * <p>Switch off ({@code litemall.seasons.auto-switch-enabled=false}): the last-activated season
 * page, whatever the date. Switch on: the season whose rule window contains today, then the
 * active season page whose product rail is set to that season (last-activated first when there
 * are several). An admin therefore prepares one page per season once, leaves them all active,
 * and the calendar does the rest.
 *
 * <p>With the switch on there is deliberately NO fallback to another season's page: no window
 * for today, or no active page for today's season, means no season is served (errno 642 at the
 * edge, and the storefront shows no season link or rail). Showing autumn in December is the
 * failure this class exists to remove.
 *
 * <p>A page is tied to a season only through a {@code goods-list} rail with {@code mode=season}
 * and a {@code seasonKey}. A hand-curated season page (no such rail) is never picked by the
 * calendar.
 */
@Service
public class SeasonPageResolver {

    public static final String REASON_SWITCH_OFF = "switch_off";
    public static final String REASON_CALENDAR = "calendar";
    public static final String REASON_NO_SEASON_TODAY = "no_season_today";
    public static final String REASON_NO_PAGE_FOR_SEASON = "no_page_for_season";

    /** How long a decision is reused; an admin activation shows on the storefront within this. */
    private static final long CACHE_MILLIS = 60_000L;

    /** What was decided, and enough of the working to explain it to an admin. */
    public record Resolution(LocalDate today, String zone, boolean autoSwitch, String calendarSeason,
                             LitemallPage page, String reason,
                             Map<String, List<LitemallPage>> activePagesBySeason,
                             List<LitemallPage> pagesWithoutSeason) {
    }

    private final Log logger = LogFactory.getLog(SeasonPageResolver.class);

    private final PageMapper pageMapper;
    private final LitemallSeasonRuleMapper ruleMapper;
    private final LitemallSeasonProperties properties;
    private final ObjectMapper objectMapper;
    private Clock clock = Clock.systemUTC();

    private volatile Resolution cached;
    private volatile long cachedAt;

    public SeasonPageResolver(PageMapper pageMapper, LitemallSeasonRuleMapper ruleMapper,
                              LitemallSeasonProperties properties, ObjectMapper objectMapper) {
        this.pageMapper = pageMapper;
        this.ruleMapper = ruleMapper;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /** Test seam. */
    void setClock(Clock clock) {
        this.clock = clock;
        this.cached = null;
    }

    /** The season page to serve now, or null for "no season". Reuses a decision for a minute. */
    public LitemallPage currentPage() {
        Resolution hit = cached;
        long now = clock.millis();
        if (hit == null || now - cachedAt >= CACHE_MILLIS || now < cachedAt) {
            hit = resolve();
            cached = hit;
            cachedAt = now;
        }
        return hit.page();
    }

    /** A fresh decision with its working, uncached (admin status). */
    public Resolution resolve() {
        ZoneId zone = zone();
        LocalDate today = LocalDate.now(clock.withZone(zone));
        List<LitemallPage> active = pageMapper.selectActiveListByCategory(LitemallPage.CATEGORY_SEASON);
        Map<String, List<LitemallPage>> bySeason = new LinkedHashMap<>();
        List<LitemallPage> withoutSeason = new ArrayList<>();
        if (active != null) {
            for (LitemallPage page : active) {
                Set<String> keys = seasonKeysOf(page);
                if (keys.isEmpty()) {
                    withoutSeason.add(page);
                }
                for (String key : keys) {
                    bySeason.computeIfAbsent(key, k -> new ArrayList<>()).add(page);
                }
            }
        }
        String season = SeasonCalendar.seasonFor(ruleMapper.selectAll(true), today);

        if (!properties.isAutoSwitchEnabled()) {
            LitemallPage page = active == null || active.isEmpty() ? null : active.get(0);
            return new Resolution(today, zone.getId(), false, season, page, REASON_SWITCH_OFF,
                    bySeason, withoutSeason);
        }
        if (season == null) {
            return new Resolution(today, zone.getId(), true, null, null, REASON_NO_SEASON_TODAY,
                    bySeason, withoutSeason);
        }
        List<LitemallPage> candidates = bySeason.get(season);
        if (candidates == null || candidates.isEmpty()) {
            return new Resolution(today, zone.getId(), true, season, null, REASON_NO_PAGE_FOR_SEASON,
                    bySeason, withoutSeason);
        }
        return new Resolution(today, zone.getId(), true, season, candidates.get(0), REASON_CALENDAR,
                bySeason, withoutSeason);
    }

    private ZoneId zone() {
        try {
            return ZoneId.of(properties.getZone().trim());
        } catch (RuntimeException ex) {
            logger.warn("litemall.seasons.zone '" + properties.getZone()
                    + "' is not a time zone; using Europe/Stockholm");
            return ZoneId.of("Europe/Stockholm");
        }
    }

    /** Season keys named by the page's {@code mode=season} goods-list rails, in page order. */
    Set<String> seasonKeysOf(LitemallPage page) {
        Set<String> keys = new LinkedHashSet<>();
        if (page == null || page.getConfig() == null) {
            return keys;
        }
        try {
            JsonNode components = objectMapper.readTree(page.getConfig()).path("components");
            for (JsonNode component : components) {
                JsonNode config = component.path("config");
                if ("goods-list".equals(component.path("type").asText())
                        && "season".equals(config.path("mode").asText())) {
                    String key = config.path("seasonKey").asText("").trim();
                    if (!key.isEmpty()) {
                        keys.add(key);
                    }
                }
            }
        } catch (Exception ex) {
            logger.warn("season page " + page.getId() + " has unreadable config; not tied to a season");
        }
        return keys;
    }
}
