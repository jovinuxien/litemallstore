// Headless run: the checkout summary shows ONE shipping line and no service notes.
const puppeteer = require('puppeteer-core');
const BASE = process.env.BASE || 'http://localhost:4312';
const results = [];
const assert = (name, cond, msg = '') => { results.push(!!cond); console.log(cond ? '  ✓' : '  ✗', name, msg); };
const sleep = ms => new Promise(r => setTimeout(r, ms));
const post = (p, body) => fetch(BASE + p, { method: 'POST', body: JSON.stringify(body), headers: { 'content-type': 'application/json' } });
const SE = { id: 5, name: 'Anna Svensson', tel: '+46701234567', province: 'Skåne', city: 'Malmö', county: '', addressDetail: 'Storgatan 1', postalCode: '21111', countryCode: 'SE', isDefault: true };
const CART = [{ id: 1, goodsId: '10000001', goodsSn: 'cj_1', goodsName: 'Garden lamp', productId: 1, price: 20, number: 1, specifications: [], checked: true, picUrl: '', source: 'cj', vid: '123456789012345678' }];
const CASES = [
  { lang: 'en', standard: 'Standard shipping', std: '€6.93', up: '€10.13' },
  { lang: 'sv', standard: 'Standardfrakt', std: '6,93', up: '10,13' },
  { lang: 'da', standard: 'Standardfragt', std: '6,93', up: '10,13' },
];
const summary = page => page.evaluate(() => (document.querySelector('.lm-checkout__aside') || document.body).innerText.replace(/\u00a0/g, ' '));
(async () => {
  const browser = await puppeteer.launch({ executablePath: '/usr/bin/google-chrome', headless: 'new', args: ['--no-sandbox'] });
  let pageErrors = 0;
  for (const c of CASES) {
    console.log(c.lang);
    await post('/__scenario', { addresses: [SE], languages: ['en', 'sv', 'da'] });
    const ctx = await (browser.createBrowserContext ? browser.createBrowserContext() : browser.createIncognitoBrowserContext());
    const page = await ctx.newPage();
    page.on('pageerror', e => { pageErrors++; console.log('  pageerror', e.message); });
    await page.evaluateOnNewDocument(cart => {
      sessionStorage.setItem('customerToken', 'test-token');
      localStorage.setItem('cart', JSON.stringify(cart));
      localStorage.setItem('lm_consent', 'denied');
    }, CART);
    await page.setCookie({ name: 'lm_lang', value: c.lang, url: BASE });
    await page.goto(BASE + '/checkout', { waitUntil: 'load' });
    for (let i = 0; i < 60 && !(await page.evaluate(() => document.querySelectorAll('button.lm-delivery__option').length >= 2)); i++) await sleep(200);
    for (let i = 0; i < 40 && !(await summary(page)).includes(c.std); i++) await sleep(200);
    let text = await summary(page);
    assert('no service note', !/templates do not apply|CJ-fulfilled|SYSTEM_FLAT/i.test(await page.evaluate(() => document.body.innerText)));
    assert('standard label', text.includes(c.standard), c.standard);
    assert('standard amount', text.includes(c.std), c.std);
    assert('no breakdown row', !text.includes('· '));
    await page.evaluate(() => Array.from(document.querySelectorAll('button.lm-delivery__option')).find(b => b.textContent.includes('DHL Express')).click());
    for (let i = 0; i < 40 && !(await summary(page)).includes(c.up); i++) await sleep(200);
    text = await summary(page);
    assert('amount follows the pick', text.includes(c.up), c.up);
    const rowLabel = await page.evaluate(up => { const els = Array.from(document.querySelectorAll('.lm-checkout__aside *')).filter(e => e.children.length === 0 && e.textContent.replace(/\u00a0/g, ' ').includes(up)); const row = els[0] && els[0].parentElement; return row ? row.innerText : null; }, c.up);
    assert('line names the courier', rowLabel && rowLabel.includes('DHL Express'), JSON.stringify(rowLabel));
    await page.evaluate(() => Array.from(document.querySelectorAll('button.lm-delivery__option')).find(b => b.textContent.includes('CJPacket')).click());
    for (let i = 0; i < 40 && !(await summary(page)).includes(c.std); i++) await sleep(200);
    text = await summary(page);
    assert('back to standard', text.includes(c.standard) && text.includes(c.std) && !text.includes(c.up), JSON.stringify(text.slice(0, 400)));
    await ctx.close();
  }
  await browser.close();
  const okN = results.filter(Boolean).length;
  console.log(`${okN}/${results.length} assertions, ${pageErrors} page errors`);
  process.exit(okN === results.length && pageErrors === 0 ? 0 : 1);
})();
