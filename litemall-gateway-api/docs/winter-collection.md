# Winter collection: page text and term list (draft, 2026-12-09)

Status: draft. Nothing here is applied on production. The page is created by an administrator;
the terms are applied with `docker-compose/season-tune.sh` on the VPS.

## 1. Why this is needed

With `LITEMALL_SEASONS_AUTO_SWITCH=true` the storefront serves the active season page whose rail
names the season the calendar is in (spec-seasonal-candidacy.md §18). From 1 December to
28 February that season is `winter`. Production has one season page, id 5 "Autumns Deal", with
an `autumn` rail. With the switch on and no winter page, the season link and the home season rail
disappear. So the winter page must be active before the switch is turned on.

## 2. Page (admin > Pages)

1. Clone page 5 ("Autumns Deal"). The copy is a draft named "Copy of Autumns Deal".
2. Name: **Winter Deals**. Category stays `season`.
3. First text block:

   > Winter at Trovemo. Short days, long evenings and a home that should feel warm when you come
   > in. A short, picked list: lights for the window and the tree, heated throws and fleece for
   > the sofa, scarves and gloves for the walk, and the small things that make December look
   > like December.

4. Product rail: mode **Season**, season **winter**. If the rail has a title that names autumn, change it.
5. Last text block (page 5 has the placeholder "This the Autumn Deal content."; replace it):

   > Stock and prices are checked every night, so this list changes through the season. Delivery
   > times are shown on each product page. Order Christmas items early: most of our products are
   > shipped from outside the EU and can take two to three weeks.

6. Activate the copy. Page 5 can stay active: with the switch on it is served again from
   1 September; with the switch off the page activated last is served, which is now Winter.

Note on step 6: activating the Winter page changes the storefront at once even with the switch
off, because the old rule serves the page activated last.

## 3. Winter terms

File: `docker-compose/season-terms-winter-2026-12.json`.

Measured on 2026-12-09 against the live search (`/srv/search?q=<term>&limit=40`, first page of
hits, term in the title at a word boundary; no result set was relaxed):

| Term | Hits | In title (first page) | Decision |
|---|---|---|---|
| winter | 1,006 | 16/20 | keep |
| christmas | 466 | 20/20 | keep |
| xmas | 8 | 6/8 | keep |
| advent | 466 | 18/20 | keep |
| snow | 83 | 16/20 | keep |
| thermal | 70 | 18/20 | keep |
| fleece | 918 | 17/20 | keep |
| fairy lights | 12 | 5/12 | keep |
| gift | 310 | 20/20 | drop: matches wine decanters, bracelets, coin boxes |
| festive | 652 | 8/20 | drop: matches Halloween masks |
| decoration | 834 | 17/20 | drop: source of the fish-tank light and the blackboard strip |
| heater | 1,301 | 1/20 | drop: one title in twenty, uses up the 200-hit scan |
| snowman | 26 | 20/20 | add |
| snowflake | 26 | 20/20 | add |
| santa | 55 | 19/20 | add |
| reindeer | 22 | 19/20 | add |
| wreath | 492 | 16/20 | add |
| garland | 32 | 19/20 | add |
| christmas tree | 123 | 19/20 | add |
| string lights | 135 | 12/20 | add |
| heated | 326 | 17/20 | add (heated throws, heated vests) |
| electric blanket | 21 | 10/20 | add |
| blanket | 222 | 19/20 | add |
| scarf | 64 | 20/20 | add |
| gloves | 76 | 20/20 | add (includes motorcycle gloves) |

Looked at and left out: `ornament` (184 hits, mostly vases and resin figures), `candle` (birthday
candles), `draft` (1 title in 20), `new year` (3 in 19), `beanie` (10 in 20, baby hats),
`hot water bottle` (9 hits, one is a coffee pot).

Exclusions: `-halloween`, `-summer`, `-cooling`, `-sun-protection`, `-beach`.

Limits: the counts are from the first page of each search, not the whole result set. `winter`
and `fleece` bring in men's clothing ("Autumn And Winter … Cargo Pants"); that is on-season but
it is clothing, not home. If the page should stay home-only, set the rule's category list to
the two home roots instead of removing the terms.

## 4. Apply (on the VPS, from `/opt/litemall/docker-compose`)

```
./season-tune.sh rules                                    # backup of all rules
./season-tune.sh terms winter season-terms-winter-2026-12.json
./season-tune.sh run                                      # scorer; prints the per-season summary
```

Then read the 24 winter products (`/srv/search?seasons=winter`) before activating the page.
`./season-tune.sh restore winter <backup>` puts the old terms back. The index field changes at
the next reindex (nightly), so the rail follows a day later unless a reindex is run.
