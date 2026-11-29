// Headless real-render check of the BUILT admin bundle: EU-stock badge on the
// goods list and the EU stock page. node run.js [baseUrl] [outDir]
const puppeteer = require('puppeteer-core');
const base = process.argv[2] || 'http://127.0.0.1:4322';
const out = process.argv[3] || '.';
let pass = 0, fail = 0;
const pageErrors = [];
const check = (name, ok, got) => { ok ? pass++ : fail++; console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${ok ? '' : ' :: ' + got}`); };
const get = async p => (await fetch(base + p)).json();

(async () => {
  const browser = await puppeteer.launch({ executablePath: '/usr/bin/google-chrome', headless: 'new', args: ['--no-sandbox'] });
  const page = await browser.newPage();
  await page.setViewport({ width: 1300, height: 1000 });
  page.on('pageerror', e => pageErrors.push(String(e)));
  await page.goto(base + '/', { waitUntil: 'load' });
  await page.evaluate(() => {
    localStorage.setItem('admin-jwt', 'stub'); localStorage.setItem('admin-refresh', 'stub'); localStorage.setItem('admin-role', 'ROLE_ADMIN');
  });
  const rowText = name => page.evaluate(n => {
    const tr = [...document.querySelectorAll('table.el-table tbody tr')].find(r => r.innerText.includes(n));
    return tr ? tr.innerText : null;
  }, name);
  const waitRow = name => page.waitForFunction(n => [...document.querySelectorAll('table.el-table tbody tr')].some(r => r.innerText.includes(n)), { timeout: 20000 }, name);

  // 1. Goods list: badge on the rows the server flags, nothing on the rest.
  await page.goto(base + '/admin/goods', { waitUntil: 'load' });
  await waitRow('Garden Shears');
  await page.waitForFunction(() => document.body.innerText.includes('EU stock · DE · 230'), { timeout: 20000 });
  await page.screenshot({ path: `${out}/goods-list.png` });
  check('list: flagged row shows country and units', (await rowText('Garden Shears')).includes('EU stock · DE · 230'), await rowText('Garden Shears'));
  check('list: reading without a country names none', (await rowText('Door Mat')).includes('EU stock · 20'), await rowText('Door Mat'));
  check('list: unflagged row has no badge', !(await rowText('Rain Barrel')).includes('EU stock'), await rowText('Rain Barrel'));
  const calls = await get('/__calls');
  check('list: one batched lookup for the page ids', calls.filter(c => c.includes('/eu-stock/by-goods')).some(c => decodeURIComponent(c).endsWith('ids=101,102,103')), JSON.stringify(calls));
  const link = await page.evaluate(() => { const a = [...document.querySelectorAll('a')].find(x => x.textContent.trim() === 'EU stock only'); return a && a.getAttribute('href'); });
  check('list: "EU stock only" links to the page', link === '/admin/goods/eu-stock', link);

  // 2. EU stock page.
  await page.goto(base + '/admin/goods/eu-stock', { waitUntil: 'load' });
  await waitRow('Hose Reel');
  await page.screenshot({ path: `${out}/eu-stock-page.png` });
  const body = await page.evaluate(() => document.body.innerText);
  check('page: rows with badge and check date', body.includes('EU stock · DE · 230') && body.includes('2026-11-28 03:31') && body.includes('Hose Reel'), body);
  check('page: totals keep unchecked apart', body.includes('of 600 on sale') && body.includes('150') && body.includes('Not checked yet'), body);
  // The sidebar entry sits between Deliverability and Retirement (the menu items are not plain anchors).
  const menu = /Deliverability\s+EU stock\s+Retirement/.test(body);
  check('menu: EU stock entry', menu, body.slice(0, 400));

  // 3. Flag lookup failing: a warning, no badge, and never read as "none".
  await get('/__fail?on=1');
  await page.goto(base + '/admin/goods', { waitUntil: 'load' });
  await waitRow('Garden Shears');
  await page.waitForFunction(() => document.body.innerText.includes('EU stock flags could not be loaded'), { timeout: 30000 });
  check('failure: warning shown, no badge', !(await rowText('Garden Shears')).includes('EU stock ·'), await rowText('Garden Shears'));
  await get('/__fail?on=0');

  check('0 page errors', pageErrors.length === 0, pageErrors.join(' | '));
  console.log(`\n${pass}/${pass + fail} passed`);
  await browser.close();
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error(e); process.exit(2); });
