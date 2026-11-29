// Stub edge for the price-filter headless run: serves the BUILT bundle and answers /srv + /auth
// with canned envelopes. /srv/search filters seven canned products by the `price=min,max` euro
// param exactly as goods-management does (shape captured from production 2026-11-29).
// POST /__scenario sets { currency, languages }; GET /__log returns every API request.
const http = require('http');
const fs = require('fs');
const path = require('path');
const STATIC = process.argv[2];
const PORT = Number(process.argv[3] || 4313);
const DEFAULTS = { languages: ['en'], currency: 'missing' };
let scenario = { ...DEFAULTS };
let log = [];
const json = (res, status, body) => { res.writeHead(status, { 'content-type': 'application/json' }); res.end(JSON.stringify(body)); };
const ok = data => ({ errno: 0, errmsg: 'ok', data });
const MIME = { '.js': 'application/javascript', '.css': 'text/css', '.html': 'text/html', '.json': 'application/json', '.woff': 'font/woff', '.woff2': 'font/woff2', '.svg': 'image/svg+xml', '.png': 'image/png', '.ico': 'image/x-icon' };
// Euro prices chosen around the krona rounding edges at SEK 11.0125:
// 9.03 reads 99 kr, 9.04 reads 100 kr, 27.28 reads 300 kr, 27.29 reads 301 kr.
const PRICES = [5.0, 9.03, 9.04, 15.0, 27.28, 27.29, 60.0];
const GOODS = PRICES.map((p, i) => ({ id: String(10000001 + i), name: `Lamp ${String.fromCharCode(65 + i)}`, brief: '', picUrl: '', retailPrice: p, counterPrice: p, source: 'cj', star: 0, reviewCount: 0, brand: null }));
const PRICE_FACET = { field: 'price', type: 'interval', entries: [{ value: '< 14.99€', count: 3 }, { value: '15€ - 29.99€', count: 3 }, { value: '30€ - 54.99€', count: 0 }, { value: '55€ - 124.99€', count: 1 }, { value: '> 125€', count: 0 }] };
http.createServer((req, res) => {
  const u = new URL(req.url, 'http://x');
  const chunks = [];
  req.on('data', c => chunks.push(c));
  req.on('end', () => {
    const raw = Buffer.concat(chunks).toString('utf8');
    let body = null; try { body = raw ? JSON.parse(raw) : null; } catch { body = raw; }
    const p = u.pathname;
    if (p === '/__scenario') { scenario = { ...DEFAULTS, ...body }; log = []; return json(res, 200, { ok: true }); }
    if (p === '/__log') return json(res, 200, log);
    if (p.startsWith('/srv') || p.startsWith('/auth')) {
      log.push({ method: req.method, path: p, query: Object.fromEntries(u.searchParams) });
      if (p === '/auth/site-config') return json(res, 200, ok({ i18nLanguages: scenario.languages, placesApiKey: null, stripePublishableKey: null, metaPixelId: null, googleClientId: null, matomoUrl: null, matomoSiteId: null }));
      if (p === '/auth/currency') {
        if (scenario.currency === 'missing') { res.writeHead(404, { 'content-type': 'text/html' }); return res.end('<html>not found</html>'); }
        res.writeHead(200, { 'content-type': 'application/json', 'cache-control': 'no-store' });
        return res.end(JSON.stringify(ok(scenario.currency)));
      }
      if (p === '/srv/search') {
        const [lo, hi] = (u.searchParams.get('price') || '0,999999').split(',').map(Number);
        const list = GOODS.filter(g => g.retailPrice >= lo && g.retailPrice <= hi);
        return json(res, 200, ok({ relaxed: false, total: list.length, appliedFilters: {}, sortOptions: [], totalPages: 1, limit: 12, page: 1, goodsList: list, filters: [PRICE_FACET] }));
      }
      if (p === '/srv/page/season') return json(res, 200, { errno: 642, errmsg: 'no active season page', data: null });
      if (p === '/srv/cart/items') return json(res, 200, ok([]));
      if (p.startsWith('/srv/track/')) return json(res, 200, ok({}));
      return json(res, 200, ok({ list: [], total: 0, pages: 0, limit: 0, page: 1 }));
    }
    let file = path.join(STATIC, p);
    if (!path.extname(p) || !fs.existsSync(file)) file = path.join(STATIC, 'index.html');
    if (!fs.existsSync(file)) { res.writeHead(404); return res.end(); }
    res.writeHead(200, { 'content-type': MIME[path.extname(file)] || 'application/octet-stream' });
    fs.createReadStream(file).pipe(res);
  });
}).listen(PORT, () => console.log('stub on', PORT));
