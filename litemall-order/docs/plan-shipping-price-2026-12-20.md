# Plan — a lower shipping price where the parcel allows it (2026-12-20)

Written by the `order` worktree at the user's request. Status: PLAN, waiting for approval.
Nothing in it has been built or switched on.

## The question

The checkout shows standard shipping at 52 kr and "free shipping on orders over 570 kr" to a
Danish customer. These are the flat fee (€6.93) and the free-shipping minimum (€76.21) from
system settings, shown in kroner. The user asks how to bring the price down.

## What we already know

CJ's real shipping price was measured on 2026-11-15
(`findings-freight-probe-2026-11-15.md`: 66 China-shipped products to SE, DE, DK and FR,
264 priced rows, default courier, converted at 0.866).

| Parcel weight | Rows | Median CJ price | 90th percentile | Dearer than €6.93 |
|---|---:|---:|---:|---:|
| up to 250 g | 76 | €4.92 | €6.55 | 7% |
| 250 g – 1 kg | 112 | €9.26 | €16.12 | 87% |
| 1 – 3 kg | 40 | €22.00 | €44.38 | 100% |
| 3 – 10 kg | 32 | €64.49 | €124.93 | 100% |
| over 10 kg | 4 | €158.78 | €212.47 | 100% |

- The four countries cost about the same (median €8.32 SE, €8.84 DE, €9.16 FR, €10.34 DK).
- The flat fee covers the parcel only under 250 g. Above 1 kg it never does.
- Products priced above the free-shipping minimum cost a median of €70 or more to ship, and
  they ship free today. The worst sampled cases lose €65–79 per order.
- Sold alone, 26 of 66 deliverable products lose money to Sweden.

So one lower flat fee for everything is not affordable. A lower price is affordable for light
parcels, and only if heavy parcels stop being subsidised.

## Proposal

Charge what the parcel costs, with a low minimum, and say so plainly.

| Setting | Today | Proposed |
|---|---|---|
| Base fee (`litemall_express_freight_value`) | €6.93 (52 kr) | **€3.99** (about 30 kr) |
| Real CJ freight (`LITEMALL_ORDER_CJ_REAL_FREIGHT_ENABLED`) | off | **on** |
| Free-shipping minimum (`litemall_express_freight_min`) | €76.21 (570 kr) | **€40.00** (about 300 kr) |
| Free-shipping cap (`LITEMALL_ORDER_CJ_FREE_SHIPPING_CAP`) | not set (= base fee) | **€6.93** |

How it works for the customer (the rule is already deployed, switched off):

- Basket under €40: shipping = the larger of €3.99 and CJ's price for the standard courier.
- Basket of €40 or more: the store pays up to €6.93 of CJ's price; the customer pays the rest.
- A dearer courier adds its difference on top, as today.

What the customer would see, from the probe figures:

| Parcel | Today | Proposed, basket under €40 | Proposed, basket €40 or more |
|---|---|---|---|
| up to 250 g (median €4.92) | 52 kr | about 37 kr | free |
| 250 g – 1 kg (median €9.26) | 52 kr | about 69 kr | about 17 kr |
| 1 – 3 kg (median €22.00) | 52 kr | about 164 kr | about 112 kr |

What it costs the store:

- Under €40 the store pays nothing towards shipping. Today it pays the shortfall on every
  parcel above 250 g.
- From €40 it pays at most €6.93 per order. A €40 basket in a segment priced at cost × 2.5
  carries about €24 gross before VAT and card fees. In a segment still priced at cost × 1.25
  it carries about €8, so there the €6.93 takes most of it. If that is too much, the cap can
  be set lower or the minimum higher; both are settings.

## Work

### 1. One code change in the order service (small)

When CJ gives no price (outage, product with no lane), the charge falls back to the base
fee. Today that is €6.93; with a €3.99 base an outage would undercharge every heavy parcel.
Add a fallback fee, `litemall.order.cj.freight-fallback-fee` (env
`LITEMALL_ORDER_CJ_FREIGHT_FALLBACK_FEE`, yml placeholder and prod compose passthrough,
blank = the base fee = today's behaviour), used only when the switch is on and CJ gave no
price. Proposed prod value: 6.93. Tests at the `chargedFreight` seam. No migration.

### 2. Storefront wording (gateway-api worktree)

Already specified in `handoff-gateway-api-real-freight.md`. The checkout summary part is
smaller since 2026-12-20: the breakdown rows are gone. What remains:

- The row "Free shipping — on orders over X" becomes "Free standard shipping from X; larger
  or heavier parcels pay the difference" (en, sv, da).
- The delivery page, the shipping terms and the help answers stop saying "flat €6.93, free
  from €76.21" and say "shipping from 30 kr, shown at checkout for your parcel".
- The amounts in that wording should come from the freight quote (`freeShippingThreshold`),
  not be typed into the text, so a later change of settings needs no new build.

### 3. Switch-on (production, on the user's word, in this order)

1. Deploy the order jar with the fallback fee (order container only).
2. Deploy the storefront wording.
3. Recommended first: `LITEMALL_ORDER_CJ_MULTI_ORIGIN_ENABLED=true`, so German customers
   are quoted from German stock where it exists.
4. In one step: the two system settings, the real-freight switch, the cap and the fallback
   fee; recreate the order container (settings are read at boot).
5. Check in the live checkout, without buying: a light product and a heavy one, to Denmark
   and to Sweden, basket under and over €40. The order log line
   `CJ freight for user N to CC: flat …, CJ default …, charged …` shows each figure.

Rollback: switch off, settings back to 6.93 and 76.21, recreate. No data is changed.

## What this does not fix

- Products CJ cannot deliver to the customer's country still take the flat charge and fail
  after payment until `LITEMALL_ORDER_CJ_REFUSE_UNDELIVERABLE` is on (built, off).
- Heavy products will show a high shipping price and will sell less. They lose money today.
  The lasting answer is in the catalogue: price shipping into heavy products or stop selling
  them (landed-cost plan step 2, goods-management).
- The quote is cached 15 minutes; if it expires between the page and the order, the total
  can differ from the page.
- The probe sampled 66 deliverable products, weighted towards expensive ones. The table is
  a guide, not a catalogue-wide figure. The first days of the log line are the real check.
- Each uncached basket costs one CJ freight call (up to three with multi-origin on). The
  cost in CJ API points has not been measured.

## Decisions for the user

1. The four numbers: base €3.99, minimum €40, cap €6.93, fallback €6.93 — or others.
2. Whether multi-origin is switched on at the same time (recommended) or separately.
3. Whether to build the fallback fee (recommended) or accept the lower charge during a CJ
   outage.

## Proof when built

- Order suite with real "Tests run:" counts (baseline 525 / 0), new tests for the fallback.
- Dev boot of the jar alone with CJ credentials unset: boot line shows the fallback fee.
- Storefront: jest, type check, translation check, headless run of the built checkout in
  en/sv/da.
- Production: the checkout check in step 5 and the log lines.
