// Stub edge for the admin EU-stock surfaces: serves the BUILT bundle and answers
// the goods list plus the two /insight/eu-stock reads with the goods-management
// shapes. node stub.js <staticDir> [port]    (?fail=1 on by-goods is driven by FAIL_FLAGS=1)
const http = require('http');
const fs = require('fs');
const path = require('path');
const root = path.resolve(process.argv[2]);
const port = Number(process.argv[3] || 4322);
const calls = [];

const GOODS = [
  { id: 101, name: 'Garden Shears', picUrl: '', retailPrice: 24.9, isOnSale: true },
  { id: 102, name: 'Rain Barrel', picUrl: '', retailPrice: 74.59, isOnSale: true },
  { id: 103, name: 'Door Mat', picUrl: '', retailPrice: 12.5, isOnSale: false },
];
const FLAGS = [
  { goodsId: 101, euUnits: 230, euCountries: ['DE'] },
  { goodsId: 103, euUnits: 20, euCountries: [] },
];
const REPORT = {
  totals: { onSale: 600, checked: 450, euStocked: 2 },
  list: [
    { goodsId: 101, name: 'Garden Shears', picUrl: null, retailPrice: 24.9, euUnits: 230, euCountries: ['DE'], checkedAt: '2026-11-28 03:31' },
    { goodsId: 104, name: 'Hose Reel', picUrl: null, retailPrice: 39.0, euUnits: 20, euCountries: ['DE'], checkedAt: '2026-11-27 03:30' },
  ],
  total: 2, page: 1, limit: 50, pages: 1,
};
const json = (res, code, body) => { res.writeHead(code, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(body)); };
const ok = data => ({ errno: 0, errmsg: '成功', data });
const MIME = { '.js': 'text/javascript', '.css': 'text/css', '.html': 'text/html', '.png': 'image/png', '.svg': 'image/svg+xml', '.woff2': 'font/woff2' };
let failFlags = false;

http.createServer((req, res) => {
  const u = new URL(req.url, 'http://x');
  const p = u.pathname;
  if (p === '/__calls') return json(res, 200, calls);
  if (p === '/__fail') { failFlags = u.searchParams.get('on') === '1'; return json(res, 200, { failFlags }); }
  if (p.startsWith('/srv/')) calls.push(p + u.search);
  if (p === '/srv/private/admin/goods/list') return json(res, 200, ok({ total: 3, pages: 1, limit: 10, page: 1, list: GOODS }));
  if (p === '/srv/private/admin/insight/eu-stock/by-goods') return failFlags ? json(res, 500, { error: 'boom' }) : json(res, 200, ok({ list: FLAGS }));
  if (p === '/srv/private/admin/insight/eu-stock') return json(res, 200, ok(REPORT));
  if (p.startsWith('/srv/') || p.startsWith('/auth/')) return json(res, 200, ok({}));
  const f = path.join(root, p);
  const file = f.startsWith(root) && fs.existsSync(f) && fs.statSync(f).isFile() ? f : path.join(root, 'index.html');
  res.writeHead(200, { 'Content-Type': MIME[path.extname(file)] || 'application/octet-stream' });
  fs.createReadStream(file).pipe(res);
}).listen(port, '127.0.0.1', () => console.log('stub on ' + port));
