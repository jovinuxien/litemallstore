// Headless real-render check of the BUILT admin bundle. node run.js [baseUrl] [outDir]
const puppeteer = require('puppeteer-core');
const base = process.argv[2] || 'http://127.0.0.1:4321';
const out = process.argv[3] || '.';
let pass = 0, fail = 0;
const pageErrors = [];
const check = (name, ok, got) => { ok ? pass++ : fail++; console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${ok ? '' : ' :: ' + got}`); };

(async () => {
  const browser = await puppeteer.launch({ executablePath: '/usr/bin/google-chrome', headless: 'new', args: ['--no-sandbox'] });
  const page = await browser.newPage();
  await page.setViewport({ width: 1300, height: 1400 });
  page.on('pageerror', e => pageErrors.push(String(e)));
  await page.goto(base + '/', { waitUntil: 'load' });
  await page.evaluate(() => {
    localStorage.setItem('admin-jwt', 'stub'); localStorage.setItem('admin-refresh', 'stub'); localStorage.setItem('admin-role', 'ROLE_ADMIN');
  });
  const panel = async id => {
    await page.goto(`${base}/admin/mall/order/${id}`, { waitUntil: 'load' });
    await page.waitForFunction(() => [...document.querySelectorAll('h6')].some(h => h.textContent.includes('Logistics / Tracking')), { timeout: 20000 });
    await page.waitForFunction(() => {
      const h = [...document.querySelectorAll('h6')].find(x => x.textContent.includes('Logistics / Tracking'));
      return h && !h.parentElement.querySelector('.spinner-border');
    }, { timeout: 20000 });
    await page.screenshot({ path: `${out}/order-${id}.png`, fullPage: false });
    return page.evaluate(() => {
      const box = [...document.querySelectorAll('h6')].find(x => x.textContent.includes('Logistics / Tracking')).parentElement;
      const link = [...box.querySelectorAll('a')].find(a => a.textContent.trim() === 'Track parcel');
      return { text: box.innerText, link: link ? { href: link.getAttribute('href'), target: link.target, rel: link.rel } : null,
               mailto: [...box.querySelectorAll('a')].filter(a => (a.getAttribute('href') || '').startsWith('mailto:')).map(a => a.getAttribute('href')) };
    });
  };
  const has = (r, s) => r.text.includes(s);

  let r = await panel(1);
  check('1 carrier = label', has(r, 'Carrier: International tracked shipping'), r.text);
  check('1 raw channel muted line', has(r, 'CJ channel: equick_Standard'), r.text);
  check('1 raw channel is not the carrier', !has(r, 'Carrier: equick_Standard'), r.text);
  check('1 tracking number', has(r, 'Tracking #: EQ123456789'), r.text);
  check('1 route + estimate', has(r, 'Route: CN → SE') && has(r, 'CJ estimate: 7-15 days'), r.text);
  check('1 no local carrier row', !has(r, 'Local carrier'), r.text);
  check('1 track link', r.link && r.link.href === 'https://t.17track.net/en#nums=EQ123456789' && r.link.target === '_blank' && r.link.rel.includes('noopener'), JSON.stringify(r.link));
  check('1 event location', has(r, 'HEL') && has(r, 'Departed facility'), r.text);

  r = await panel(2);
  check('2 carrier = CityMail', has(r, 'Carrier: CityMail'), r.text);
  check('2 local carrier row', has(r, 'Local carrier: CityMail') && has(r, 'Local tracking #: CM555'), r.text);
  check('2 phone', has(r, 'Phone: +46 8 123 456'), r.text);
  check('2 email mailto', r.mailto.includes('mailto:help@citymail.example'), JSON.stringify(r.mailto));
  check('2 raw channel kept', has(r, 'CJ channel: equick_Standard'), r.text);

  r = await panel(3);
  check('3 not shipped', has(r, 'Not shipped yet — no tracking events.'), r.text);
  check('3 no sentinel shown', !has(r, 'NOT_SHIPPED'), r.text);

  r = await panel(4);
  check('4 fallback to order row', has(r, 'Tracking #: EQ123456789') && has(r, 'Live tracking is temporarily unavailable.'), r.text);

  r = await panel(5);
  check('5 legacy payload: raw carrier', has(r, 'Carrier: DHL') && has(r, 'Tracking #: DHL1'), r.text);
  check('5 legacy payload: no new rows', !has(r, 'CJ channel') && !has(r, 'Local carrier') && !r.link, r.text);

  check('0 page errors', pageErrors.length === 0, pageErrors.join(' | '));
  console.log(`\n${pass} passed, ${fail} failed`);
  await browser.close();
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error(e); process.exit(2); });
