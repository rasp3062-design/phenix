// Phenix — сервер-посредник на бесплатном Cloudflare (Workers + Durable Objects).
// Делает то же, что ../server.js: у каждой пары «телефон + ПК» своя комната (SHA-256 от секрета из QR-кода),
// сервер пересылает только шифротекст. Пока в комнате тихо, она «спит» и не тратит бесплатный лимит.
// Запуск: npm install && npx wrangler login && npx wrangler deploy
import { DurableObject } from 'cloudflare:workers';

const MAX_FRAME = 1 << 20;   // 1 МБ на сообщение
const text = (s, status = 200) => new Response(s, { status, headers: { 'content-type': 'text/plain; charset=utf-8' } });

export default {
  async fetch(req, env) {
    const u = new URL(req.url);
    if (u.pathname === '/health') return Response.json({ ok: true });
    if (u.pathname === '/') return text('Phenix relay работает.\n');
    if (u.pathname !== '/ws') return text('Not Found', 404);
    if (env.TOKEN && u.searchParams.get('token') !== env.TOKEN) return text('Unauthorized', 401);
    const role = u.searchParams.get('role'), room = (u.searchParams.get('room') || '').toLowerCase();
    if (role !== 'pc' && role !== 'phone') return text('Bad Role', 400);
    if (!/^[0-9a-f]{64}$/.test(room)) return text('Bad Room', 400);
    if ((req.headers.get('upgrade') || '').toLowerCase() !== 'websocket') return text('Нужен WebSocket', 426);
    return env.ROOMS.get(env.ROOMS.idFromName(room)).fetch(req);
  },
};

export class Room extends DurableObject {
  live(role, except) { return this.ctx.getWebSockets(role).filter((w) => w !== except && w.readyState === 1); }

  presence(except) {
    const pc = this.live('pc', except), phone = this.live('phone', except);
    const msg = JSON.stringify({ t: 'presence', pc: pc.length > 0, phone: phone.length > 0 });
    for (const w of [...pc, ...phone]) try { w.send(msg); } catch {}
  }

  fetch(req) {
    const role = new URL(req.url).searchParams.get('role');
    for (const old of this.live(role)) try { old.close(4000, 'replaced'); } catch {}   // новый вытесняет старого
    const { 0: client, 1: server } = new WebSocketPair();
    this.ctx.acceptWebSocket(server, [role]);
    this.presence();
    return new Response(null, { status: 101, webSocket: client });
  }

  webSocketMessage(ws, data) {
    if (typeof data === 'string' || ws.readyState !== 1) return;          // только зашифрованные кадры
    if (data.byteLength > MAX_FRAME) return ws.close(1009, 'too big');
    const other = this.ctx.getTags(ws)[0] === 'pc' ? 'phone' : 'pc';
    for (const w of this.live(other)) try { w.send(data); } catch {}
  }

  webSocketClose(ws) { try { ws.close(1000); } catch {} this.presence(ws); }
  webSocketError(ws) { this.presence(ws); }
}
