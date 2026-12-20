# Headless acceptance — checkout shipping line

Real-click run of the BUILT storefront bundle against a stub edge (no Java stack), in en, sv, da.
The stub's freight quote still sends the old service note ("CJ-fulfilled cart — freight templates
do not apply") to prove the page no longer prints it. Checks: one shipping line reading
"Standard shipping" with the server's amount, no breakdown row, the line takes the courier's name
and the new amount when a dearer courier is picked, and returns to standard when it is unpicked.

```bash
cd litemall-gateway-api/src/main/webapp && npm run -s webapp:prod          # → target/classes/static
cd ../../.. && node docs/headless/checkout-shipping-line/stub.js "$PWD/target/classes/static" 4312 &
cd .. && NODE_PATH=$PWD/node_modules node litemall-gateway-api/docs/headless/checkout-shipping-line/drive.js
```

Last run 2026-12-20: 21/21 assertions, 0 page errors.
