# Handoff — gateway-api: storefront copy for real CJ freight (landed cost step 1)

Written 2026-11-29 by the `order` worktree. The order half is built on `fix/order`
(`CjFreightQuoteService.chargedFreight`); it ships SWITCHED OFF, so nothing here is urgent
until the switch is turned on in prod. The copy below must be live BEFORE that.

## What the order service does when the switch is on

For a CJ basket (`LITEMALL_ORDER_CJ_REAL_FREIGHT_ENABLED=true`):

| Basket | Charged shipping |
|---|---|
| Below the free-shipping threshold | the larger of the flat fee and CJ's real price for the default courier |
| At or above the threshold | CJ's real price minus the cap (default: the flat fee), never below 0 |
| CJ gave no price (outage, no lane) | the flat rule, as today |

A courier upgrade still adds its `upgradeDelta` on top. Preview (`GET /srv/cart/checkout`),
`POST /srv/order/freight-quote` and submit all call the same implementation.

## Payload — nothing breaks, one new value

- `GET /srv/cart/checkout` → `freightPrice` already carries the charged amount. No shape change.
- `POST /srv/order/freight-quote` → `freightPrice` is the charged base (no courier pick).
  `source` gains the value **`CJ_REAL`** when CJ's price, not the flat rule, decided it.
  `breakdown` still lists the flat rule the figure started from, so a `SYSTEM_FLAT` /
  `FREE_MIN` breakdown amount can now be LOWER than `freightPrice`.
- `cj.options[].upgradeDelta` unchanged. Raw CJ prices are still never sent.

## What the storefront needs to change

1. **`Checkout.tsx` ~1126–1135 (summary rows).** The breakdown label falls through to the raw
   `source` string, and the "free over €X" hint shows whenever shipping is above 0. With
   `CJ_REAL`:
   - give `CJ_REAL` a label ("Shipping for this parcel" or similar), en/sv/da;
   - when `source === 'CJ_REAL'`, do not render breakdown amounts that disagree with
     `freightPrice`, and do not show the plain "free over" hint — a basket above the
     threshold can still pay shipping. Suggested wording there: "Free shipping covers
     standard parcels; larger or heavier items pay the difference".
2. **`modules/static/shippingTerms.ts`, `Delivery.tsx`, `faqData.ts` / `help.json`.** They
   state "flat €6.93, free from €76.21". New wording, en/sv/da together: "Shipping from
   €6.93. Larger or heavier items show their shipping cost at checkout. Orders from €76.21
   include standard shipping; for larger or heavier items you pay only the amount above it."
3. Any PDP / cart line that promises "free shipping" from the threshold alone needs the same
   qualifier.

## Not in this change

Products CJ cannot deliver to the customer's country still get the flat charge and still fail
at placement — that is the deliverability work (goods-management report + a checkout gate),
not this one.
