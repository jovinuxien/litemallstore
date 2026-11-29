// Stub edge for the admin order-detail tracking panel: serves the BUILT bundle
// and answers the two endpoints the page reads with the litemall-order shapes
// (docs/handoff-gateway-admin-cj-tracking.md). node stub.js <staticDir> [port]
const http = require('http');
const fs = require('fs');
const path = require('path');
const root = path.resolve(process.argv[2]);
const port = Number(process.argv[3] || 4321);

const EVENTS = [
  { time: '2026-11-20 08:00:00', status: 'In transit', description: 'Departed facility', location: 'HEL' },
  { time: '2026-11-18 10:00:00', status: 'In transit', description: 'Arrived at sorting centre' },
];
const CJ = {
  shipped: true, status: 'In transit', carrier: 'equick_Standard', trackNumber: 'EQ123456789',
  origin: 'CN', destination: 'SE', deliveryDay: '7-15', lastMileCarrier: null, lastTrackNumber: null, events: EVENTS,
};
const TRACKING = {
  1: { ...CJ, carrierLabel: 'International tracked shipping', trackingUrl: 'https://t.17track.net/en#nums=EQ123456789' },
  2: { ...CJ, carrierLabel: 'CityMail', lastMileCarrier: 'CityMail', lastTrackNumber: 'CM555',
       lastMileCarrierPhone: '+46 8 123 456', lastMileCarrierEmail: 'help@citymail.example',
       trackingUrl: 'https://t.17track.net/en#nums=EQ123456789' },
  3: { shipped: false, status: 'NOT_SHIPPED', carrier: null, trackNumber: null, origin: null, destination: null,
       deliveryDay: null, lastMileCarrier: null, lastTrackNumber: null, events: [] },
  4: null, // endpoint failing -> 500
  5: { shipped: true, status: null, carrier: 'DHL', trackNumber: 'DHL1', origin: null, destination: null,
       deliveryDay: null, lastMileCarrier: null, lastTrackNumber: null, events: [] }, // pre-2026-11 shape
};
const order = id => ({
  order: { id, orderSn: `SN000${id}`, orderStatus: id === 3 ? 201 : 301, orderStatusText: id === 3 ? 'Paid' : 'Shipped',
           source: 'cj', consignee: 'Jane Doe', mobile: '+46700000000', address: 'Storgatan 1, Malmö',
           actualPrice: 8.9, goodsPrice: 8.9, freightPrice: 0, addTime: '2026-11-10 10:00:00',
           shipChannel: id === 3 ? null : 'equick_Standard', shipSn: id === 3 ? null : 'EQ123456789',
           cjOrderId: id === 3 ? null : 'SD1', cjOrderStatus: id === 3 ? null : 'SHIPPED' },
  orderGoods: [{ id: 1, goodsName: 'Spatula set', number: 1, price: 8.9, specifications: ['Red'] }],
  user: { nickname: 'jane', avatar: '' },
});
const json = (res, code, body) => { res.writeHead(code, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(body)); };
const MIME = { '.js': 'text/javascript', '.css': 'text/css', '.html': 'text/html', '.png': 'image/png', '.svg': 'image/svg+xml', '.woff2': 'font/woff2' };

http.createServer((req, res) => {
  const u = new URL(req.url, 'http://x');
  const p = u.pathname;
  let m;
  if (p === '/srv/private/admin/order/detail') return json(res, 200, { errno: 0, errmsg: '成功', data: order(Number(u.searchParams.get('id'))) });
  if ((m = p.match(/^\/srv\/private\/admin\/order\/(\d+)\/tracking$/))) {
    const t = TRACKING[m[1]];
    return t ? json(res, 200, { errno: 0, errmsg: '成功', data: t }) : json(res, 500, { error: 'boom' });
  }
  if (p.startsWith('/srv/') || p.startsWith('/auth/')) return json(res, 200, { errno: 0, errmsg: '成功', data: {} });
  const f = path.join(root, p);
  const file = f.startsWith(root) && fs.existsSync(f) && fs.statSync(f).isFile() ? f : path.join(root, 'index.html');
  res.writeHead(200, { 'Content-Type': MIME[path.extname(file)] || 'application/octet-stream' });
  fs.createReadStream(file).pipe(res);
}).listen(port, '127.0.0.1', () => console.log('stub on ' + port));
