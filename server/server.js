// Phenix — сервер-посредник для связи через интернет.
//
// У каждой пары «телефон + компьютер» своя комната. Её номер — SHA-256 от секрета комнаты из QR-кода,
// поэтому сервер не знает сам секрет. Всё, что идёт через сервер, зашифровано на устройствах:
// сервер видит только шифротекст и пересылает его второму участнику той же комнаты.
//
// Запуск:  node server.js           (порт из PORT, по умолчанию 8080)
// Необязательно: TOKEN=... — пускать только клиентов с этим токеном (свой закрытый сервер).
const http = require('http');
const crypto = require('crypto');
const { WebSocketServer } = require('ws');

const PORT = +process.env.PORT || 8080;
const TOKEN = process.env.TOKEN || '';
const LIMITS = {
  maxClients: +process.env.MAX_CLIENTS || 5000,         // всего подключений на сервер
  perIp: +process.env.MAX_PER_IP || 300,                  // подключений с одного адреса (у мобильных операторов один адрес на тысячи абонентов)
  maxFrame: 1 << 20,                                       // 1 МБ на сообщение
  bytesPerSec: +process.env.ROOM_BYTES_PER_SEC || 2_000_000, // 2 МБ/с на комнату (видео через интернет ограничено)
  maxQueue: 4 << 20,                                         // 4 МБ очереди к одному получателю
};
// Притормозить отправителя, пока комната выше лимита скорости или получатель не успевает.
// Выбрасывать кадры нельзя: они шифруются по порядку, и один потерянный кадр рвёт связь.
function hold(ws, peer, r) {
  if (ws.held) return;
  ws.held = true; ws.pause();
  const t = setInterval(() => {
    const ready = r.busyUntil - Date.now() < 250 && peer.bufferedAmount < LIMITS.maxQueue / 4;
    if (ws.readyState !== 1 || peer.readyState !== 1 || ready) { clearInterval(t); ws.held = false; ws.alive = true; ws.resume(); }
  }, 50);
}

const rooms = new Map();   // id → { pc: ws|null, phone: ws|null, busyUntil }
const perIp = new Map();
let clients = 0;

const sameToken = (t) => {
  if (!TOKEN) return true;
  const a = Buffer.from(String(t || '')), b = Buffer.from(TOKEN);
  return a.length === b.length && crypto.timingSafeEqual(a, b);
};
const ipOf = (req) => (req.headers['x-forwarded-for'] || req.socket.remoteAddress || '').split(',')[0].trim();

const server = http.createServer((req, res) => {
  if (req.url === '/health') {
    res.writeHead(200, { 'content-type': 'application/json' });
    return res.end(JSON.stringify({ ok: true, rooms: rooms.size, clients }));
  }
  res.writeHead(200, { 'content-type': 'text/plain; charset=utf-8' });
  res.end('Phenix relay работает.\n');
});

const wss = new WebSocketServer({ noServer: true, maxPayload: LIMITS.maxFrame });

server.on('upgrade', (req, sock, head) => {
  const u = new URL(req.url, 'http://x');
  const role = u.searchParams.get('role');
  const room = (u.searchParams.get('room') || '').toLowerCase();
  const ip = ipOf(req);
  const deny = (code, why) => { sock.write(`HTTP/1.1 ${code} ${why}\r\n\r\n`); sock.destroy(); };
  if (u.pathname !== '/ws') return deny(404, 'Not Found');
  if (!sameToken(u.searchParams.get('token'))) return deny(401, 'Unauthorized');
  if (role !== 'pc' && role !== 'phone') return deny(400, 'Bad Role');
  if (!/^[0-9a-f]{64}$/.test(room)) return deny(400, 'Bad Room');
  if (clients >= LIMITS.maxClients) return deny(503, 'Busy');
  if ((perIp.get(ip) || 0) >= LIMITS.perIp) return deny(429, 'Too Many');

  wss.handleUpgrade(req, sock, head, (ws) => join(ws, room, role, ip));
});

function join(ws, id, role, ip) {
  clients++; perIp.set(ip, (perIp.get(ip) || 0) + 1);
  let r = rooms.get(id);
  if (!r) rooms.set(id, (r = { pc: null, phone: null, busyUntil: 0 }));
  if (r[role]) r[role].close(4000, 'replaced');   // в комнате один ПК и один телефон: новый вытесняет старый
  r[role] = ws;
  const other = role === 'pc' ? 'phone' : 'pc';
  const presence = () => {
    const msg = JSON.stringify({ t: 'presence', pc: !!r.pc, phone: !!r.phone });
    for (const s of [r.pc, r.phone]) if (s && s.readyState === 1) s.send(msg);
  };
  presence();

  ws.alive = true;
  ws.on('pong', () => (ws.alive = true));
  ws.on('message', (data, binary) => {
    if (!binary) return;                                  // пересылаем только зашифрованные кадры
    const peer = r[other];
    if (!peer || peer.readyState !== 1) return;
    peer.send(data, { binary: true });
    const now = Date.now();
    r.busyUntil = Math.max(r.busyUntil, now) + data.length / LIMITS.bytesPerSec * 1000;   // столько времени «стоят» эти байты
    if (r.busyUntil - now > 1000 || peer.bufferedAmount > LIMITS.maxQueue) hold(ws, peer, r);
  });
  ws.on('close', () => {
    clients--; const n = (perIp.get(ip) || 1) - 1; n ? perIp.set(ip, n) : perIp.delete(ip);
    if (r[role] === ws) r[role] = null;
    if (!r.pc && !r.phone) rooms.delete(id); else presence();
  });
}

// Проверка живости: кто не ответил на ping за 30 с — отключаем
setInterval(() => wss.clients.forEach((ws) => { if (ws.held) return; if (!ws.alive) return ws.terminate(); ws.alive = false; ws.ping(); }), 30_000);

server.listen(PORT, () => console.log(`Phenix relay: порт ${PORT}`));
