// Реле: телефон и ПК подключаются к нему ИЗНУТРИ, поэтому проброс портов не нужен.
// Запуск: TOKEN="длинный-секрет-16+" node server.js   (за HTTPS: Caddy / Cloudflare Tunnel)
const http = require('http'), fs = require('fs'), path = require('path'), crypto = require('crypto');
const { WebSocketServer } = require('ws');

const TOKEN = process.env.TOKEN || '';
if (TOKEN.length < 16) { console.error('Задайте TOKEN длиной от 16 символов'); process.exit(1); }
const PORT = process.env.PORT || 8080, MAX = 300 * 1024 * 1024, TTL = 3600e3;
const DIR = path.join(__dirname, 'tmp'); fs.mkdirSync(DIR, { recursive: true });
const files = new Map();

const ok = t => { const a = Buffer.from(String(t || '')), b = Buffer.from(TOKEN); return a.length === b.length && crypto.timingSafeEqual(a, b); };
const send = (res, code, body) => { res.writeHead(code, { 'content-type': 'application/json' }); res.end(JSON.stringify(body)); };

const server = http.createServer((req, res) => {
  const u = new URL(req.url, 'http://x');
  if (u.pathname === '/') {
    res.writeHead(200, { 'content-type': 'text/html; charset=utf-8' });
    return fs.createReadStream(path.join(__dirname, 'index.html')).pipe(res);
  }
  if (u.pathname === '/upload' && req.method === 'POST') {
    if (!ok(req.headers['x-token'])) return send(res, 401, { error: 'token' });
    const id = crypto.randomBytes(16).toString('hex'), name = (u.searchParams.get('name') || 'file').slice(0, 200);
    const out = fs.createWriteStream(path.join(DIR, id)); let size = 0, dead = false;
    req.on('data', c => { size += c.length; if (size > MAX && !dead) { dead = true; req.destroy(); out.destroy(); fs.unlink(path.join(DIR, id), () => {}); } });
    req.pipe(out);
    out.on('finish', () => { if (dead) return; files.set(id, { name, size, t: Date.now() }); send(res, 200, { id, name, size }); });
    return;
  }
  if (u.pathname.startsWith('/f/')) {
    const id = u.pathname.slice(3), m = files.get(id);
    if (!ok(u.searchParams.get('t')) || !m) return send(res, 404, { error: 'not found' });
    res.writeHead(200, { 'content-length': m.size, 'content-disposition': `attachment; filename*=UTF-8''${encodeURIComponent(m.name)}` });
    return fs.createReadStream(path.join(DIR, id)).pipe(res);
  }
  send(res, 404, { error: 'not found' });
});

// Чистим файлы старше часа
setInterval(() => { for (const [id, m] of files) if (Date.now() - m.t > TTL) { files.delete(id); fs.unlink(path.join(DIR, id), () => {}); } }, 60e3);

const wss = new WebSocketServer({ noServer: true });
const peers = { phone: new Set(), pc: new Set() };
const presence = () => { const m = JSON.stringify({ t: 'presence', pc: peers.pc.size > 0, phone: peers.phone.size > 0 }); for (const r of [peers.pc, peers.phone]) r.forEach(s => s.send(m)); };

server.on('upgrade', (req, sock, head) => {
  const u = new URL(req.url, 'http://x'), role = u.searchParams.get('role');
  if (u.pathname !== '/ws' || !ok(u.searchParams.get('token')) || !peers[role]) { sock.write('HTTP/1.1 401 Unauthorized\r\n\r\n'); return sock.destroy(); }
  wss.handleUpgrade(req, sock, head, ws => {
    const other = role === 'pc' ? 'phone' : 'pc';
    ws.alive = true; ws.on('pong', () => ws.alive = true);
    peers[role].add(ws); presence();
    ws.on('message', (d, bin) => peers[other].forEach(s => s.readyState === 1 && s.send(d, { binary: bin })));
    ws.on('close', () => { peers[role].delete(ws); presence(); });
  });
});
setInterval(() => wss.clients.forEach(ws => { if (!ws.alive) return ws.terminate(); ws.alive = false; ws.ping(); }), 20e3);

server.listen(PORT, () => console.log('Реле запущено на порту', PORT));
