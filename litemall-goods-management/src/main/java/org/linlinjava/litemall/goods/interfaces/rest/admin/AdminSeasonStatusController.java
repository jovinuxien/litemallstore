package org.linlinjava.litemall.goods.interfaces.rest.admin;

import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.domain.LitemallPage;
import org.linlinjava.litemall.goods.application.season.SeasonPageResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only answer to "which season page is the storefront showing, and why".
 *
 * <p>{@code GET /srv/private/admin/insight/season-status} →
 * {@code {today, zone, autoSwitch, calendarSeason, servedPage:{id,name}|null, reason,
 * pagesBySeason:{<key>:[{id,name}]}, pagesWithoutSeason:[{id,name}]}}. {@code reason} is one of
 * {@code switch_off | calendar | no_season_today | no_page_for_season}. Always a fresh decision,
 * never the storefront's one-minute cached one.
 */
@RestController
@RequestMapping("/srv/private/admin/insight")
public class AdminSeasonStatusController {

    private final SeasonPageResolver resolver;

    public AdminSeasonStatusController(SeasonPageResolver resolver) {
        this.resolver = resolver;
    }

    @GetMapping("/season-status")
    public Object status() {
        SeasonPageResolver.Resolution r = resolver.resolve();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("today", r.today().toString());
        data.put("zone", r.zone());
        data.put("autoSwitch", r.autoSwitch());
        data.put("calendarSeason", r.calendarSeason());
        data.put("servedPage", r.page() == null ? null : brief(r.page()));
        data.put("reason", r.reason());
        Map<String, Object> bySeason = new LinkedHashMap<>();
        r.activePagesBySeason().forEach((key, pages) -> bySeason.put(key, briefs(pages)));
        data.put("pagesBySeason", bySeason);
        data.put("pagesWithoutSeason", briefs(r.pagesWithoutSeason()));
        return ResponseUtil.ok(data);
    }

    private static List<Map<String, Object>> briefs(List<LitemallPage> pages) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (LitemallPage page : pages) {
            out.add(brief(page));
        }
        return out;
    }

    private static Map<String, Object> brief(LitemallPage page) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", page.getId());
        vo.put("name", page.getName());
        return vo;
    }
}
