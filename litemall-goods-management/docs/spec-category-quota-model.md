# Category quota model

Status: Stage 0 (measurement) done 2026-12-06; Stage 1 (the model) built on `fix/goods-management`,
merged to master `5bdc01d0b` the same day (deploy bundle prepared, not shipped). Stage 2 (the
performance report, §3.5) built 2026-12-06 on the branch, not merged. Stages 3–4 not started.

## 1. What the user asked for (2026-12-02 … 2026-12-06)

Hold **20,000 items on sale**, split by share:

| Segment | Share | Target | What it covers |
|---|---:|---:|---|
| `men` | 20% | 4,000 | everything for men: the Men's Clothing tree, Men's Shoes, men's bags (not "Girls Bags"), Men's Watches, men's cuff links and fine jewellery, men's swimwear |
| `boys` | 20% | 4,000 | Boys Clothing, Boys Shoes, Boys Bags, the children's leaves that are not gendered (Children's Shoes, School Bags, Kids Wallets, Children's Watches, Children's Swimwear) and Toys & Hobbies; a title that says "girl" without "boy" is kept out |
| `pet` | 20% | 4,000 | Pet Supplies |
| `home-garden` | 15% | 3,000 | Home, Garden & Furniture |
| `home-improvement` | 15% | 3,000 | Home Improvement |
| (reserve) | 10% | 2,000 | not assigned; any segment may borrow it |

Decisions taken by the user:

1. Shares are **targets**, not hard limits. The cap of 20,000 is the only hard number. A segment
   is "on target" within ±10%. A segment that cannot fill lends its room.
2. The unassigned 10% is a shared reserve, not a sixth category.
3. Supplier origin is a **ranking, never an exclusion**: Europe first, China in the middle, stock
   that sits only elsewhere (USA, Canada, Britain …) last until a delivery lane from there to the
   countries we sell to has been measured.
4. Margin **2.5** for men's, boys' and pet. The two home segments keep their existing per-category
   override (2.5 on prod).
5. The two home categories are cut to 3,000 each in one step.
6. Unisex sports shoes and sportswear are not men's.

This reverses two Wave-26 decisions (one anchor; apparel rejected). The user knows.

## 2. Stage 0 — what was measured (2026-12-06)

Prod database (`docker-compose/quota-baseline.sh`, read-only):

| Segment | On sale | Mirrored | Mirrored at €5+ (1.25 price) | In €25–80 at margin 2.5 |
|---|---:|---:|---:|---:|
| men (wide) | 0 | 10,314 | 7,929 | 2,996 |
| boys + unisex children's (toys not counted in this run) | 0 | 830 | 484 | 120 |
| pet | 0 | 7,781 | 4,528 | 1,151 |
| home-garden | 17,839 | 23,882 | 19,488 | 4,929 |
| home-improvement | 7,956 | 9,364 | 8,914 | 3,083 |

CJ supply (`cj-eu-warehouse-probe.sh`; raw rows in `data-quota-probe-*-2026-12-06.csv`):

| Leaves | CJ lists | Cost ≥ $4.62 (a €5 price at 1.25) | Germany | USA | Canada |
|---|---:|---:|---:|---:|---:|
| Men's Clothing (42) | 126,128 | 91,103 | 4 | 2,516 | 0 |
| Pet Supplies (68) | 36,275 | 15,875 | 171 | 4,497 | 202 |
| Boys' clothing, shoes, school bags, wallets (10) | 7,148 | 3,801 | 0 | 7 | 0 |
| Toys & Hobbies (5) | 32,546 | 14,222 | 44 | 2,573 | 0 |

Findings that shaped the build:

- Every target is reachable, almost entirely from China-shipped stock. European stock is close to
  nil in the three new segments.
- Boys' alone cannot reach 4,000; with toys it can.
- A segment is not a category: men's spans three top-level trees, boys' is a sub-group of one.
- `litemall_product_metric_daily` shows 0 views and 0 sales for every segment over 90 days.
  Whether views reach that table at all is **unchecked** — Stage 2 must check before using it.
- 537,855 undecided retirement proposals had piled up: the single-target governor filed about the
  whole overage every night.
- Product type and stock country are known for about one good in five.
- `LITEMALL_CATALOG_TARGET` had **no passthrough** in the prod compose file.

⚠ **The probe exhausted the CJ account's daily API points** (about 86,000; one `/product/list`
call costs 50). About 940 calls were made. Any further probe must be budgeted as calls × 50 and
kept to the leaves needed. The third pass (shoes, bags, watches, sports) stopped at 15 of 105
leaves; the October probe already covers Bags & Shoes.

## 3. Stage 1 — as built

No CJ call anywhere. Everything is **off** until `LITEMALL_QUOTA_ENABLED=true`.

### 3.1 Data (V66)

- `litemall_catalog_quota` — one row per segment: `seg_key`, `name`, `share_pct`, `margin`
  (NULL = the category override / global margin applies), `category_ids` (nodes of **any level**;
  a node brings its subtree), `exclude_category_ids`, `exclude_title_terms`, `keep_title_terms`,
  `enabled`. Seeded with the five segments; category ids are looked up **by name**, so the script
  is right on every database and yields empty lists on an empty one.
- `litemall_quota_fill` — one row per good a fill put on sale, per batch. A revert is driven by
  these rows.

### 3.2 Rules

- **Targets** — `target = cap × share`, rounded down. On target inside ±`quota-band`.
- **Room** — without borrowing, up to the segment's own target; with borrowing, anything free under
  the cap. Never more than the free places under the cap.
- **Over the cap** — the excess comes first from on-sale goods that belong to no segment, then from
  segments above their own target, in proportion to how far above; never below a target. At or
  under the cap nothing is proposed.
- **Ranking** (one order; a fill takes the best, a trim removes the worst):
  1. sellable at all (deliverable or not yet classified → restricted → undeliverable → removed);
  2. origin: Europe-stocked → China or not yet known → stock only elsewhere;
  3. type known to be deliverable before unclassified;
  4. retail inside the preferred band (€25–80);
  5. CJ listed count, stock depth, id.
- **A fill never puts on sale** a good that: left the CJ mirror; was retired by a decision other
  than narrowing or a quota trim; has a title the segment excludes; has no cost; has no stock;
  is undeliverable, restricted or removed; would price below the floor or above the ceiling; or
  whose **stored** retail is not yet cost × the segment margin (it waits for the nightly reprice,
  so nothing is sold at the old price). Each is counted in the response under its reason.
- **New goods** (promote insert branch): on sale only if the category belongs to a segment, the
  title is allowed, the segment is below the top of its band and the store is under its cap.
  This replaces `LITEMALL_GOODS_ANCHOR_CATEGORY_IDS` while the model is on. Existing goods are
  never touched by it.
- **Margin**: a segment's margin wins over the per-L1 override for its categories, at both pricing
  seams (CJ leaf and local category). It lands at the next nightly catalogue run.
- **Governor**: with the model on, the single-target top-up is not used; proposals follow the plan
  above, and undecided proposals older than `quota-proposal-stale-days` (14) are soft-deleted.

### 3.3 Admin endpoints — CONTRACT for gateway-admin

Base `/srv/private/admin/insight/quota` (existing routing and auth). Errno envelope; refusals are
errno 402 with the reason in the message. Fill and trim are **dry runs unless `dryRun:false`**.

- `GET /` → `{enabled, active, cap, band, onSale, headroom, overCap, sharePctAssigned, reservePct,
  unassignedOnSale, unassignedMirrored, reindex, segments:[{key, name, enabled, sharePct, margin,
  effectiveMargin, categoryIds, excludeCategoryIds, categoryCount, excludeTitleTerms,
  keepTitleTerms, mirrored, onSale, target, low, high, status: under|on_target|over, excess, trim,
  room, roomWithBorrowing}]}`. `target … roomWithBorrowing` are absent on a disabled segment.
- `PUT /{key}` body, all optional: `{name, sharePct, margin, categoryIds[], excludeCategoryIds[],
  excludeTitleTerms[], keepTitleTerms[], enabled}` → the status payload (+ `note` when the margin
  changed). Refused when: shares of enabled segments would pass 100%; margin outside 1.05–3.0;
  a category id does not exist; a term is blank or longer than 31 characters. A margin cannot be
  cleared back to NULL through this call.
- `POST /{key}/fill` body `{limit?, borrow?, dryRun?}` → `{segment, dryRun, borrow, target,
  onSaleBefore, room, requested, offSaleScanned, truncated, eligible, leftOut:{reason: count},
  chosen, chosenByOrigin:{europe, chinaOrNotKnown, elsewhereOnly}, chosenInPreferredBand,
  sample[]}` and, on a real run, `{batchId, putOnSale, reindex}`. One call puts at most
  `quota-fill-max` (5,000) goods on sale. The search index is rebuilt in the background;
  `GET /` → `reindex` says when it finished.
- `GET /fills` → `{list:[{batchId, segKey, goods, reverted, addTime}]}`.
- `POST /fills/revert` body `{batchId}` → `{batchId, goods, takenOffSale, reindex}`.
- `POST /{key}/trim` body `{keep?, executeOn?, dryRun?}`; `key` may be `unassigned`. `keep`
  defaults to the segment's target (0 for `unassigned`), `executeOn` to today →
  `{segment, dryRun, onSale, keep, toStage, executeOn, keptByOrigin, stagedByOrigin,
  keptInPreferredBand}` and, on a real run, `{submitted, note}`. The goods are staged as approved
  retirements; the existing executor takes them off sale (02:00, or `POST /insight/retire/run`).
- `POST /reindex` → `{reindex}`.

### 3.5 Stage 2 — performance per segment and period (CONTRACT for gateway-admin)

`GET /srv/private/admin/insight/quota/performance?from=&to=&bucket=week|month` — dates
`yyyy-MM-dd`, both inclusive. Defaults: `to` = today, `bucket` = week, `from` = 12 periods back.
A week starts on Monday; a period is named by its first day; the first and last may be partial.
Refused (errno 402): unknown bucket, `from` after `to`, a range over 800 days. Works with the
model switched off. Read-only, no new table, no nightly job, no CJ call.

```
{from, to, bucket, periods:["2026-11-30", …],
 segments:[{key, name, sharePct,
            totals:{views, signedInViews, addToCart, units, revenue, grossProfit, costedUnits},
            bestPeriod,                       // period with the most units; null if nothing sold
            periods:[{start, views, signedInViews, addToCart, units, revenue, grossProfit, costedUnits}]}],
 rankedByUnits:["men", …],                    // segments that sold something, most units first
 notes:[…]}
```
The last entry of `segments` has key `unassigned`: products outside every segment.

What each number is:

- `units`, `revenue` — order lines of orders that are paid (status 201, 202, 301, 401, 402), not
  refunded and not deleted, on the day of payment. Revenue = unit price × quantity: no freight,
  before order-level discounts. A paid test order counts until an admin deletes it.
- `grossProfit` — revenue minus the cost stored **today**, over sold units whose cost is captured;
  `costedUnits` says how many. `null` when none (unknown, not zero).
- `views`, `addToCart` — the first-party event log: only visitors who accepted tracking.
- `signedInViews` — product pages opened while signed in (the footprint list). It overlaps with
  `views`; the two are never added.
- A product counts for the segment its category belongs to **today**; the title rule is not applied.

Why the Stage 0 baseline showed 0 views everywhere: `litemall_product_metric_daily.views` counts
signed-in footprints only, and almost nobody browses signed in. The report therefore reads the
event log as well. Both sources stay small until traffic and consent grow — the report is
directional, as Wave 26 already said of all own analytics below about 100 conversions.

Tests: goods-management 784 run / 0 failures / 8 skipped. Dev: the three queries run against the
dev database and return rows; jar booted alone, endpoint 401 without a login. Not seen: the
response with a signed-in admin; prod data.

### 3.4 Knobs (yml placeholders + prod compose passthroughs)

| Env | Default | Meaning |
|---|---|---|
| `LITEMALL_QUOTA_ENABLED` | `false` | master switch |
| `LITEMALL_CATALOG_TARGET` | `12000` | the cap (set 20000) |
| `LITEMALL_QUOTA_BAND` | `0.10` | tolerance around a target |
| `LITEMALL_QUOTA_PREFERRED_PRICE_MIN` / `_MAX` | `25` / `80` | band the ranking prefers (no compose passthrough) |
| `LITEMALL_QUOTA_FILL_MAX` | `5000` | most goods one fill call puts on sale |
| `LITEMALL_QUOTA_PROPOSAL_STALE_DAYS` | `14` | undecided proposals older than this are cleared (no compose passthrough) |

## 4. Rollout (MAIN / user, after merge — not done)

1. Deploy goods-management (V66 applies at boot; model still off). Check the seeded rows:
   `GET /insight/quota` — every segment must show a non-zero `categoryCount` and `mirrored`.
2. `.env.prod`: `LITEMALL_CATALOG_TARGET=20000`, `LITEMALL_QUOTA_ENABLED=true`; recreate.
3. Wait for one nightly catalogue run: men's, boys' and pet reprice to 2.5.
4. Dry-run, then run, the two home trims (`POST /home-garden/trim`, `/home-improvement/trim`),
   then `POST /insight/retire/run`. Expect about 19,800 goods off sale.
5. Dry-run each fill and read `leftOut`; then fill men, boys, pet (one call each, ≤ 5,000).
6. Check the storefront navigation, the search index count, sitemap and feed.

Reversal: `POST /fills/revert` per batch; trimmed goods come back through a fill;
`LITEMALL_QUOTA_ENABLED=false` + recreate returns pricing and the new-arrival rule to the previous
behaviour (goods already on sale stay on sale).

## 5. Not built

- Fill and trim ranking does not use sales or views yet (the report of §3.5 only shows them).
- **Stage 3** — sourcing targets for the new segments (they are fetched weekly, about 25 products
  a leaf, no country filter). Must be sized against the daily CJ points.
- **gateway-admin** — a quota panel over §3.3. RAISED.
- Fill is admin-invoked; there is no automatic nightly fill.
- Boys'/girls' separation is by category and title words; a girls' item with a neutral title in a
  children's leaf gets through.
- Segment membership of a category is first-match in display order; overlapping segments are not
  refused at edit time.
