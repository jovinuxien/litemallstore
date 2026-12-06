# Handoff — gateway-api: CJ ship-from country and "cannot deliver" (2026-12-06)

Order-side change on `fix/order`. Everything below is ADDITIVE; a storefront that ignores
it behaves exactly as today. Supersedes the Germany-or-China rule in
`litemall-gateway-api/docs/spec-wave28-eu-origin-freight.md` §3.2: the origin is now any CJ
warehouse country, chosen per basket by the order service.

## What the order service now does

Two switches, both OFF at first deploy (off = today's behaviour, China only, nothing refused):

| Env | Default | On means |
|---|---|---|
| `LITEMALL_ORDER_CJ_MULTI_ORIGIN_ENABLED` | false | each CJ basket ships from the first warehouse country that holds every line and has a courier to the address; order tried: `LITEMALL_ORDER_CJ_ORIGIN_PRIORITY` (default `DE,CN`), then any other stocked country |
| `LITEMALL_ORDER_CJ_REFUSE_UNDELIVERABLE` | false | a basket CJ positively cannot deliver is refused at submit (422) |

A CJ order has ONE origin. The courier list, the upgrade deltas and the charged freight all
come from the chosen origin, so nothing else changes shape.

## New fields

`POST /srv/order/freight-quote` response and `GET /srv/cart/checkout` response, CJ baskets
with a destination country only:

- `cjDeliverable` — `true`: a courier exists. `false`: CJ answered every question and no
  warehouse holding these goods has a courier to that country. ABSENT: not known (CJ outage,
  stock location unknown, not a CJ basket, no country yet). Absent is not false.
- `cjOrigin` — ISO country code the basket ships from (`"DE"`, `"CN"`, `"ES"` …), present
  only when `cjDeliverable` is true.

On freight-quote, `cjNote` reads "We can't deliver these items to this country yet" when
`cjDeliverable` is false.

## What the storefront should do

1. `cjDeliverable === false`: say so in the delivery step before the customer pays, and
   disable "Place order". Wording is the storefront's (en/sv/da); the facts are "these items
   cannot be delivered to <country> yet — remove them or choose another address".
2. `cjOrigin` present: it is the truth for THIS basket and address. Prefer it over the
   per-product note from `GET /srv/goods/origin` in the checkout — that note says where a
   product has stock, not where this order ships from (German stock ships within Germany
   only; a Swedish order of the same product ships from China or not at all).
3. Submit refusals arrive as the usual non-2xx operation result with `message`; show it
   verbatim. The three wordings:
   - "We can't deliver <item> to <Country> yet. Please remove it or choose another delivery address."
   - "We can't deliver these items to <Country> yet: <item>, <item>. Please remove them or choose another delivery address."
   - "These items ship from different warehouses and can't be sent to <Country> in one order — please order them separately."

## Not provided

No per-line deliverability on the preview (only the refusal message names lines). No split
shipments: a basket whose lines share no deliverable origin is refused, not split.
