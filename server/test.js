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
  // большой файл быстрее лимита скорости: сервер притормаживает, но не теряет ни одного кадра
  const C = h('room-C'), N = 16; let seq = 0; const pcC = open(C, 'pc');
  pcC.on('message', (d, bin) => { if (bin && d[0] !== seq++) fail('кадр потерян или переставлен'); });
  const phC = open(C, 'phone'); phC.on('open', () => setTimeout(() => { for (let i = 0; i < N; i++) phC.send(Buffer.alloc(262144, i)); }, 200));
  open(A, 'pc', 'pcA'); const phA = open(A, 'phone'); open(B, 'pc', 'pcB'); const phB = open(B, 'phone');
  setTimeout(() => { phA.send(Buffer.from('для A')); phB.send(Buffer.from('для B')); }, 500);
  setTimeout(() => {
    if (got.pcA.join() !== 'для A') fail('ПК A получил: ' + got.pcA);
    if (got.pcB.join() !== 'для B') fail('ПК B получил: ' + got.pcB);
    const bad = new WebSocket(url('not-a-hash', 'pc'));
    bad.on('open', () => fail('пустили с неверной комнатой'));
    bad.on('error', () => setTimeout(() => {
      if (seq !== N) fail(`большой файл: дошло ${seq} кадров из ${N}`);
      console.log('Сервер: комнаты разделены, неверная комната отклонена, большой файл дошёл целиком — OK'); srv.kill(); process.exit(0);
    }, 3000));
  }, 1200);
}, 700);
