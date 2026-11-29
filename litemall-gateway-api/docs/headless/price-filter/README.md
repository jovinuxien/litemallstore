# Headless acceptance — search price filter in the display currency

Real-click run of the BUILT storefront bundle against a stub edge (no Java stack). Spec:
`../../spec-display-currency.md` §4a. Last run 2026-11-29: 26/26 assertions, 0 page errors.

```bash
cd litemall-gateway-api/src/main/webapp && npm run -s webapp:prod          # → target/classes/static
cd ../../.. && node docs/headless/price-filter/stub.js "$PWD/target/classes/static" 4313 &
NODE_PATH=$PWD/../node_modules node docs/headless/price-filter/drive.js
```

The stub's `/srv/search` filters seven canned products by the euro `price=min,max` param. Their
prices sit on the krona rounding edges at SEK 11.0125 (9.03 € reads 99 kr, 9.04 € reads 100 kr,
27.28 € reads 300 kr, 27.29 € reads 301 kr), so a bound that is one cent off shows up as a wrong
card on the page.

Gotchas met: the page also fires facet-probe searches with no `price` param, so read the last
logged search that carries one; the router writes the URL on a short delay, so wait for it; fill
React inputs through the native value setter; one browser context per case.
