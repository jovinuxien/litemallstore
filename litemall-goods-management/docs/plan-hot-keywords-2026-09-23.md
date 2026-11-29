# Plan — dynamic hot keywords, Parts A + C (written 2026-09-23, re-verified 2026-10-10)

**Status:** APPROVED 2026-11-29 and BUILT 2026-11-30 — see "As built" at the end. Originally: PROPOSED, awaiting user approval (re-presented 2026-10-10 — the 2026-09-23 session
ended without an answer; every live claim below was re-measured on 2026-10-10). Builds the design in
`spec-dynamic-hot-keywords.md` (DESIGN ONLY since 2026-08-26). Part B (external trends) is
NOT built — there is no free trending API and a paid key is a user decision; its sentinel band
(998) stays reserved.

## Why this, why now

No Task line was active in the goods-management block. Re-verified live (read-only, browser UA)
on 2026-09-23 before choosing:

- `GET /srv/search/index` still serves ONE hot keyword and it is the default: id 6
  "Gift Pack Early Access" (upstream Feb-2018 seed). Every shopper sees it in the search box
  placeholder and as the only "Trending" chip (`Layout.tsx:347`, `Search.tsx:336` both render
  `slice(0, 10)` of the list). Searching it returns 24 hits, ALL from a `relaxed-query`
  strategy (fragrance oils) — a dead link dressed as a result page.
- **NEW 2026-10-10 — the demand pass has already misfired in prod.** `litemall_keyword` row 12
  `"shenzhen kagu technology co., ltd."` (band 999, added 2026-10-05 04:45 by the nightly
  refresh) is now the SECOND "Trending" chip on every storefront page. It is a raw CJ supplier
  legal name — the exact string the 2026-08-26 brand-facet fix removed from autocomplete — that
  somebody searched ≥ 3 times in a week. The existing zero-result guard let it through because
  the query is NOT zero-result: it returns 26 hits, all `relaxed-query` (bedspreads, intimate
  care — nothing to do with the words). "Not empty" is not "fits"; item 2's fit rule
  (`relaxed == false`) is precisely what would have refused it, and item 3's fit guard is what
  retires it. Until this ships, the row can be un-hotted admin-side (keyword panel) — no deploy.
- The other raised goods-management items are already closed in code: the sitemap now carries
  the active season page (`/page/5`, 1 entry live), and the "Support Pan European：" title
  prefix strip is in `CatalogHygieneService` / `SupplierTitle`.
- Live index = 9,497 docs, ALL in the two anchor roots (1036143: 6,693 + 1036495: 2,804) —
  narrowing holds; growth is DE acquisition landing inside the anchor.
- Wave-28 `/srv/goods/origin` STILL answers 404 live on 2026-10-10 ⇒ the 2026-09-20
  goods-management merge (F17 purchase-gated reviews + origin endpoint) is NOT deployed three
  weeks on; the 2026-10-03/04 deploy covered order/gateway-api/gateway-admin only. MAIN's
  single goods-management rebuild would carry that merge AND this work.

Dev: `litemall_keyword` holds the same 7 upstream seed rows (ids 1–7, add_time 2018-01-31),
sort_order mixed (100 / 5 / 1 / 8) — the seed is NOT distinguishable from admin curation by the
sort_order band. On-sale 9,642; `litemall_search_stat_daily` has 5 rows (no demand).

## What gets built (goods-management only; NO migration, NO litemall-db change, NO index field)

1. **`CatalogKeywordCandidateSource`** (`application/search`, new). Candidates from what we sell:
   - category names: L1 roots with on-sale goods (`CatalogGoodsCountService.countsByRoot()`) and
     their children with `countOnSaleInSubtree(child) > 0` — the sitemap's emptiness rule;
   - title n-grams: walk on-sale goods names (the sitemap's `querySelective(... "id","asc")`
     page walk, `isOnSale` filter), lowercase ASCII-letter tokens ≥ 3 chars, stop-worded
     (English function words + CJ noise: pcs, set, new, hot, support, pan, european, units …),
     unigram + bigram DOCUMENT frequency (titles, not occurrences); keep df ≥
     `catalog-min-title-frequency` (15), top `catalog-candidate-scan-limit` (150) by df,
     logged when the cap binds (the season scorer's discipline).
2. **`KeywordFitChecker`** (new, small): one `searchService.search(term, 1, 1, null, {})` per
   candidate → fit iff `relaxed == false` AND `total ≥ min-results` (12). A relaxed result set
   is NOT a fit (the season-discovery rule). OCS exception ⇒ UNKNOWN: neither promoted nor
   un-hotted — an outage must never wipe the hot set (fail-soft precedent).
2b. **`KeywordQualityFilter`** (new, pure, ~20 lines — added 2026-10-10 after the row-12
   finding): a lexical bar every NON-admin candidate (demand AND catalogue) must clear before
   the fit check spends an OCS call: ≤ 40 chars, ≤ 5 words, letters/digits/spaces/hyphens
   only (no `.,&()`), and no corporate-suffix token (`co`, `ltd`, `llc`, `inc`, `gmbh`,
   `corp`, `technology`-style legal-name tails are NOT banned — only the suffixes). Admin rows
   are never judged lexically (an admin may curate "Co. of Autumn" if they want). Rejections
   are counted in the summary (`rejectedQuality`). This is belt to the fit check's braces: a
   supplier name that happened to match a detail body exactly would pass fit but not this.
3. **`SearchTrendingService.refresh()` extended** (same name — the nightly pass and the admin
   endpoint already call it):
   - demand pass (existing) now ALSO fit-checks each candidate (spec: every source passes the
     same bar);
   - catalogue pass: fit-check candidates, score = index `total` (supply breadth, capped 500),
     dedupe by normalized text AND containment (a selected "garden tools" blocks "garden" and
     vice versa — first ranked wins), take `catalog-top` (8);
   - writes: new rows in sentinel band `CATALOG_SORT_ORDER = 1000` (admin 100 < demand 999 <
     catalogue 1000 — increasing band = decreasing trust, and sort semantics stay honest);
     an existing row with matching text is only marked hot, its band untouched;
   - decay is band-isolated: the catalogue pass un-hots only stale band-1000 rows, the demand
     pass only band-999 rows (pinned both directions);
   - **fit guard over the served set:** after both passes every hot row — ANY origin — is
     fit-checked; a thin one is un-hotted with a WARN log line and a `unhottedThin:[{id,
     keyword, total, relaxed}]` entry in the summary. UNKNOWN fit ⇒ untouched. This is what
     retires the 2018 seed without DB surgery: it is thin (relaxed-only), so the first refresh
     un-hots it. See Decision 1.
4. **Default keyword (Part C)** in `SearchKeywordService.index()`, read-time, no writes:
   served hot list sorted `sort_order asc, id asc` (admin → demand → catalogue, so the SPA's
   `slice(0,10)` takes curation first); `defaultKeyword` = the `is_default` row IF it is in the
   served hot set, else the first served hot row, else the `is_default` row as today (never
   null while the table has one). Response shape unchanged.
5. **Config** (`LitemallSearchStatsProperties`, yml placeholders, prod compose passthrough —
   the price-floor lesson): `catalog-enabled` (true), `catalog-top` (8),
   `catalog-min-title-frequency` (15), `catalog-candidate-scan-limit` (150), `min-results`
   (12); env `LITEMALL_SEARCHSTATS_CATALOG_*` / `LITEMALL_SEARCHSTATS_MIN_RESULTS`. The prod
   compose has NO passthrough for the existing five `LITEMALL_SEARCHSTATS_*` knobs either
   (Wave-22 said "env-backed" but never added them) — add all of them in the same block.
6. **Nightly**: unchanged wiring (`SearchStatRollupTask.runNightly` → `refresh()` at 04:45,
   after the 03:30 promote + reindex, so candidates run against a fresh index). Admin endpoint
   `POST /srv/private/admin/insight/search-stats/trending/refresh` keeps its path; its summary
   gains `catalog` + `unhottedThin`.
7. **Spec deviations, stated:** ranking uses index `total` rather than the spec's
   "in-stock × margin × listed_num" — search hits carry neither `listedNum` nor cost (verified
   live hit keys), and a per-candidate DB join is not worth a nightly pass; `listed_num` can
   be added later if the hit ever exposes it. Part B not built.

## Tests (baseline: module suite 632 run / 0 failures / 8 skipped)

- `CatalogKeywordCandidateSourceTest` (~8): tokenizer + stop words, bigram df counts titles,
  min-frequency, scan cap logged, category names only from populated roots/children, empty
  catalogue ⇒ empty, off-sale goods ignored.
- `KeywordFitCheckerTest` (~4): fit, thin total, relaxed ⇒ thin, exception ⇒ UNKNOWN.
- `KeywordQualityFilterTest` (~5): the live supplier string rejected, length/word caps, allowed
  hyphenated bigram, suffix tokens, admin rows exempt (asserted at the service seam).
- `SearchTrendingServiceTest` (+~7): catalogue rows land in band 1000; existing row keeps its
  band; decay isolation both directions; admin thin row un-hotted WITH reason; UNKNOWN leaves
  rows untouched; containment dedupe; thin demand candidate skipped. The existing "admin never
  unhotted" assertion is narrowed to "never unhotted by DECAY".
- `SearchKeywordServiceTest` (new, ~4): default = is_default when served; first served
  otherwise; ordering admin → demand → catalogue; fallback with no hot rows.

## Dev acceptance (real counts, then live)

OCS stack via `docker-compose/dc-local.sh`, goods-management alone on :8082 (JDK 21; reindex
dev if the ES index is empty), plus eureka + authserver + gateway-admin :18080 from MAIN's jars
for the admin JWT (the 2026-09-05 recipe). Through the gateway: fire the refresh → summary
lists catalogue candidates, fit results, seed row 6 in `unhottedThin`. On :8082
`GET /srv/search/index`: default ≠ "Gift Pack Early Access", hot list catalogue-derived; for
EVERY served keyword `GET /srv/search?q=` shows `total ≥ 12, relaxed:false` (asserted, not
assumed). Create an admin keyword "garden" via `/srv/private/admin/keyword/create` → refresh →
still hot and FIRST; create a hot admin keyword "zzqx" → refresh → un-hotted, reason in the
summary. Kill-switch false ⇒ nothing touched. Restore dev rows afterwards (delete created
rows; row 6 back to is_hot=1 via the admin update).

## Deploy (MAIN) + decisions

Deploy = goods-management container only; no migration, no reindex, no new env required.
First prod effect = the 04:45 nightly after deploy, or MAIN fires the admin refresh once.

- **Decision 1 (recommended as written):** the fit guard un-hots THIN hot rows of any origin,
  including the seed, with a reported reason. Alternative: keep admin rows untouchable and
  retire the 7 upstream seeds by a V65 data-only migration (litemall-db, floor bump, V65
  contested by i18n phase 2 / order F13). The recommendation needs no migration and keeps
  "every served keyword returns a real page" true for admin mistakes too.
- **Decision 2:** Part B stays unbuilt (paid key) — confirm.
- **Decision 3 (new 2026-10-10):** live row 12 (the supplier legal name) — recommend you un-hot
  it TODAY in the admin keyword panel (is_hot off; the refresh never re-hots a band-999 row
  that fails fit once this ships). I will not touch prod from a worktree.

## As built (2026-11-30)

Approved by the user 2026-11-29 with all decisions as recommended, plus one rider: the prod
`mem_limit` for goods-management goes 1536m → 2048m in the same commit (takes effect at the
recreate). Module suite **697 run / 0 failures / 8 skipped** (was 656; +41: candidate source 8,
fit checker 5, quality filter 4, keyword service 5, trending service 6 → 20 with one renamed).

Differences from the plan above, each forced by a measurement:

1. **Ranking is by supply counted in MySQL, not by the index's hit count.** A read-only
   rehearsal against production (titles from the public feed, 24,794 rows; 150 candidates run
   against `/srv/search`) showed every candidate "fits" and that a two-word query's total
   counts products holding the words apart: "garden bed" 2,039 hits vs 102 titles. So the
   index is the GATE only. A candidate carries `supply` (category on-sale count, or number of
   titles containing the term) and a kind (CATEGORY / PHRASE / WORD); category names and
   phrases rank before bare words, then by supply. No 500 cap.
2. **The scan budget is split**: half for word pairs, half for single words. One shared
   ranking spent all 150 on "wall", "box", "room".
3. **De-duplication is a shared word (plural-insensitive), not containment** — the rehearsal
   put "storage bag" + "storage box" and "christmas decoration" + "christmas decorations" in
   the same top 8.
4. **Category names fill at most half of the chips** — they repeat the navigation.
5. **Dead-index guard**: the refresh first asks the index for its document count; unreachable
   or empty (mid-rebuild) ⇒ nothing is touched and the summary says `indexAvailable:false`.
   Without it an empty index would un-hot every row as "thin".
6. **Extra knob** `catalog-stop-words` (env `LITEMALL_SEARCHSTATS_CATALOG_STOP_WORDS`), on top
   of a built-in list that now includes the marketplace noise CJ titles carry.
7. Summary keys: the existing demand keys are unchanged (the admin panel reads them); added
   `indexAvailable`, `skippedThin`, `rejectedQuality`, `catalog{enabled, candidates, fit, thin,
   unknown, top, added, markedHot, alreadyHot, unhotted}`, `unhottedThin[{id, keyword, total,
   relaxed}]`.

Rehearsal result with the final rule (title terms only — category names add up to four more):
`living room, christmas tree, wall art, storage cabinet, led lights, motion sensor, remote
control, throw pillow`.

**What was and was not proven on dev.** The local search ports (8534/8535/8536/9200) were held
by another project's containers, so the refresh was NOT run against a litemall index on dev.
Proven live on the built jar alone on :8082 (CJ credentials unset, search URLs pointed at a
dead port): context starts (30 s, Flyway validated 66), refresh endpoint 401 unauthenticated,
and the default-keyword rule on real rows — seed un-hotted + rows 5 and 2 hot ⇒ served order
`[5, 2]`, default "Sunglasses"; no hot rows ⇒ default falls back to the seed; rows restored.
The refresh passes are proven at the unit seam and by the production rehearsal above. First
full proof = the admin refresh (or the 04:45 nightly) on prod after deploy: expect row 6
"Gift Pack Early Access" under `unhottedThin` and about eight catalogue rows in band 1000.

**Raised, not built here (catalogue hygiene):** live titles carry marketplace boilerplate —
"cross border" (228 titles), "tiktok temu" (126), "amazon shipping" (124), "shipping
prohibited" (106), "factory supply" (116), "cifbuy" (469). Customer-visible on the PDP and in
the merchant feed; the title hygiene pass (`SupplierTitle`) is where it belongs.
