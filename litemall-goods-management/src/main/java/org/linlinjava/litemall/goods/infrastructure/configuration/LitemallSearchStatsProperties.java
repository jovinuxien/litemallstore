package org.linlinjava.litemall.goods.infrastructure.configuration;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Wave-22 search demand analytics knobs ({@code litemall.search-stats.*}). The nightly
 * rollup aggregates {@code litemall_search_history} and the Phase-0 behavioral log into
 * {@code litemall_search_stat_daily}, then the trending refresh derives hot keywords from
 * real demand and from the catalogue itself (additive over the curated
 * {@code litemall_keyword} set — nothing is deleted; a hot row that stops returning a real
 * result page is un-hotted and reported). Cron default 04:45 — after the 04:30 promo scorer, before
 * the 05:00 auto-deal tick.
 */
@Component
@Data
@ConfigurationProperties(prefix = "litemall.search-stats")
public class LitemallSearchStatsProperties {

    /** Kill-switch: env LITEMALL_SEARCHSTATS_ENABLED=false stops the nightly rollup + trending refresh. */
    private boolean enabled = true;

    /**
     * How many trailing days the nightly run recomputes (today inclusive). 2 = yesterday
     * gets its final counts, today gets a fresh partial (overwritten again tomorrow —
     * the upsert is an absolute recompute, so re-rolling is idempotent). Also absorbs
     * late-arriving behavioral events (occurred_at is clamped up to 7d back at ingest).
     */
    private int rollupDays = 2;

    /** Top-N demand queries the trending refresh promotes into hot keywords. */
    private int trendingTop = 8;

    /** Demand window (days) the trending refresh ranks over. */
    private int trendingWindowDays = 7;

    /** A query needs at least this many in-window searches to become a hot keyword. */
    private int trendingMinSearches = 3;

    /**
     * Catalogue-derived hot keywords (category names + recurring title terms). They supply the
     * "Trending" chips while search traffic is too thin for the demand pass to fire. False
     * leaves existing catalogue rows as they are and proposes no new ones.
     */
    private boolean catalogEnabled = true;

    /** How many catalogue-derived keywords the refresh keeps hot. */
    private int catalogTop = 8;

    /** A title word / word pair must appear in at least this many on-sale titles to be a candidate. */
    private int catalogMinTitleFrequency = 15;

    /** Upper bound on title terms run against the index per refresh (one search each). */
    private int catalogCandidateScanLimit = 150;

    /** Extra stop words for the title scan (comma-separated), on top of the built-in list. */
    private String catalogStopWords = "";

    /**
     * A hot keyword must return at least this many products from a non-relaxed match on our
     * own index. Applies to every origin: demand, catalogue and — as a reported un-hot — admin.
     */
    private int minResults = 12;
}
