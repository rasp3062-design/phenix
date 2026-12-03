// Проверка: две пары в разных комнатах не видят сообщений друг друга, неверная комната отклоняется.
const { spawn } = require('child_process');
const WebSocket = require('ws');
const crypto = require('crypto');
const h = (s) => crypto.createHash('sha256').update(s).digest('hex');
const srv = spawn(process.execPath, [__dirname + '/server.js'], { env: { ...process.env, PORT: '8099' }, stdio: 'inherit' });
const url = (room, role) => `ws://127.0.0.1:8099/ws?role=${role}&room=${room}`;
const fail = (m) => { console.error('ОШИБКА:', m); srv.kill(); process.exit(1); };
setTimeout(() => {
  const got = { pcA: [], pcB: [] };
  const open = (room, role, name) => { const w = new WebSocket(url(room, role)); if (name) w.on('message', (d, bin) => bin && got[name].push(d.toString())); return w; };
  const A = h('room-A'), B = h('room-B');
  open(A, 'pc', 'pcA'); const phA = open(A, 'phone'); open(B, 'pc', 'pcB'); const phB = open(B, 'phone');
  setTimeout(() => { phA.send(Buffer.from('для A')); phB.send(Buffer.from('для B')); }, 500);
  setTimeout(() => {
    if (got.pcA.join() !== 'для A') fail('ПК A получил: ' + got.pcA);
    if (got.pcB.join() !== 'для B') fail('ПК B получил: ' + got.pcB);
    const bad = new WebSocket(url('not-a-hash', 'pc'));
    bad.on('open', () => fail('пустили с неверной комнатой'));
    bad.on('error', () => { console.log('Сервер: комнаты разделены, неверная комната отклонена — OK'); srv.kill(); process.exit(0); });
  }, 1200);
}, 700);
