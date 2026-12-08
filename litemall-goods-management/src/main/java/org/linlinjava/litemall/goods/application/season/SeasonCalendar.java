package org.linlinjava.litemall.goods.application.season;

import org.linlinjava.litemall.db.domain.LitemallSeasonRule;

import java.time.LocalDate;
import java.time.MonthDay;
import java.util.List;

/**
 * Which season a date falls in, read off the rule windows. Pure: no clock, no database.
 *
 * <p>Windows are recurring month-day ranges, inclusive at both ends, and may wrap the year end
 * (winter: 12-01 to 02-28). Only enabled rules count. When several windows contain the date the
 * one that STARTED most recently wins, so a short event row ("Black Friday") laid over a long
 * season takes the page for its own days and hands it back afterwards. 29 February is read as
 * 28 February when no window names it, so a window ending 02-28 does not drop a day every leap
 * year.
 */
public final class SeasonCalendar {

    /** A leap year, so 02-29 has a position of its own. */
    private static final int REFERENCE_YEAR = 2000;
    private static final int YEAR_DAYS = 366;

    private SeasonCalendar() {
    }

    /** The season key for {@code today}, or null when no enabled window contains it. */
    public static String seasonFor(List<LitemallSeasonRule> rules, LocalDate today) {
        if (rules == null || today == null) {
            return null;
        }
        MonthDay day = MonthDay.from(today);
        String key = pick(rules, day);
        if (key == null && day.equals(MonthDay.of(2, 29))) {
            key = pick(rules, MonthDay.of(2, 28));
        }
        return key;
    }

    private static String pick(List<LitemallSeasonRule> rules, MonthDay day) {
        String best = null;
        int bestSince = Integer.MAX_VALUE;
        for (LitemallSeasonRule rule : rules) {
            if (rule == null || !Boolean.TRUE.equals(rule.getEnabled())
                    || Boolean.TRUE.equals(rule.isDeleted()) || rule.getSeasonKey() == null) {
                continue;
            }
            MonthDay start = parse(rule.getWindowStartMd());
            MonthDay end = parse(rule.getWindowEndMd());
            if (start == null || end == null) {
                continue;
            }
            int length = Math.floorMod(ordinal(end) - ordinal(start), YEAR_DAYS);
            int since = Math.floorMod(ordinal(day) - ordinal(start), YEAR_DAYS);
            if (since > length) {
                continue;
            }
            if (since < bestSince || (since == bestSince && rule.getSeasonKey().compareTo(best) < 0)) {
                best = rule.getSeasonKey();
                bestSince = since;
            }
        }
        return best;
    }

    private static int ordinal(MonthDay md) {
        return md.atYear(REFERENCE_YEAR).getDayOfYear();
    }

    /** {@code MM-DD}, or null when the stored text is not a real date (the rule is then skipped). */
    static MonthDay parse(String text) {
        if (text == null) {
            return null;
        }
        try {
            return MonthDay.parse("--" + text.trim());
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
