// Headless real-click acceptance for the search price filter in the visitor's currency
// (litemall-gateway-api/docs/spec-display-currency.md §4a). Runs the BUILT bundle against stub.js.
const puppeteer = require('puppeteer-core');
const BASE = process.env.BASE || 'http://localhost:4313';
const CHROME = '/usr/bin/google-chrome';
const results = [];
const assert = (name, cond, msg = '') => { results.push({ name, ok: !!cond }); console.log(cond ? '  ✓' : '  ✗', name, cond ? '' : '— ' + msg); };
const sleep = ms => new Promise(r => setTimeout(r, ms));
const post = (p, body) => fetch(BASE + p, { method: 'POST', body: JSON.stringify(body), headers: { 'content-type': 'application/json' } });
const getLog = () => fetch(BASE + '/__log').then(r => r.json());

const RATES = { SEK: 11.0125, DKK: 7.4641, NOK: 11.718, GBP: 0.8785 };
const answer = (country, suggested) => ({ country, suggested, enabled: ['EUR', 'SEK', 'DKK', 'NOK', 'GBP'], rates: RATES, asOf: '2026-11-13' });

// innerText with every whitespace run (incl. NBSP / narrow NBSP) folded to one space.
const text = page => page.evaluate(() => document.body.innerText.replace(/\s+/g, ' '));
const waitFor = async (fn, timeout = 8000) => { const t0 = Date.now(); for (;;) { const v = await fn(); if (v) return v; if (Date.now() - t0 > timeout) return v; await sleep(150); } };
// React controlled inputs ignore a plain `.value =`; go through the native setter.
const fill = (page, sel, value) => page.evaluate((s, v) => {
  const el = document.querySelector(s);
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(el, v);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}, sel, value);
const MIN = '.ais-RangeInput-input--min';
const MAX = '.ais-RangeInput-input--max';
const boxes = page => page.evaluate((a, b) => { const q = s => document.querySelector(s); return { min: q(a)?.value, max: q(b)?.value, minPh: q(a)?.placeholder, maxPh: q(b)?.placeholder, step: q(a)?.step }; }, MIN, MAX);
const heading = page => page.evaluate(s => document.querySelector(s)?.closest('section')?.querySelector('h3')?.textContent, MIN);
const cards = page => page.evaluate(() => Array.from(document.querySelectorAll('.lm-isearch__grid > li')).map(li => li.innerText.replace(/\s+/g, ' ')));
const chips = page => page.evaluate(() => (document.querySelector('.ais-CurrentRefinements')?.innerText || '').replace(/\s+/g, ' '));
const go = page => page.evaluate(() => document.querySelector('.ais-RangeInput-submit').click());
// The page also fires facet-probe searches that carry no price; read the last one that does.
const lastSearchPrice = async () => { const l = (await getLog()).filter(e => e.path === '/srv/search' && e.query.price !== undefined); return l.length ? l[l.length - 1].query.price : undefined; };

(async () => {
  const browser = await puppeteer.launch({ executablePath: CHROME, headless: 'new', args: ['--no-sandbox', '--disable-gpu'] });
  const pageErrors = [];
  const run = async (tag, scenario, opts, fn) => {
    console.log(`\n== ${tag}`);
    await post('/__scenario', { languages: ['en', 'sv', 'da'], ...scenario });
    // One context per case: lm_cur / lm_lang cookies and the rates cache must not leak.
    const ctx = await (browser.createBrowserContext ? browser.createBrowserContext() : browser.createIncognitoBrowserContext());
    const page = await ctx.newPage();
    await page.setViewport({ width: 1280, height: 900 });
    page.on('pageerror', e => pageErrors.push(`[${tag}] pageerror: ${e.message}`));
    page.on('console', m => { if (m.type() === 'error' && !/Failed to load resource/.test(m.text())) pageErrors.push(`[${tag}] console: ${m.text()}`); });
    await page.evaluateOnNewDocument(() => localStorage.setItem('lm_consent', 'denied'));
    if (opts.siteLang) await page.setCookie({ name: 'lm_lang', value: opts.siteLang, url: BASE });
    const open = async path => { await page.goto(BASE + path, { waitUntil: 'load' }); await waitFor(async () => (await cards(page)).length > 0); await sleep(500); };
    try { await fn(page, open); } catch (e) { assert(`[${tag}] case threw`, false, e.message); }
    await ctx.close();
  };

  await run('SE visitor, kronor', { currency: answer('SE', 'SEK') }, {}, async (page, open) => {
    await open('/search?q=lamp');
    assert('heading names the unit: "Price (kr)"', (await heading(page)) === 'Price (kr)', await heading(page));
    let b = await boxes(page);
    assert('range placeholders are kronor (0 … 1377), whole-krona step', b.minPh === '0' && b.maxPh === '1377' && b.step === '1', JSON.stringify(b));
    assert('all seven products listed before filtering', (await cards(page)).length === 7);

    await fill(page, MIN, '100');
    await fill(page, MAX, '300');
    await go(page);
    await waitFor(async () => (await cards(page)).length === 3);
    const price = await lastSearchPrice();
    assert('the search is asked for EURO bounds 9.04,27.28', price === '9.04,27.28', String(price));
    const c = (await cards(page)).join(' | ');
    assert('results read 100 kr, 165 kr, 300 kr', /100 ?kr/.test(c) && /165 ?kr/.test(c) && /300 ?kr/.test(c), c);
    assert('nothing that reads 99 kr or 301 kr slipped in', !/\b99 ?kr/.test(c) && !/301 ?kr/.test(c), c);
    await waitFor(async () => page.url().includes('price=')); // the router writes the URL on a short delay
    assert('the URL keeps the euro range', decodeURIComponent(page.url()).includes('price=9.04:27.28'), page.url());
    const chip = await chips(page);
    assert('refinement chips read ≥ 100 kr and ≤ 300 kr', /≥ 100 kr/.test(chip) && /≤ 300 kr/.test(chip), chip);
    b = await boxes(page);
    assert('the boxes still read 100 and 300', b.min === '100' && b.max === '300', JSON.stringify(b));

    await open('/search?q=lamp&price=9.04:27.28');
    b = await boxes(page);
    assert('a euro deep link opens with the boxes in kronor', b.min === '100' && b.max === '300', JSON.stringify(b));
    assert('…and the same three products', (await cards(page)).length === 3);

    await fill(page, MIN, '');
    await fill(page, MAX, '99');
    await go(page);
    await waitFor(async () => (await cards(page)).length === 2);
    assert('only an upper bound: "to 99 kr" asks for 0,9.03', (await lastSearchPrice()) === '0,9.03', String(await lastSearchPrice()));
    assert('…and lists the two products that read 55 kr and 99 kr', (await cards(page)).length === 2, (await cards(page)).join(' | '));
  });

  await run('SE visitor, site in Swedish', { currency: answer('SE', 'SEK') }, { siteLang: 'sv' }, async (page, open) => {
    await open('/search?q=lamp');
    assert('heading "Pris (kr)"', (await heading(page)) === 'Pris (kr)', await heading(page));
  });

  await run('DK visitor, site in Danish', { currency: answer('DK', 'DKK') }, { siteLang: 'da' }, async (page, open) => {
    await open('/search?q=lamp');
    assert('heading "Pris (kr)"', (await heading(page)) === 'Pris (kr)', await heading(page));
    await fill(page, MIN, '100');
    await go(page);
    await waitFor(async () => (await lastSearchPrice()) !== undefined && (await cards(page)).length < 7);
    // 99.5 / 7.4641 = 13.3305… → first cent that reads 100 kr is 13.34
    assert('100 Danish kroner asks for 13.34 €', (await lastSearchPrice()) === '13.34,999999', String(await lastSearchPrice()));
  });

  await run('GB visitor, pounds', { currency: answer('GB', 'GBP') }, {}, async (page, open) => {
    await open('/search?q=lamp');
    assert('heading "Price (£)"', (await heading(page)) === 'Price (£)', await heading(page));
    const b = await boxes(page);
    assert('penny step, range in pounds (0 … 109.81)', b.step === '0.01' && b.minPh === '0' && b.maxPh === '109.81', JSON.stringify(b));
    await fill(page, MIN, '10');
    await fill(page, MAX, '20.50');
    await go(page);
    await waitFor(async () => (await cards(page)).length === 1);
    assert('£10–£20.50 asks for 11.38,23.34 €', (await lastSearchPrice()) === '11.38,23.34', String(await lastSearchPrice()));
    const chip = await chips(page);
    assert('chips read ≥ £10.00 and ≤ £20.50', /≥ £10\.00/.test(chip) && /≤ £20\.50/.test(chip), chip);
  });

  await run('DE visitor, euros (stock widget, unchanged)', { currency: answer('DE', 'EUR') }, {}, async (page, open) => {
    await open('/search?q=lamp');
    assert('heading is plain "Price"', (await heading(page)) === 'Price', await heading(page));
    const b = await boxes(page);
    assert('placeholders are the euro range 0 … 125', b.minPh === '0' && b.maxPh === '125', JSON.stringify(b));
    await fill(page, MIN, '9');
    await fill(page, MAX, '28');
    await go(page);
    await waitFor(async () => (await cards(page)).length === 5);
    assert('typed euros go out as typed: 9,28', (await lastSearchPrice()) === '9,28', String(await lastSearchPrice()));
    const chip = await chips(page);
    assert('chips keep the stock euro wording (no "kr")', /≥ 9/.test(chip) && !/kr|£/.test(chip), chip);
  });

  await run('feature off (old edge, 404 on /auth/currency)', { currency: 'missing' }, {}, async (page, open) => {
    await open('/search?q=lamp');
    assert('heading is plain "Price"', (await heading(page)) === 'Price', await heading(page));
    assert('placeholders are euros', (await boxes(page)).maxPh === '125');
  });

  await browser.close();
  const failed = results.filter(r => !r.ok);
  console.log(`\n${results.length - failed.length}/${results.length} assertions passed; page errors: ${pageErrors.length}`);
  pageErrors.forEach(e => console.log('  ', e));
  process.exit(failed.length || pageErrors.length ? 1 : 0);
})();
