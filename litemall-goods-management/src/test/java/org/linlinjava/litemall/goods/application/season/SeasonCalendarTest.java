package org.linlinjava.litemall.goods.application.season;

import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.domain.LitemallSeasonRule;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public class SeasonCalendarTest {

    static LitemallSeasonRule rule(String key, String start, String end, boolean enabled) {
        LitemallSeasonRule rule = new LitemallSeasonRule();
        rule.setSeasonKey(key);
        rule.setWindowStartMd(start);
        rule.setWindowEndMd(end);
        rule.setEnabled(enabled);
        rule.setDeleted(false);
        return rule;
    }

    /** The four rows V64 seeds. */
    static List<LitemallSeasonRule> seeded() {
        List<LitemallSeasonRule> rules = new ArrayList<>();
        rules.add(rule("autumn", "09-01", "11-30", true));
        rules.add(rule("spring", "03-01", "05-31", true));
        rules.add(rule("summer", "06-01", "08-31", true));
        rules.add(rule("winter", "12-01", "02-28", true));
        return rules;
    }

    private static String on(String date) {
        return SeasonCalendar.seasonFor(seeded(), LocalDate.parse(date));
    }

    @Test
    public void everyBoundaryOfTheSeededWindows() {
        assertEquals("autumn", on("2026-09-01"));
        assertEquals("autumn", on("2026-11-30"));
        assertEquals("winter", on("2026-12-01"));
        assertEquals("winter", on("2026-12-08"));
        assertEquals("winter", on("2026-12-31"));
        assertEquals("winter", on("2027-01-01"));
        assertEquals("winter", on("2027-02-28"));
        assertEquals("spring", on("2027-03-01"));
        assertEquals("spring", on("2027-05-31"));
        assertEquals("summer", on("2027-06-01"));
        assertEquals("summer", on("2027-08-31"));
    }

    @Test
    public void leapDayReadsAsThe28thWhenNoWindowNamesIt() {
        assertEquals("winter", on("2028-02-29"));
    }

    @Test
    public void leapDayInsideAWindowThatNamesItNeedsNoFallback() {
        List<LitemallSeasonRule> rules = List.of(rule("event", "02-29", "02-29", true),
                rule("winter", "12-01", "02-28", true));
        assertEquals("event", SeasonCalendar.seasonFor(rules, LocalDate.parse("2028-02-29")));
    }

    @Test
    public void aGapBetweenWindowsIsNoSeason() {
        List<LitemallSeasonRule> rules = List.of(rule("autumn", "09-01", "11-15", true),
                rule("winter", "12-01", "02-28", true));
        assertNull(SeasonCalendar.seasonFor(rules, LocalDate.parse("2026-11-20")));
    }

    @Test
    public void aDisabledRuleNeverCounts() {
        List<LitemallSeasonRule> rules = List.of(rule("winter", "12-01", "02-28", false));
        assertNull(SeasonCalendar.seasonFor(rules, LocalDate.parse("2026-12-08")));
    }

    @Test
    public void overlappingWindowsGoToTheOneThatStartedMostRecently() {
        List<LitemallSeasonRule> rules = new ArrayList<>(seeded());
        rules.add(rule("black-friday", "11-23", "11-30", true));
        assertEquals("autumn", SeasonCalendar.seasonFor(rules, LocalDate.parse("2026-11-22")));
        assertEquals("black-friday", SeasonCalendar.seasonFor(rules, LocalDate.parse("2026-11-23")));
        assertEquals("black-friday", SeasonCalendar.seasonFor(rules, LocalDate.parse("2026-11-30")));
        assertEquals("winter", SeasonCalendar.seasonFor(rules, LocalDate.parse("2026-12-01")));
    }

    @Test
    public void anEventLaidOverAWrappingWindowWinsAcrossTheYearEnd() {
        List<LitemallSeasonRule> rules = new ArrayList<>(seeded());
        rules.add(rule("new-year", "12-27", "01-02", true));
        assertEquals("winter", SeasonCalendar.seasonFor(rules, LocalDate.parse("2026-12-26")));
        assertEquals("new-year", SeasonCalendar.seasonFor(rules, LocalDate.parse("2027-01-01")));
        assertEquals("winter", SeasonCalendar.seasonFor(rules, LocalDate.parse("2027-01-03")));
    }

    @Test
    public void aRuleWithAnUnreadableWindowIsSkippedNotFatal() {
        List<LitemallSeasonRule> rules = List.of(rule("broken", "13-40", "xx", true),
                rule("winter", "12-01", "02-28", true));
        assertEquals("winter", SeasonCalendar.seasonFor(rules, LocalDate.parse("2026-12-08")));
    }

    @Test
    public void nothingToReadIsNoSeason() {
        assertNull(SeasonCalendar.seasonFor(List.of(), LocalDate.parse("2026-12-08")));
        assertNull(SeasonCalendar.seasonFor(null, LocalDate.parse("2026-12-08")));
    }
}
