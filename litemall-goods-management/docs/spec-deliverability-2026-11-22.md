# Deliverability: which on-sale products CJ can deliver (2026-11-22)

Status: **BUILT on `fix/goods-management`, NOT merged, NOT deployed.** User-commissioned
2026-11-22 from the landed-cost plan (`litemall-order/docs/plan-landed-cost-2026-11-15.md`,
"stop selling what cannot be delivered"). Report for the user:
`doc/cj-deliverability-report-2026-11-22.pdf`.

## Why

The 2026-11-15 freight probe (`litemall-order/docs/findings-freight-probe-2026-11-15.md`) found
that CJ's product type decides whether a product can reach a customer. Every
`SUPPLIER_SHIPPED_PRODUCT` in the sample (131 of 131) had no courier from China; it ships from
the supplier's own warehouse on that country's domestic lanes only. US, GB and CA stock reaches
none of SE/DE/DK/FR, German stock reaches Germany only, Spanish stock reaches DE/DK/FR. The shop
parsed `productType` from CJ and discarded it.

## What is stored (V65, `litemall_cj_product`)

| Column | Meaning | Written by |
|---|---|---|
| `product_type` VARCHAR(63) NULL | CJ `productType`, upper-cased | detail enrichment; the nightly list upsert when CJ sends it |
| `packing_weight_g` INT NULL | CJ packing weight in grams, upper bound of a range | detail enrichment |

Both COALESCE on write: a pass that reads nothing never erases an earlier capture. NULL means
"not captured", never "ordinary" and never 0 g. Stock countries were already stored
(`warehouse_countries`, V61); `eu_stock_num IS NOT NULL` is the "an inventory reading happened"
marker.

## The rule (`domain/deliverability/DeliverabilityPolicy`, pure, no CJ call)

In order:

1. `delisted_strikes > 0` ⇒ `removed`.
2. No product type ⇒ `unknown`.
3. Type not in `supplier-shipped-types` ⇒ `deliverable` to every market.
4. Supplier-shipped: reach = union of the configured lanes of its stock countries, limited to
   the markets. None ⇒ `undeliverable`; all ⇒ `deliverable`; otherwise `restricted`.
   No stock country: `undeliverable` when an inventory reading happened, else `unknown`.

A stock country with no configured lane reaches nowhere (fail closed). `unknown` is never counted
as deliverable or as blocked.

Config (`litemall.cj.deliverability.*`, yml placeholders + prod compose passthroughs, recreate
only):

| Env | Default |
|---|---|
| `LITEMALL_CJ_DELIVERABILITY_MARKETS` | `SE,DE,DK,FR` |
| `LITEMALL_CJ_DELIVERABILITY_SUPPLIER_TYPES` (yml only) | `SUPPLIER_SHIPPED_PRODUCT` |
| `LITEMALL_CJ_DELIVERABILITY_SUPPLIER_LANES` | `DE=DE;ES=DE,DK,FR` |
| `LITEMALL_CJ_DELIVERABILITY_LANES_MEASURED_ON` | `2026-11-15` |

## Contract (existing `/srv/private/admin/insight` routing and role gate; errno envelope)

`GET /srv/private/admin/insight/deliverability?status=&page=&limit=`

- `status` = `deliverable | restricted | undeliverable | removed | unknown`; omitted = every
  problem status (undeliverable, removed, restricted). Unknown value ⇒ errno 402.
- `limit` default 50, max 200. List order: undeliverable, removed, restricted, then dearest first.
- Response: `{markets[], supplierLanes{origin:[dest]}, lanesMeasuredOn, basis, totals{onSale,
  classified, coveragePct (null when nothing is on sale), deliverable, restricted, undeliverable,
  removed, unknown}, blockedByOrigin[{origin, count}], list[{goodsId, name, picUrl, retailPrice,
  productType, warehouseCountries[], packingWeightG, enrichedTime ("yyyy-MM-dd HH:mm" string),
  status, deliverableTo[], notDeliverableTo[], reason, remedy}], total, page, limit, pages}`.
- Classified rows are cached 60 s.

`POST /srv/private/admin/insight/deliverability/propose-retire` body
`{statuses?[], goodsIds?[], dryRun?}`

- `dryRun` defaults to TRUE (anything but an explicit `false`): counts only.
- `statuses` default `undeliverable` + `removed`; `restricted` only when asked; `deliverable` or
  `unknown` ⇒ errno 402.
- Files `proposed` rows in `litemall_retire_candidate` (score 1000, reason
  `Cannot be delivered: …`). Nothing goes off sale here: approval happens in the existing
  retirement list, the executor flips, the flip is reversible. A goods whose latest candidate row
  is `approved` or `dismissed` is skipped.
- Response: `{dryRun, statuses[], matched, proposed, alreadyDecided, byStatus{}}`.

## Admin UI

`/admin/goods/deliverability` (`Insight/DeliverabilityPanel.tsx`): totals with coverage, blocked
count by stock country, status tabs, paged table, and "Propose for retirement…" (dry run →
confirm → link to Retirement). A failed load shows an error and no totals.

## Proof

- litemall-db **27 run / 0 failures** (V65 on real MySQL; `CjDeliverabilityMapperTest` 3).
- goods-management **656 run / 0 failures / 8 skipped** (was 632): `DeliverabilityPolicyTest` 11,
  `DeliverabilityServiceTest` 10, `CjEnrichmentDeliverabilityCaptureTest` 3.
- gateway-admin jest **20 suites / 220 tests** (was 19 / 213), tsc 0 errors in `app/`.
- Dev boot of the jar alone on :8082, CJ credentials unset: V65 applied (dev now at v65),
  Started, endpoint answers 401 without an admin identity like its sibling `/eu-sourcing`.
- NOT proven: the endpoint with a signed-in admin through :18080, and any non-`unknown` row on a
  live stack. Dev has 0 captured product types (9,642 on sale, all `unknown`).

## Limits

- Inference from type + stock country against lanes measured once, to four countries, on 223
  products. No courier quote per product.
- `warehouse_countries` lists countries where CJ names a warehouse, including an empty one.
- Coverage starts at zero at deploy. Enrichment does 200 a night, on-sale first; about 19,500 on
  sale ⇒ roughly 14 weeks, unless CJ's list response carries `productType` (captured when it
  does; whether it does is unverified) or `LITEMALL_CJ_ENRICH_BATCH_SIZE` is raised.
- The retirement list shows 500 rows at a time.
- Checkout is unchanged: a customer can still order a blocked product until it is off sale or
  the order service refuses it (order plan Part B, undecided).

## Raised

- **order:** per-origin quote + placement (Wave 28 order half) is what makes `restricted`
  products sellable; a checkout refusal for no-lane baskets is plan Part B.
- **gateway-api:** the "in EU stock" badge on a `restricted` product is wrong outside the
  countries it reaches.
