/* Phenix — интерфейс телефона. Связь с ПК делает приложение (Native), здесь только экраны. */
'use strict';
const $ = (s, r = document) => r.querySelector(s);
const N = window.Native || { cmd: () => '', pickFile() {}, sendClip() {}, pair() {}, openFile() {}, vibrate() {}, orient() {}, keepOn() {}, ready() {},
  screen() {}, screenSeq: () => 0, input() {}, media() {}, mediaState() {}, accessOpen() {}, appInfo() {}, restricted: () => 'unknown', padUpload() {}, padPlay() {}, padStop() {}, padMonitor() {}, padHas() {}, audioDevs() {}, audioSet() {}, pairCode() {}, waiting: () => 0, online: () => false, island() {}, islandMode() {}, islandState() {}, notifFix() {}, immersive() {} };
const vib = (ms) => { try { N.vibrate(ms); } catch (e) {} };

// ---------- настройки (сохраняются) ----------
const DEF = { theme: 'graphite', accent: '#2BD96B', radius: 30, dockPos: 'center', labels: false, layout: 'both', slots: ['cpu', 'ram', 'disk', 'net'], big: 'cpu' };
const S = Object.assign({}, DEF, JSON.parse(localStorage.getItem('phenix.ui') || '{}'));
if (S.radius === 28) S.radius = 30;   // прежнее значение по умолчанию: ни один вариант в «Скруглении» не был выбран
const save = () => localStorage.setItem('phenix.ui', JSON.stringify(S));

// ---------- живое состояние ----------
const L = { view: 'home', paired: false, online: false, host: 'Компьютер', m: {}, shown: {}, files: JSON.parse(localStorage.getItem('phenix.files') || '[]'),
  op: null, phone: { charging: false, level: 0 }, media: { cam: false, mic: false, mirror: false, access: false }, perms: { notif: true, bat: true }, isl: { on: true, mode: 'auto', allowed: false, above: false, own: false, sys: false, hyper: '' } };

const THEMES = {
  graphite: { name: 'Графит', bg: '#121214', card: '#1E1E21', chip: '#2A2A2E', text: '#F5F5F7', sub: '#A3A3AA', track: '#2F2F34', dock: 'rgba(40,40,44,.82)', line: 'rgba(255,255,255,.08)' },
  amoled: { name: 'Чёрная', bg: '#000000', card: '#141416', chip: '#232326', text: '#F5F5F7', sub: '#A3A3AA', track: '#29292D', dock: 'rgba(30,30,33,.84)', line: 'rgba(255,255,255,.1)' },
  light: { name: 'Светлая', bg: '#EEEEF2', card: '#FFFFFF', chip: '#EDEDF1', text: '#121214', sub: '#5C5C64', track: '#E2E2E8', dock: 'rgba(255,255,255,.88)', line: 'rgba(0,0,0,.08)' }
};
const ACCENTS = ['#2BD96B', '#0A84FF', '#FF9F0A', '#BF5AF2', '#FF375F'];
// тот же цвет для текста, значков и тонких линий: на своей подложке его должно быть видно
const INK = { light: { '#2BD96B': '#137A3B', '#0A84FF': '#0062CC', '#FF9F0A': '#955400', '#BF5AF2': '#8E2FC4', '#FF375F': '#C4133A' }, dark: { '#0A84FF': '#55A8FF', '#BF5AF2': '#D28CF7', '#FF375F': '#FF7590' } };
const hexA = (h, a) => { const n = parseInt(h.slice(1), 16); return `rgba(${n >> 16},${(n >> 8) & 255},${n & 255},${a})`; };

function applyTheme() {
  const t = THEMES[S.theme], r = document.documentElement.style;
  for (const k of ['bg', 'card', 'chip', 'text', 'sub', 'track', 'dock', 'line']) r.setProperty('--' + k, t[k]);
  const light = S.theme === 'light';
  r.setProperty('--acc', S.accent); r.setProperty('--accInk', INK[light ? 'light' : 'dark'][S.accent] || S.accent); r.setProperty('--red', light ? '#C62F35' : '#FF5A5F'); r.setProperty('--accSoft', hexA(S.accent, light ? .14 : .18));
  document.documentElement.style.colorScheme = light ? 'light' : 'dark'; r.setProperty('--r', S.radius + 'px');
  try { N.theme && N.theme(t.bg, S.theme === 'light'); } catch (e) {}
}

// ---------- значки ----------
const I = {
  cpu: 'M9 2v3M15 2v3M9 19v3M15 19v3M2 9h3M2 15h3M19 9h3M19 15h3M7 5h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2zM9 9h6v6H9z',
  ram: 'M3 7h18v9H3zM7 16v3M11 16v3M15 16v3M7 10v3M11 10v3M15 10v3',
  gpu: 'M2 6h20v11H2zM6 17v3M15 11.5a3 3 0 1 1-6 0 3 3 0 0 1 6 0z',
  disk: 'M4 6c0-1.7 3.6-3 8-3s8 1.3 8 3v12c0 1.7-3.6 3-8 3s-8-1.3-8-3zM4 6c0 1.7 3.6 3 8 3s8-1.3 8-3M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3',
  temp: 'M14 14.8V4a2 2 0 1 0-4 0v10.8a4 4 0 1 0 4 0zM12 9v7',
  net: 'M7 20V4M7 4 3.5 7.5M7 4l3.5 3.5M17 4v16M17 20l-3.5-3.5M17 20l3.5-3.5',
  bat: 'M3 7h14a1 1 0 0 1 1 1v8a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1V8a1 1 0 0 1 1-1zM21 10.5v3M7 12h6M10 9v6',
  none: 'M12 8v8M8 12h8',
  home: 'M3 11 12 4l9 7v9a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z',
  files: 'M3 6a1 1 0 0 1 1-1h5l2 2.5h9a1 1 0 0 1 1 1V19a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1z',
  power: 'M12 3v8M7.5 6.3a7 7 0 1 0 9 0',
  design: 'M12 3a9 9 0 1 0 0 18c1 0 1.6-.8 1.6-1.6 0-1.1-.9-1.5-.9-2.5 0-.8.7-1.5 1.5-1.5H16a5 5 0 0 0 5-5C21 6.3 17 3 12 3zM7.5 11h.01M10 7.5h.01M14.5 7.5h.01',
  lock: 'M6 10h12v10H6zM8.5 10V7a3.5 3.5 0 0 1 7 0v3',
  moon: 'M20 14.5A8 8 0 0 1 9.5 4a8 8 0 1 0 10.5 10.5z',
  restart: 'M20 11a8 8 0 1 0-2.3 5.7M20 4v7h-7',
  up: 'M12 16V4M7 9l5-5 5 5M4 20h16',
  clip: 'M9 4h6v3H9zM7 5.5H5V21h14V5.5h-2',
  doc: 'M6 3h8l4 4v14H6zM14 3v4h4',
  standby: 'M3 7h18v10H3zM12 9.5V12l1.5 1.5',
  pad: 'M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h6v6h-6z',
  check: 'M5 12l5 5 9-10',
  monitor: 'M3 4h18v12H3zM8 20h8M12 16v4',
  cam: 'M3 8a2 2 0 0 1 2-2h2l2-2h6l2 2h2a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2zM15.5 12.5a3.5 3.5 0 1 1-7 0 3.5 3.5 0 0 1 7 0z',
  mic: 'M12 3a3 3 0 0 1 3 3v6a3 3 0 0 1-6 0V6a3 3 0 0 1 3-3zM5 11a7 7 0 0 0 14 0M12 18v3',
  phone: 'M7 3h10v18H7zM11 18h2',
  hand: 'M8 13V5.5a1.5 1.5 0 0 1 3 0V12M11 11.5v-2a1.5 1.5 0 0 1 3 0V12M14 10.5a1.5 1.5 0 0 1 3 0V15a6 6 0 0 1-6 6h-.5a6 6 0 0 1-5.2-3L3.6 15a1.5 1.5 0 0 1 2.6-1.5L8 16',
  qr: 'M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h2v2h-2zM18 18h2v2h-2zM14 18h2'
};
const svg = (d, s = 22, w = 1.8) => `<svg viewBox="0 0 24 24" width="${s}" height="${s}" fill="none" stroke="currentColor" stroke-width="${w}" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${d}"/></svg>`;
const esc = (s) => String(s == null ? '' : s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));

// ---------- показатели ПК ----------
const MET = {
  cpu: { name: 'Процессор', icon: I.cpu, unit: '%', v: (m) => m.cpu, sub: () => 'Нагрузка процессора' },
  ram: { name: 'Память', icon: I.ram, unit: '%', v: (m) => m.ram, sub: (m) => m.ramTotal ? `${(m.ram / 100 * m.ramTotal).toFixed(1).replace('.', ',')} из ${m.ramTotal} ГБ` : 'Оперативная память' },
  gpu: { name: 'Видеокарта', icon: I.gpu, unit: '%', v: (m) => m.gpu, sub: (m) => m.gpu == null ? 'Данные есть только для NVIDIA' : 'Нагрузка видеокарты' },
  disk: { name: 'Диск', icon: I.disk, unit: '%', v: (m) => m.disk, sub: (m) => m.diskFree != null ? `${m.diskFree} ГБ свободно` : 'Системный диск' },
  temp: { name: 'Температура', icon: I.temp, unit: '°', v: (m) => m.temp, sub: (m) => m.temp == null ? 'Нет датчика' : 'Процессор', bad: (v) => v > 85 },
  net: { name: 'Сеть', icon: I.net, unit: 'Мбит/с', v: (m) => m.net, pct: (v) => Math.min(1, v / 100), sub: () => 'Скорость загрузки', bad: () => false },
  bat: { name: 'Батарея ПК', icon: I.bat, unit: '%', v: (m) => m.bat, sub: (m) => m.bat == null ? 'Компьютер от сети' : m.plugged ? 'Заряжается' : 'От батареи', bad: (v) => v < 20 }
};
const ORDER = Object.keys(MET);
function metric(k) {
  const d = MET[k], raw = d.v(L.m), x = L.shown[k];
  if (raw == null || x == null) return { has: false, txt: '—', pct: 0, bad: false };
  const v = Math.round(x), pct = d.pct ? d.pct(x) : Math.min(1, x / 100);
  const bad = d.bad ? d.bad(x) : x > 88;
  return { has: true, v, pct, bad, txt: v + (d.unit === 'Мбит/с' ? '' : d.unit) };
}

// ---------- короткие сообщения (подсказка внизу экрана) ----------
// Внутри приложения острова нет: он живёт только поверх других приложений (системный остров).
let toastT;
function island(text, ms = 2600) {
  const el = $('#toast'); if (!el || !text) return;
  el.textContent = text;
  el.classList.toggle('low', $('#dock').classList.contains('hide') || document.documentElement.classList.contains('locked'));
  el.classList.add('show');
  clearTimeout(toastT); toastT = setTimeout(() => el.classList.remove('show'), Math.max(ms, 1800 + text.length * 45));
}

// ---------- панель снизу ----------
const TABS = [['home', 'Главная', I.home], ['files', 'Файлы', I.files], ['remote', 'Пульт', I.power], ['design', 'Оформление', I.design]];
function dock() {
  const d = $('#dock');
  const pos = { left: ['16px', '0'], center: ['50%', '-50%'], right: ['calc(100% - 16px)', '-100%'] }[S.dockPos];
  d.style.left = pos[0]; d.style.transform = `translateX(${pos[1]})`;
  // без связи остаются «Файлы» и «Оформление»: пульту нужен компьютер
  d.classList.toggle('hide', !L.online && (L.view === 'code' || (!L.paired && L.view === 'setup')));
  const cur = L.view === 'setup' ? 'home' : L.view;
  d.innerHTML = TABS.filter(([id]) => L.online || id !== 'remote').map(([id, name, ic]) => `<button class="spring press ${cur === id ? 'on' : ''} ${S.labels ? 'lbl' : ''}" data-go="${id}" aria-label="${name}" ${cur === id ? 'aria-current="page"' : ''}>${svg(ic, 23)}${S.labels && cur === id ? `<span>${name}</span>` : ''}</button>`).join('');
}

// ---------- экраны ----------
function go(v) {
  if (v !== L.view) vib(8);
  if (v === 'design' && N.islandState) N.islandState();
  L.view = v; render();
}
let lastView = null;
/** Перерисовка не должна сбивать того, кто печатает: вернуть поле, курсор и клавиатуру. */
function render() {
  const a = document.activeElement, id = a && /^(INPUT|TEXTAREA)$/.test(a.tagName) && $('#app').contains(a) ? a.id : '', at = id ? a.selectionStart : 0;
  draw();
  const n = id && document.getElementById(id); if (n && !n.disabled) { n.focus({ preventScroll: true }); try { n.setSelectionRange(at, at); } catch (e) {} }
}
function draw() {
  // связь пропала — экран подключения («Файлы» и «Оформление» работают и без неё); вернулась — тот же раздел, где были (например, «Пульт» с ходом перезагрузки)
  if (!L.online && ['home', 'remote'].includes(L.view)) { L.was = L.view; L.view = 'setup'; }
  if (L.online && L.view === 'setup') { L.view = L.was || 'home'; L.was = null; }
  const html = { setup: vSetup, home: vHome, files: vFiles, remote: vRemote, design: vDesign, code: vCode }[L.view]();
  const anim = lastView !== L.view; lastView = L.view;   // анимация появления — только при смене раздела
  $('#app').innerHTML = `<div class="view" style="${anim ? '' : 'animation:none'}">${html}</div>`;
  dock(); live(true);
}

function groups(list) {
  return list.map((g) => `<div class="card" style="display:flex;flex-direction:column;gap:12px"><b style="font-size:14px">${g.t}</b><div class="chips">${g.o.join('')}</div></div>`).join('');
}
const chip = (text, on, act, val) => `<button class="chip spring press ${on ? 'sel' : ''}" data-set="${act}" data-val='${JSON.stringify(val)}'>${text}</button>`;
const designGroups = () => {
  const g = [
    { t: 'Тема', o: Object.entries(THEMES).map(([k, t]) => chip(t.name, S.theme === k, 'theme', k)) },
    { t: 'Цвет акцента', o: ACCENTS.map((c) => `<button class="sw spring press ${S.accent === c ? 'sel' : ''}" style="background:${c}" data-set="accent" data-val='"${c}"' aria-label="Цвет ${c}"></button>`) },
    { t: 'Скругление', o: [[30, 'Мягкое'], [20, 'Среднее'], [12, 'Строгое']].map(([v, n]) => chip(n, S.radius === v, 'radius', v)) }
  ];
  g.push(
    { t: 'Панель снизу: положение', o: [['left', 'Слева'], ['center', 'По центру'], ['right', 'Справа']].map(([v, n]) => chip(n, S.dockPos === v, 'dockPos', v)) },
    { t: 'Панель снизу: подписи', o: [[false, 'Только значки'], [true, 'С подписью']].map(([v, n]) => chip(n, S.labels === v, 'labels', v)) },
    { t: 'Виджеты на главной', o: [['grid', 'Кольца'], ['big', 'Одно число'], ['both', 'Оба']].map(([v, n]) => chip(n, S.layout === v, 'layout', v)) });
  return groups(g);
};

// ---------- включение компьютера (Wake-on-LAN) ----------
const WAKE = { until: 0, msg: '', help: false, busy: false };
let wakeT, wakeB;
const wakeOn = () => !L.online && Date.now() < WAKE.until;
const wakeHelp = () => `<div class="card" style="display:flex;flex-direction:column;gap:12px"><b style="font-size:17px">Компьютер не включился</b>
  <span class="hint" style="margin:0">Проверьте по порядку:</span>
  ${[homeAddr() ? 'Вы дома, и телефон в домашнем Wi‑Fi. Если не дома, проверьте, что роутер включён.' : 'Вы дома, и телефон в домашнем Wi‑Fi, а не в мобильном интернете.', 'Компьютер включён в розетку, кнопка на блоке питания не выключена.', 'Компьютер соединён с роутером кабелем. По Wi‑Fi он обычно просыпается только из сна.', 'Компьютер включился, но связи нет? Войдите в Windows: Phenix запускается после входа.'].map((t, i) => `<div class="step" style="align-items:flex-start"><b>${i + 1}</b><span>${t}</span></div>`).join('')}
  <details><summary>Настройка компьютера (для того, кто разбирается)</summary><p class="hint" style="margin:10px 0 0">
   BIOS: «Wake on LAN» или «Power On By PCI‑E» включено, «ErP» выключено.<br>
   Диспетчер устройств → сетевая карта → «Управление электропитанием»: разрешить выводить компьютер из ждущего режима.<br>
   Электропитание → «Действия кнопок питания»: «Быстрый запуск» выключен.${homeAddr() ? '<br>Не из дома: в роутере должен быть проброс UDP на компьютер, порт 9, а внешний IP — «белый». После полного выключения роутер может забыть компьютер, из сна он включается надёжнее.' : ''}</p></details></div>`;
const homeAddr = () => (N.wakeHomeSet && N.wakeHome && N.wakeHome()) || '';
/** Настройка включения не из дома: адрес роутера. */
function wakeSheet() {
  const step = (n, b, t) => `<div class="step" style="align-items:flex-start"><b>${n}</b><span><span style="display:block;color:var(--text);font-weight:600">${b}</span>${t}</span></div>`;
  sheet(`<div style="display:flex;flex-direction:column;gap:12px;padding:0 4px">
   <b style="font-size:19px">Включение не из дома</b>
   <label class="hint" for="wakeHome" style="margin:0">Адрес домашнего роутера. Пустое поле — включать только из дома.</label>
   <span class="hint err" id="wakeHomeMsg" role="alert" style="margin:0" hidden></span>
   <input id="wakeHome" class="codein" type="text" inputmode="url" autocapitalize="off" autocomplete="off" spellcheck="false" style="font-size:17px;letter-spacing:0;height:56px" placeholder="myhome.ddns.net:40009" value="${esc(homeAddr())}">
   <button class="btn pri spring press" data-act="wakesave">Сохранить</button>
   <b style="font-size:15px;margin-top:6px">Один раз настройте роутер</b>
   <span class="hint" style="margin:0">Телефон пошлёт сигнал на роутер, а роутер передаст его компьютеру. Нужен доступ к настройкам роутера: если не знаете, где они, попросите того, кто настраивал интернет.</span>
   ${step(1, 'Постоянный адрес компьютера', 'Закрепите за компьютером его IP в домашней сети.')}
   ${step(2, 'Проброс порта', 'Внешний порт UDP 40009 → IP компьютера, порт 9.')}
   ${step(3, 'Имя для дома', 'Включите в роутере DDNS и впишите это имя сюда, вместе с портом.')}
   <span class="hint" style="margin:0">Нужен постоянный внешний адрес («белый IP»). Спросите о нём у провайдера, услуга может быть платной.</span>
   <span class="hint" style="margin:0">Уходя, лучше отправлять компьютер в сон: он просыпается надёжнее, и Phenix сразу на связи. После полного выключения Phenix запустится только после входа в Windows.</span>
  </div>`);
}
function wakeCard() {
  const on = wakeOn();
  return `<button class="btn pri spring press" data-act="wake" ${on || WAKE.busy ? 'disabled' : ''}>${on ? 'Сигнал отправлен, жду компьютер…' : WAKE.busy ? 'Отправляю сигнал…' : 'Включить компьютер'}</button>
  ${WAKE.msg ? `<p class="hint" role="status">${WAKE.msg}</p>` : ''}${WAKE.help ? wakeHelp() : ''}
  ${N.wakeHomeSet ? `<button class="btn spring press" data-act="wakehome">${homeAddr() ? 'Включение не из дома: настроено' : 'Настроить включение не из дома'}</button>` : ''}`;
}
function wakeStop(msg, help) { clearTimeout(wakeT); clearTimeout(wakeB); Object.assign(WAKE, { until: 0, msg: msg || '', help: !!help, busy: false }); }
function wakeGo() {
  if (WAKE.busy || wakeOn()) return;
  vib(20); Object.assign(WAKE, { busy: true, msg: '', help: false }); render();
  clearTimeout(wakeB); wakeB = setTimeout(() => { if (WAKE.busy) { wakeStop('Не получилось отправить сигнал. Попробуйте ещё раз.'); if (L.view === 'setup') render(); } }, 12000);
  N.wake();
}
function wakeEvent(r) {
  if (L.online) return wakeStop();
  if (r === 'busy') return;                 // уже отправляем: ответ придёт на первое нажатие
  clearTimeout(wakeB); WAKE.busy = false;
  if (r === 'sent' || r === 'remote' || r === 'away') {
    clearTimeout(wakeT);
    Object.assign(WAKE, { until: Date.now() + 120000, help: false, msg: r === 'away'
      ? 'Похоже, вы не дома. Отсюда компьютер включится, только если заранее настроить включение не из дома.'
      : (r === 'remote' ? 'Сигнал ушёл через интернет на домашний роутер. ' : '') + 'Обычно это занимает около минуты. Если Windows спросит пароль, войдите: Phenix запускается после входа.' });
    wakeT = setTimeout(() => { wakeStop('Компьютер не вышел на связь за 2 минуты.', true); if (L.view === 'setup') render(); }, 120000);
  } else wakeStop(r === 'nowifi' ? 'Подключите телефон к домашнему Wi‑Fi. Чтобы включать через мобильный интернет, настройте включение не из дома.' : r === 'nohome' ? 'Домашний адрес не найден. Проверьте интернет на телефоне и адрес в настройке «Включение не из дома».' : 'Телефон ещё не знает адрес компьютера. Включите компьютер один раз сами и дождитесь связи.');
  if (L.view === 'setup') render();
}

// ---------- разрешения: просим после подключения, по одному ----------
function permCard(later) {
  const P = L.perms, miss = [!P.notif, !P.bat].filter(Boolean).length;
  if (!miss || !N.batteryFix || (later && localStorage.getItem('phenix.perm') === 'later')) return '';
  const row = (ok, cur, n, b, t) => `<div class="step ${ok ? 'ok' : cur ? 'cur' : ''}" style="align-items:flex-start"><b>${ok ? `<span style="color:#07140C;display:flex">${svg(I.check, 14, 3)}</span>` : n}</b><span><span style="display:block;color:var(--text);font-weight:600">${b}</span>${t}</span></div>`;
  return `<div class="card" style="display:flex;flex-direction:column;gap:12px"><b style="font-size:17px">${miss === 2 ? 'Осталось два разрешения' : 'Осталось одно разрешение'}</b>
   ${row(P.notif, !P.notif, 1, 'Уведомления', 'Чтобы видеть полученные файлы и находить телефон с компьютера.')}
   ${row(P.bat, P.notif && !P.bat, 2, 'Работа в фоне', 'Чтобы связь не пропадала, когда экран выключен.')}
   <button class="btn pri spring press" data-act="${P.notif ? 'permbat' : 'notiffix'}">${P.notif ? 'Разрешить работу в фоне' : 'Разрешить уведомления'}</button>
   ${later ? '<button class="btn spring press" data-act="permlater" style="background:var(--chip)">Не сейчас</button>' : ''}</div>`;
}

function vSetup() {
  if (L.paired && L.notPaired) return `<h1>Компьютер не узнаёт телефон</h1>
  <p class="hint" style="font-size:15px">Код устарел или этот телефон удалили из подключённых. Откройте Phenix на ПК → «Подключить телефон» и отсканируйте QR или введите код.</p>
  <button class="btn pri spring press" data-act="pair">Сканировать QR-код</button>
  <button class="btn spring press" data-act="code">Ввести код</button>${L.view === 'setup' ? updCard() : ''}`;
  const can = L.paired && !!(N.canWake && N.canWake());
  return `<h1>${wakeOn() ? 'Включаю компьютер…' : L.paired ? 'Ищу компьютер…' : 'Подключите компьютер'}</h1>
  <p class="hint" style="font-size:15px">${L.paired ? 'Телефон и компьютер помнят друг друга — связь вернётся сама, когда компьютер включится. Если он уже включён, проверьте, что на нём запущен Phenix (значок у часов).' : '1. На компьютере откройте <b style="color:var(--text);user-select:text;overflow-wrap:anywhere">github.com/rasp3062-design/phenix/releases</b> и установите Phenix-Setup.exe.<br>2. Отсканируйте здесь QR-код, который покажет компьютер.'}</p>
  ${can ? wakeCard() : L.paired && N.canWake ? '<div class="card hint" style="margin:0">Включать компьютер отсюда пока нельзя. Обновите Phenix на компьютере и один раз подключитесь к нему — кнопка появится сама.</div>' : ''}
  <button class="btn ${can ? '' : 'pri '}spring press" data-act="pair">${L.paired ? 'Подключить заново (QR)' : 'Сканировать QR-код'}</button>
  <button class="btn spring press" data-act="code">Ввести код</button>${L.view === 'setup' ? updCard() : ''}`;
}

// ---------- вход по коду ----------
const CODE = { val: '', msg: '', busy: false, bad: false };
function vCode() {
  return `<h1>Вход по коду</h1>
  <p class="hint" style="font-size:15px">На компьютере откройте Phenix → «Подключить телефон»: рядом с QR-кодом показан код из 6 цифр. Телефон и компьютер должны быть в одной сети Wi‑Fi.</p>
  <input id="pcode" class="codein" type="text" inputmode="numeric" autocomplete="one-time-code" maxlength="7" placeholder="000 000" value="${CODE.val}" aria-label="Код из 6 цифр" ${CODE.busy ? 'disabled' : ''}>
  <button class="btn pri spring press" data-act="codego" ${CODE.busy ? 'disabled' : ''}>${CODE.busy ? 'Подключаюсь…' : 'Подключить'}</button>
  <p class="hint" id="codeMsg" role="status" style="${CODE.bad ? 'color:var(--red,#FF5A5F)' : ''}">${CODE.msg}</p>
  <button class="btn spring press" data-act="codeback" style="background:transparent;color:var(--sub)">Назад</button>`;
}
const fmtCode = (v) => { const d = v.replace(/\D/g, '').slice(0, 6); return d.length > 3 ? d.slice(0, 3) + ' ' + d.slice(3) : d; };
document.addEventListener('input', (e) => {
  if (e.target.id === 'clipText') { L.clip = e.target.value; return; }
  if (e.target.id !== 'pcode') return;
  const f = fmtCode(e.target.value); if (f !== e.target.value) e.target.value = f;
  CODE.val = f; CODE.bad = false;
  if (f.length === 7 && !CODE.busy) codeGo();      // все 6 цифр — подключаемся сразу
});
function openCode() { Object.assign(CODE, { val: '', msg: '', busy: false, bad: false }); go('code'); setTimeout(() => { const i = $('#pcode'); if (i) i.focus(); }, 350); }
function codeGo() {
  const d = CODE.val.replace(/\D/g, '');
  if (d.length !== 6) { CODE.msg = 'Введите все 6 цифр'; CODE.bad = true; return render(); }
  CODE.busy = true; CODE.bad = false; CODE.msg = 'Ищу компьютер в сети…'; render(); vib(10);
  N.pairCode ? N.pairCode(d) : setTimeout(() => window.phenix.emit('pair_code', { ok: false, err: 'Обновите приложение' }), 300);
}

function ring(k, i) {
  const empty = k === 'none';
  return `<div><button class="ring spring press" data-pick="${i}" aria-label="${empty ? 'Пустой слот, выбрать показатель' : MET[k].name + ', выбрать другой'}">
    <svg class="r" viewBox="0 0 100 100" aria-hidden="true"><circle cx="50" cy="50" r="43" fill="none" stroke="var(--track)" stroke-width="6.5"/>
    <circle data-ring="${k}" cx="50" cy="50" r="43" fill="none" stroke="var(--accInk)" stroke-width="6.5" stroke-linecap="round" stroke-dasharray="270.2" stroke-dashoffset="270.2" transform="rotate(-90 50 50)" style="transition:stroke .4s;opacity:${empty ? 0 : 1}"/></svg>
    <span class="in">${svg(empty ? I.none : MET[k].icon, 32, 1.6)}${empty ? '' : `<span class="v" data-txt="${k}">—</span>`}</span></button>
    <div class="ringLbl">${empty ? 'Добавить' : MET[k].name}</div></div>`;
}
// облачное обновление приложения: карточка, когда на GitHub есть новая версия
const UPD = { ver: null, apk: null, p: null, err: '' };
function updCard() {
  if (!UPD.ver) return '';
  const busy = UPD.p != null && UPD.p < 1 && !UPD.err;
  return `<button class="navcard spring press" data-act="upd" ${busy ? 'disabled' : ''} style="box-shadow:inset 0 0 0 1.5px var(--accInk)"><span class="fic">${svg('M12 4v12M6 10l6 6 6-6M5 20h14')}</span><span style="flex:1"><b style="display:block;font-size:15px">Доступен Phenix ${esc(UPD.ver)}</b><span class="hint" style="margin:0">${UPD.err ? esc(UPD.err) : busy ? (UPD.apk && UPD.apk.size ? `Скачано ${(UPD.p * UPD.apk.size / 1048576).toFixed(1).replace('.', ',')} из ${(UPD.apk.size / 1048576).toFixed(1).replace('.', ',')} МБ` : 'Скачиваю — ' + Math.round(UPD.p * 100) + '%') : UPD.p === 1 ? 'Устанавливаю… Если Android спросит — нажмите «Обновить»' : 'Нажмите — Phenix скачает и установит обновление. Настройки и подключение сохранятся'}</span></span></button>`;
}
function vHome() {
  const b = MET[S.big];
  return `<h1>${esc(L.host)}</h1><div class="status"><span class="dot"></span>В сети, канал зашифрован</div>${permCard(true)}${updCard()}
  ${S.layout !== 'big' ? `<div class="card grid2" style="gap:14px 18px">${S.slots.map(ring).join('')}</div>` : ''}
  ${S.layout !== 'grid' ? `<button class="card big spring press" data-act="pickbig" aria-label="Сменить показатель большого виджета">
     <span class="ico">${svg(b.icon, 32, 1.6)}</span><span class="nm">${b.name}</span>
     <span class="swap" id="bigBox"><span style="display:flex;align-items:baseline;gap:6px"><span class="num" data-txt="${S.big}" data-raw="1">—</span><span class="unit">${b.unit}</span></span>
     <span style="display:block;font-size:15px;color:var(--sub);margin-top:6px" data-sub="${S.big}">${b.sub(L.m)}</span></span></button>` : ''}
  <p class="hint">Нажмите на виджет, чтобы выбрать, что в нём показывать</p>
  <div class="row">${[['lock', 'Блокировка', I.lock], ['file', 'Файл на ПК', I.up], ['clip', 'Буфер', I.clip]].map(([a, n, ic]) => `<button class="card spring press" style="padding:16px 6px;display:flex;flex-direction:column;align-items:center;gap:8px;font-size:13px;font-weight:600" data-act="${a}"><span style="color:var(--accInk)">${svg(ic)}</span>${n}</button>`).join('')}</div>
  <button class="navcard spring press" data-act="standby"><span class="fic">${svg(I.standby)}</span><span><b style="display:block;font-size:15px">Режим StandBy</b><span class="hint" style="margin:0">Включается сам на зарядке, если повернуть телефон</span></span></button>
  <button class="navcard spring press" data-act="pad"><span class="fic">${svg(I.pad)}</span><span><b style="display:block;font-size:15px">Саундпад</b><span class="hint" style="margin:0">Свои звуки по нажатию</span></span></button>`;
}

function vFiles() {
  const wait = N.waiting ? N.waiting() : 0;
  return `<h1>Файлы</h1>
  ${L.online ? '' : `<div class="card hint" style="margin:0" role="status">${L.paired ? 'Компьютер не на связи. Файлы уйдут, когда он появится.' : 'Сначала подключите компьютер на главном экране.'}</div>`}
  <button class="btn pri spring press" data-act="file" ${L.online || L.paired ? '' : 'disabled'}>Отправить файл на компьютер</button>
  ${wait ? `<p class="hint" role="status">${L.online ? 'Отправляются' : 'Ждут отправки'}: ${wait}</p>` : ''}
  <div class="label">С компьютера. Сохраняются в «Загрузки → Phenix»</div>
  <div class="card" style="padding:6px 18px">${L.files.length ? L.files.slice(0, 30).map((f, i) => `<button class="file" data-open="${i}"><span class="fic">${svg(I.doc, 20)}</span><span style="flex:1;min-width:0"><b style="display:block;font-size:15px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap">${esc(f.name)}</b><span class="hint" style="margin:0">${(f.size / 1024 / 1024).toFixed(1).replace('.', ',')} МБ</span></span></button>`).join('') : '<p class="hint" style="padding:12px 0">Здесь появятся файлы с компьютера. Отправьте файл из окна Phenix на ПК — кнопка «Отправить файл» или перетащите его в окно.</p>'}</div>
  <div class="label">Буфер обмена</div>
  <div class="card" style="display:flex;flex-direction:column;gap:10px"><textarea id="clipText" placeholder="Текст для компьютера" aria-label="Текст для компьютера">${esc(L.clip || '')}</textarea><button class="btn spring press" data-act="clipSend" style="background:var(--chip)">Отправить текст на компьютер</button></div>`;
}

const REMOTE = [
  { id: 'lock', name: 'Заблокировать', hint: 'Нажмите', ic: I.lock },
  { id: 'sleep', name: 'Сон', hint: 'Нажмите', ic: I.moon },
  { id: 'restart', name: 'Перезагрузить', hint: 'Удерживайте 1 секунду', ic: I.restart, hold: 1 },
  { id: 'shutdown', name: 'Выключить', hint: 'Удерживайте 1 секунду', ic: I.power, hold: 1 }
];
const MKEYS = [['prev', 'Предыдущий трек', 'M6 6v12M18 6l-9 6 9 6z'], ['play', 'Пауза или воспроизведение', 'M7 5l10 7-10 7zM19 5v14'], ['next', 'Следующий трек', 'M18 6v12M6 6l9 6-9 6z'],
  ['voldown', 'Тише', 'M4 9h4l5-4v14l-5-4H4zM16 12h5'], ['mute', 'Без звука', 'M4 9h4l5-4v14l-5-4H4zM16 9l5 6M21 9l-5 6'], ['volup', 'Громче', 'M4 9h4l5-4v14l-5-4H4zM16 12h5M18.5 9.5v5']];
function vRemote() {
  const op = L.op;
  const steps = !op ? '' : (op.kind === 'restart'
    ? ['Команда отправлена', 'Компьютер подтвердил получение', 'Перезагружается, связь вернётся сама', 'Перезагрузка завершена, снова на связи']
    : ['Команда отправлена', 'Компьютер подтвердил получение', 'Завершает работу через 15 секунд', 'Компьютер выключен'])
    .map((t, i) => { const cls = op.err && i === op.step ? 'bad' : i < op.step || (i === 3 && op.step >= 3) ? 'ok' : i === op.step ? 'cur' : '';
      return `<div class="step ${cls}"><b>${cls === 'ok' ? `<span style="color:#07140C">${svg(I.check, 14, 3)}</span>` : ''}</b>${i === op.step && op.err ? 'Не выполнено: ' + esc(op.err) : t}</div>`; }).join('');
  return `<h1>Пульт</h1><div class="grid2">${REMOTE.map((r) => `<button class="cmd spring" data-cmd="${r.id}" ${r.hold ? 'data-hold="1"' : ''}>
    <span class="fill" style="background:${r.hold ? 'var(--red)' : 'var(--acc)'}"></span>
    <span class="ic" style="background:${hexA(r.hold ? '#FF5A5F' : S.accent, .15)};color:${r.hold ? 'var(--red)' : 'var(--accInk)'}">${svg(r.ic)}</span>
    <span><b style="display:block;font-size:16px">${r.name}</b><span style="font-size:12px;color:var(--sub)">${r.hint}</span></span></button>`).join('')}</div>
  ${op ? `<div class="card" style="display:flex;flex-direction:column;gap:12px" role="status"><b>${op.kind === 'restart' ? 'Перезагрузка компьютера' : 'Выключение компьютера'}</b>${steps}${op.step === 2 && !op.down && !op.err ? `<button class="btn spring press" data-act="cancel" style="background:var(--chip)">Отменить ${op.kind === 'restart' ? 'перезагрузку' : 'выключение'}</button>` : ''}</div>` : ''}
  ${N.canWake && N.canWake() && N.wakeHomeSet ? `<button class="navcard spring press" data-act="wakehome"><span class="fic">${svg(I.power)}</span><span style="flex:1"><b style="display:block;font-size:15px">Включение не из дома</b><span class="hint" style="margin:0">${homeAddr() ? 'Настроено: ' + esc(homeAddr()) : 'Настройте заранее, пока вы дома'}</span></span></button>` : ''}
  <div class="card" style="display:flex;flex-direction:column;gap:12px"><b style="font-size:16px">Музыка и громкость компьютера</b>
   <div class="keys">${MKEYS.map(([k, n, ic]) => `<button class="spring press" data-key="${k}" aria-label="${n}">${svg(ic, 22)}</button>`).join('')}</div>
   <span class="hint" style="margin:0">Работает в любом плеере, браузере, YouTube и Spotify на ПК</span></div>
  <h2 style="margin:10px 0 0;font-size:20px">Компьютер и телефон</h2>
  <button class="navcard spring press" data-act="pcscreen"><span class="fic">${svg(I.monitor)}</span><span style="flex:1"><b style="display:block;font-size:15px">Экран компьютера</b><span class="hint" style="margin:0">Смотреть и управлять пальцем</span></span></button>
  ${[['cam', 'Камера для ПК', 'В программах выберите «Phenix Camera»', I.cam], ['mic', 'Микрофон для ПК', 'В программах выберите «CABLE Output»', I.mic], ['mirror', 'Мой экран на ПК', 'Экран телефона в окне Phenix на компьютере', I.phone]]
    .map(([k, n, h, ic]) => { const on = L.media[k]; return `<button class="navcard spring press" data-media="${k}" aria-pressed="${on}"><span class="fic">${svg(ic)}</span><span style="flex:1;min-width:0"><b style="display:block;font-size:15px">${n}</b><span class="hint" style="margin:0">${on ? 'Включено' : h}</span></span>
      <span style="flex:none;width:46px;height:28px;border-radius:14px;background:${on ? 'var(--acc)' : 'var(--track)'};position:relative;transition:background .3s"><i style="position:absolute;top:3px;left:${on ? 21 : 3}px;width:22px;height:22px;border-radius:50%;background:#fff;transition:left .35s cubic-bezier(.34,1.56,.64,1)"></i></span></button>`; }).join('')}
  <button class="navcard spring press" data-act="access"><span class="fic">${svg(I.hand)}</span><span style="flex:1"><b style="display:block;font-size:15px">Управление телефоном с ПК</b><span class="hint" style="margin:0">${L.media.access ? 'Включено: с компьютера можно нажимать на экран' : 'Включите «Управление Phenix» в специальных возможностях. Если пункт серый — в «О приложении» нажмите ⋮ → «Разрешить ограниченные настройки»'}</span></span></button>`;
}

function vDesign() {
  const I_ = L.isl, M = I_.mode || (I_.on === false ? 'off' : 'auto'), on = M !== 'off';
  const ownNote = I_.own ? (I_.allowed ? 'капсула Phenix у камеры' : 'капсуле Phenix нужно разрешение «Поверх других приложений»') : '';
  const now = !on ? 'Остров выключен' : 'Сейчас: ' + [I_.sys ? 'системный остров HyperOS' : '', ownNote].filter(Boolean).join(' + ');
  const MODES = [['auto', 'Авто'], ['system', 'HyperOS'], ['own', 'Phenix'], ['both', 'Оба'], ['off', 'Выкл']];
  return `<h1>Оформление</h1>
  <div class="card" style="display:flex;flex-direction:column;gap:14px">
   <span style="display:flex;justify-content:center;padding:8px 0 4px"><span class="isl-demo ${on ? 'on' : ''}"><i></i><s></s><b>38%</b></span></span>
   <span><b style="display:block;font-size:16px">Динамический остров</b><span class="hint" style="margin:0">${now}</span></span>
   <div class="chips">${MODES.map(([v, n]) => `<button class="chip spring press ${M === v ? 'sel' : ''}" data-act="islm" data-v="${v}">${n}</button>`).join('')}</div>
   ${I_.sys && I_.notif === false ? `<button class="navcard spring press" data-act="notiffix" style="background:rgba(255,90,95,.14);box-shadow:inset 0 0 0 1.5px var(--red)"><span class="fic" style="background:rgba(255,90,95,.2);color:var(--red)">${svg('M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9M10.3 21a1.9 1.9 0 0 0 3.4 0')}</span><span><b style="display:block">Уведомления Phenix выключены</b><span class="hint" style="margin:0">Без них остров HyperOS не появится. Нажмите, чтобы включить</span></span></button>` : ''}
   ${I_.own && !I_.allowed && N.overlayFix ? `<button class="navcard spring press" data-act="overlay" style="background:var(--chip)"><span class="fic">${svg(I.phone)}</span><span><b style="display:block">Разрешить показ поверх приложений</b><span class="hint" style="margin:0">Без этого капсула Phenix не появится</span></span></button>` : ''}
   <div class="chips"><button class="chip spring press" data-act="isledit">Изменить остров</button><button class="chip spring press" data-act="islbtns">Изменить кнопки</button></div>
   <span class="hint" style="margin:0">Остров показывает события компьютера, когда вы в других приложениях. Внутри Phenix его нет. «Авто» — подходящий для вашего телефона, «HyperOS» — системный остров Xiaomi, «Phenix» — капсула у камеры на любом телефоне.${I_.hyper ? '<br>' + I_.hyper : ''}</span>
  </div>
  ${permCard(false)}${designGroups()}
  <button class="navcard spring press" data-act="sbedit"><span class="fic">${svg(I.standby)}</span><span style="flex:1"><b style="display:block">Изменить StandBy</b><span class="hint" style="margin:0">Шаблоны, виджеты, цвета, фото, защита от выгорания</span></span></button>
  <button class="navcard spring press" data-act="standby"><span class="fic">${svg(I.standby)}</span><span><b style="display:block">Открыть StandBy</b><span class="hint" style="margin:0">Включается и сам на зарядке, если повернуть телефон</span></span></button>
  <button class="navcard spring press" data-act="code"><span class="fic">${svg(I.qr)}</span><span><b style="display:block">Подключить по коду</b><span class="hint" style="margin:0">6 цифр с экрана Phenix на компьютере</span></span></button>
  <button class="navcard spring press" data-act="pair"><span class="fic">${svg(I.qr)}</span><span><b style="display:block">Подключить другой компьютер</b><span class="hint" style="margin:0">Сканировать новый QR-код</span></span></button>
  ${updCard()}<button class="navcard spring press" data-act="updcheck"><span class="fic">${svg('M20 11a8 8 0 1 0-2.3 5.7M20 4v7h-7')}</span><span><b style="display:block">Проверить обновления</b><span class="hint" style="margin:0">Сейчас Phenix ${esc(N.appVersion ? N.appVersion() : '')}</span></span></button>
  <button class="btn spring press" data-act="reset" style="background:transparent;color:var(--sub)">Сбросить оформление</button>`;
}


// ---------- «Изменить остров» и «Изменить кнопки» ----------
const IBTN = { lock: 'Блок', sleep: 'Сон', screen: 'Экран', open: 'Phenix', play: 'Пауза', next: 'Дальше', mute: 'Звук', pad: 'Звуки' };
const IBTN_HINT = { lock: 'Заблокировать ПК', sleep: 'Отправить ПК в сон', screen: 'Открыть экран ПК', open: 'Открыть Phenix', play: 'Музыка на ПК: пауза или воспроизведение', next: 'Следующий трек на ПК', mute: 'Выключить или включить звук ПК', pad: 'Открыть саундпад' };
const ICOL = ['#2BD96B', '#0A84FF', '#64D2FF', '#BF5AF2', '#FF375F', '#FF9F0A', '#FFD60A', '#F5F5F7'];
const ISHOW = [['cpu', 'Загрузка CPU'], ['ram', 'Память'], ['temp', 'Температура'], ['time', 'Время'], ['none', 'Ничего']];
function islCfg() {
  let o = {}; try { o = JSON.parse((N.islandCfg ? N.islandCfg() : localStorage.getItem('phenix.isl')) || '{}'); } catch (e) {}
  return Object.assign({ name: '', color: '#2BD96B', show: 'cpu', buttons: ['lock', 'sleep', 'screen', 'open'] }, o);
}
function islPreview(d) {
  const nm = esc(d.name.trim() || L.host), c = d.color;
  const sv = { cpu: L.m.cpu != null ? Math.round(L.m.cpu) + '%' : '24%', ram: L.m.ram != null ? Math.round(L.m.ram) + '%' : '41%', temp: L.m.temp != null ? Math.round(L.m.temp) + '°' : '52°', time: new Date().toTimeString().slice(0, 5), none: '' }[d.show];
  const ring = (v, n) => `<span><svg width="38" height="38" viewBox="0 0 38 38"><circle cx="19" cy="19" r="15" fill="none" stroke="#2F2F34" stroke-width="4"/><circle cx="19" cy="19" r="15" fill="none" stroke="${c}" stroke-width="4" stroke-linecap="round" stroke-dasharray="94.2" stroke-dashoffset="${94.2 * (1 - v / 100)}" transform="rotate(-90 19 19)"/></svg>${n}</span>`;
  return `<div class="islprev"><span class="islc"><i style="background:${c}"></i><b style="font-weight:500">${sv}</b></span>
    <div class="isle"><header><i style="background:${c}"></i>${nm}<span>на связи</span></header>
    <div class="rr">${ring(L.m.cpu ?? 24, 'CPU')}${ring(L.m.ram ?? 41, 'RAM')}${ring(L.m.disk ?? 63, 'Диск')}${ring(L.m.temp ?? 52, '°C')}</div>
    ${d.buttons.length ? `<div class="bb">${d.buttons.map((k) => `<span>${IBTN[k]}</span>`).join('')}</div>` : ''}</div></div>`;
}
function islBody(d) {
  const up = svg('M6 15l6-6 6 6', 18), dn = svg('M6 9l6 6 6-6', 18), x = svg('M6 6l12 12M18 6 6 18', 16);
  const free = Object.keys(IBTN).filter((k) => !d.buttons.includes(k));
  return `<div class="edg"><b>Название</b><input class="edin" data-e-name maxlength="24" value="${esc(d.name)}" placeholder="${esc(L.host)} — как у компьютера"></div>
    <div class="edg"><b>Цвет</b><div class="chips">${ICOL.map((c) => `<button class="sw spring press ${d.color.toUpperCase() === c ? 'sel' : ''}" data-e="col" data-v="${c}" style="background:${c}" aria-label="Цвет ${c}"></button>`).join('')}
      <label class="edcol"><input type="color" value="${d.color}" data-e-color>Свой</label></div></div>
    <div class="edg"><b>В маленьком острове</b><div class="chips">${ISHOW.map(([k, n]) => `<button class="chip spring press ${d.show === k ? 'sel' : ''}" data-e="show" data-v="${k}">${n}</button>`).join('')}</div></div>
    <div class="edg" id="edBtns"><b>Кнопки (до 4, порядок как на острове)</b>
      ${d.buttons.map((k, i) => `<div class="ord"><b>${IBTN[k]} <span class="hint" style="margin:0;font-weight:400">· ${IBTN_HINT[k]}</span></b>
        <button data-e="up" data-i="${i}" ${i ? '' : 'disabled'} aria-label="Выше">${up}</button><button data-e="dn" data-i="${i}" ${i < d.buttons.length - 1 ? '' : 'disabled'} aria-label="Ниже">${dn}</button><button data-e="rm" data-i="${i}" aria-label="Убрать">${x}</button></div>`).join('') || '<span class="hint">Кнопок нет — остров покажет только показатели</span>'}
      ${d.buttons.length < 4 ? `<div class="chips">${free.map((k) => `<button class="chip spring press" data-e="add" data-v="${k}">+ ${IBTN[k]}</button>`).join('')}</div>` : ''}
      <span class="hint">Системный остров HyperOS показывает первые 3 кнопки.</span></div>
    <button class="btn spring press" data-e="def" style="background:var(--chip)">Как было по умолчанию</button>`;
}
function islandEdit(focus) {
  Editor.open({
    title: focus === 'buttons' ? 'Кнопки острова' : 'Изменить остров', draft: islCfg(), preview: islPreview, body: islBody,
    click(t, d) {
      const a = t.dataset.e, i = +t.dataset.i; vib(6);
      if (a === 'col') d.color = t.dataset.v;
      else if (a === 'show') d.show = t.dataset.v;
      else if (a === 'add' && d.buttons.length < 4) d.buttons.push(t.dataset.v);
      else if (a === 'rm') d.buttons.splice(i, 1);
      else if (a === 'up' && i > 0) [d.buttons[i - 1], d.buttons[i]] = [d.buttons[i], d.buttons[i - 1]];
      else if (a === 'dn' && i < d.buttons.length - 1) [d.buttons[i + 1], d.buttons[i]] = [d.buttons[i], d.buttons[i + 1]];
      else if (a === 'def') Object.assign(d, { name: '', color: '#2BD96B', show: 'cpu', buttons: ['lock', 'sleep', 'screen', 'open'] });
      else return;
      return 'all';
    },
    input(t, d) { if (t.dataset.eName != null) { d.name = t.value; return 'prev'; } if (t.dataset.eColor != null) { d.color = t.value.toUpperCase(); return 'prev'; } },
    change(t, d) { if (t.dataset.eColor != null) return 'body'; },
    save(d) { d.name = d.name.trim(); const j = JSON.stringify(d); if (N.islandCfgSet) N.islandCfgSet(j); else localStorage.setItem('phenix.isl', j); island('Остров сохранён'); }
  });
  if (focus === 'buttons') setTimeout(() => { const b = document.getElementById('edBtns'); b && b.scrollIntoView({ behavior: 'smooth', block: 'start' }); }, 120);
}

// ---------- выбор показателя ----------
let pickFor = null;
function sheet(html) { $('#sheet').innerHTML = `<div class="grab"></div>${html}`; $('#sheet').classList.add('on'); $('#scrim').classList.add('on'); }
// «Управление Phenix»: Android 13+ прячет спец. возможности от приложений не из магазина — ведём по шагам
function accessGuide() {
  const r = N.restricted ? N.restricted() : 'unknown', free = r === 'no';
  sheet(`<div style="display:flex;flex-direction:column;gap:14px;padding:0 4px">
   <b style="font-size:19px">Управление телефоном с ПК</b>
   <span class="hint" style="margin:0">Android защищает этот доступ у приложений, установленных не из магазина, и пишет «Доступ для приложения запрещён». Снять защиту можете только вы — это 2 шага.</span>
   <div class="step ${free ? 'ok' : 'cur'}" style="align-items:flex-start"><b>${free ? svg('M5 12l5 5 9-10', 14) : '1'}</b><span><span style="display:block;color:var(--text);font-weight:600">Разрешите ограниченные настройки</span>${free ? 'Уже разрешено' : 'Откроются «Сведения о приложении» Phenix: нажмите ⋮ вверху справа → «Разрешить ограниченные настройки» и подтвердите. Если такого пункта нет — сначала сделайте шаг 2 (появится окно «Доступ запрещён»), закройте его и вернитесь сюда.'}</span></div>
   ${free ? '' : '<button class="btn spring press" data-act="acc1" style="background:var(--chip)">Открыть сведения о Phenix</button>'}
   <div class="step ${free ? 'cur' : ''}" style="align-items:flex-start"><b>2</b><span><span style="display:block;color:var(--text);font-weight:600">Включите «Управление Phenix»</span>Спец. возможности → Скачанные приложения → Управление Phenix → включить.</span></div>
   <button class="btn spring press ${free ? 'pri' : ''}" data-act="acc2" style="${free ? '' : 'background:var(--chip)'}">Открыть спец. возможности</button>
  </div>`);
}
function closeSheet() { $('#sheet').classList.remove('on'); $('#scrim').classList.remove('on'); pickFor = null; }
function picker(slot) {
  pickFor = slot;
  const cur = slot === 'big' ? S.big : S.slots[slot];
  const keys = slot === 'big' ? ORDER : ORDER.concat(['none']);
  sheet(`<div style="font-size:17px;font-weight:600;padding:0 6px 12px">${slot === 'big' ? 'Что показывать в большом виджете' : 'Что показывать в кольце'}</div>
   <div class="grid2" style="gap:8px">${keys.map((k) => { const n = k === 'none' ? 'Пусто' : MET[k].name, mm = k === 'none' ? { txt: 'Убрать' } : metric(k);
     return `<button class="opt spring press ${k === cur ? 'sel' : ''}" data-choose="${k}"><span style="color:var(--accInk)">${svg(k === 'none' ? I.none : MET[k].icon)}</span><span><b style="display:block;font-size:14px;font-weight:500">${n}</b><span style="font-size:12px;color:var(--sub)">${mm.txt}</span></span></button>`; }).join('')}</div>`);
}

// ---------- плавные числа и кольца ----------
let raf;
function live(force) {
  cancelAnimationFrame(raf);
  const step = () => {
    let moving = false;
    for (const k of ORDER) {
      const t = MET[k].v(L.m);
      if (t == null) { L.shown[k] = null; continue; }
      if (L.shown[k] == null) L.shown[k] = t;
      const d = t - L.shown[k];
      if (Math.abs(d) > .05) { L.shown[k] += d * .12; moving = true; } else L.shown[k] = t;
    }
    document.querySelectorAll('[data-ring]').forEach((c) => { const k = c.dataset.ring; if (k === 'none') return; const mm = metric(k); c.setAttribute('stroke-dashoffset', 270.2 * (1 - mm.pct)); c.setAttribute('stroke', mm.bad ? 'var(--red)' : 'var(--accInk)'); });
    document.querySelectorAll('[data-txt]').forEach((e) => { const mm = metric(e.dataset.txt); e.textContent = e.dataset.raw ? (mm.has ? mm.v : '—') : mm.txt; if (e.dataset.raw) e.style.color = mm.bad ? 'var(--red)' : ''; });
    document.querySelectorAll('[data-sub]').forEach((e) => { e.textContent = MET[e.dataset.sub].sub(L.m); });
    if (moving || force) raf = requestAnimationFrame(step);
    force = false;
  };
  raf = requestAnimationFrame(step);
}

// ---------- нажатия ----------
document.addEventListener('click', (e) => {
  const t = e.target.closest('[data-go],[data-act],[data-set],[data-pick],[data-choose],[data-open],[data-cmd],[data-media],[data-key]');
  if (!t) return;
  if (t.dataset.key) { if (!L.online) return island('Компьютер не на связи'); vib(8); N.input(JSON.stringify({ k: 'key', key: t.dataset.key })); return; }
  if (t.dataset.go) return go(t.dataset.go);
  if (t.dataset.set) { S[t.dataset.set] = JSON.parse(t.dataset.val); save(); applyTheme(); vib(6); return render(); }
  if (t.dataset.pick != null) return picker(+t.dataset.pick);
  if (t.dataset.choose) {
    const k = t.dataset.choose, slot = pickFor;
    if (slot === 'big') S.big = k; else S.slots[slot] = k;
    save(); closeSheet(); vib(10);
    if (slot === 'big') { const b = $('#bigBox'); b && b.classList.add('out'); setTimeout(render, 180); } else render();
    return;
  }
  if (t.dataset.open != null) { const f = L.files[+t.dataset.open]; if (f) N.openFile(f.path); return; }
  if (t.dataset.cmd && !t.dataset.hold) { send(t.dataset.cmd); return; }
  if (t.dataset.media) { const k = t.dataset.media, on = !L.media[k]; vib(10); N.media(k, on); if (!on) { L.media[k] = false; render(); } return; }
  const a = t.dataset.act;
  if (a === 'pair') N.pair();
  else if (a === 'wake') wakeGo();
  else if (a === 'wakehome') wakeSheet();
  else if (a === 'wakesave') {
    if (N.wakeHomeSet($('#wakeHome').value)) { const h = homeAddr(); closeSheet(); render(); island(h ? 'Сохранено: ' + h : 'Включение только из дома'); }
    else { const m = $('#wakeHomeMsg'); m.hidden = false; m.textContent = 'Не похоже на адрес. Пример: myhome.ddns.net:40009'; $('#wakeHome').focus(); vib(30); }
  }
  else if (a === 'code') openCode();
  else if (a === 'codego') codeGo();
  else if (a === 'codeback') go(L.online ? 'design' : 'setup');
  else if (a === 'pickbig') picker('big');
  else if (a === 'file') N.pickFile();
  else if (a === 'clip') N.sendClip('');
  else if (a === 'clipSend') { const v = $('#clipText').value; if (v.trim()) N.sendClip(v); else island('Сначала введите текст'); }
  else if (a === 'lock') send('lock');
  else if (a === 'cancel') send('cancel');
  else if (a === 'standby') Standby.open(ctx);
  else if (a === 'sbedit') Standby.edit(ctx);
  else if (a === 'isledit') islandEdit();
  else if (a === 'islbtns') islandEdit('buttons');
  else if (a === 'pad') Soundpad.open(ctx);
  else if (a === 'pcscreen') PcScreen.open(ctx);
  else if (a === 'islm') { const m = t.dataset.v; L.isl.mode = m; L.isl.on = m !== 'off'; if (N.islandMode) N.islandMode(m); else N.island(m !== 'off'); vib(10); render(); }
  else if (a === 'permbat') N.batteryFix();
  else if (a === 'permlater') { localStorage.setItem('phenix.perm', 'later'); render(); island('Разрешения можно дать позже в «Оформлении»', 3500); }
  else if (a === 'overlay') N.overlayFix();
  else if (a === 'notiffix') N.notifFix && N.notifFix();
  else if (a === 'access') { if (L.media.access) island('Управление уже включено'); else accessGuide(); }
  else if (a === 'acc1') N.appInfo();
  else if (a === 'acc2') { closeSheet(); N.accessOpen(); }
  else if (a === 'upd') { if (UPD.apk && N.updateApk) { UPD.p = 0; UPD.err = ''; render(); N.updateApk(JSON.stringify(UPD.apk)); } }
  else if (a === 'updcheck') { if (N.updateCheck) { UPD.err = ''; UPD.asked = true; N.updateCheck(); island('Проверяю обновления…'); } }
  else if (a === 'reset') { Object.assign(S, DEF); save(); applyTheme(); render(); island('Оформление сброшено'); }
});
$('#scrim').addEventListener('click', closeSheet);

// удержание для перезагрузки и выключения
let holdT, holdAt;
document.addEventListener('pointerdown', (e) => {
  const t = e.target.closest('[data-hold]'); if (!t) return;
  t.classList.add('hold'); vib(10); holdAt = [e.clientX, e.clientY];
  holdT = setTimeout(() => { t.classList.remove('hold'); vib(30); send(t.dataset.cmd); }, 1000);
});
const stopHold = () => { clearTimeout(holdT); holdAt = null; document.querySelectorAll('.cmd.hold').forEach((x) => x.classList.remove('hold')); };
document.addEventListener('pointermove', (e) => { if (holdAt && Math.hypot(e.clientX - holdAt[0], e.clientY - holdAt[1]) > 24) stopHold(); });   // палец увели — передумали
document.addEventListener('pointerup', stopHold); document.addEventListener('pointercancel', stopHold);

const NAMES = { lock: 'Блокировка', sleep: 'Сон', restart: 'Перезагрузка', shutdown: 'Выключение', cancel: 'Отмена' };
function send(a) {
  const id = N.cmd(a);
  if (a === 'restart' || a === 'shutdown') { L.op = { id, kind: a, step: 0 }; if (L.view === 'remote') render(); }
  if (a !== 'cancel') island(NAMES[a] + ': отправлено');
}

// ---------- события от приложения ----------
const ctx = { N, S: () => S, L, island, vib, svg, I, esc, hexA, back: () => { N.orient('user'); render(); } };
/** Добавить файлы с ПК в список (новые — первыми). Без списка — забрать у приложения те, что пришли, пока экран был закрыт. */
function addFiles(list) {
  if (!list) { try { list = JSON.parse(N.files ? N.files() : '[]'); } catch { list = []; } }
  const have = new Set(L.files.map((f) => f.path)), add = list.filter((f) => !have.has(f.path));
  if (!add.length) return;
  L.files = [...add.map((f) => ({ name: f.name, size: f.size || 0, path: f.path, from: f.from || 'с компьютера' })), ...L.files].slice(0, 50);
  localStorage.setItem('phenix.files', JSON.stringify(L.files));
}
window.phenix = {
  emit(type, d) {
    if (type === 'update') {   // от GitHub или от компьютера
      const vt = (v) => String(v || '0').replace(/^v/, '').split('.').map((x) => +x || 0), cur = vt(N.appVersion ? N.appVersion() : '0.0.0');
      const newer = (v) => { const t = vt(v); if (cur.slice(0, 3).every((x) => !x)) return false; for (let i = 0; i < 3; i++) if ((t[i] || 0) !== (cur[i] || 0)) return (t[i] || 0) > (cur[i] || 0); return false; };
      if (d.ver && d.apk && newer(d.ver)) { const was = UPD.ver; Object.assign(UPD, { ver: d.ver, apk: d.apk }); if (!was) island('Доступен Phenix ' + d.ver); }
      else if (UPD.asked) island(d.err || 'У вас последняя версия');
      UPD.asked = false; render(); return;
    }
    if (type === 'update_prog') { if (d.err) { UPD.err = d.err; UPD.p = null; } else UPD.p = d.p; if (['home', 'design', 'setup'].includes(L.view)) render(); return; }
    if (type === 'init') { addFiles(); L.paired = d.paired; L.online = d.online; if (d.host) L.host = d.host; render(); }
    else if (type === 'status') {
      const was = L.online; L.online = !!d.online; if (d.host) L.host = d.host;
      if (d.json) L.m = JSON.parse(d.json);
      if (L.online) { L.paired = true; L.notPaired = false; wakeStop(); }
      if (was !== L.online) {
        const off = L.op && L.op.kind === 'shutdown' && L.op.step >= 2;      // выключали сами: это не обрыв, и после включения карточка не нужна
        if (off) L.op = null;
        render(); island(L.online ? L.host + ' на связи' : off ? 'Компьютер выключен' : 'Компьютер отключился');
      }
      else live();
      Standby.update && Standby.update(L);
    }
    else if (type === 'wake') wakeEvent(d.r);
    else if (type === 'paired') { wakeStop(); L.paired = true; L.notPaired = false; render(); }
    else if (type === 'link') { const np = d.err === 'notpaired'; if (np !== !!L.notPaired) { L.notPaired = np; if (!L.online) render(); } }
    else if (type === 'clip') { L.clip = d.text; const ta = $('#clipText'); if (ta) ta.value = d.text; island('Буфер с ПК получен'); }
    else if (type === 'file') {
      addFiles([d]);
      island('Файл: ' + d.name, 3500); if (L.view === 'files') render();
    }
    else if (type === 'sending') { island(L.online ? (d.n > 1 ? 'Отправляю файлов: ' + d.n : 'Отправляю: ' + d.name) : (d.n > 1 ? 'Файлов ждут компьютер: ' + d.n : 'Файл ждёт компьютер: ' + d.name), 3000); if (L.view === 'files') render(); }
    else if (type === 'sent') { island('Отправлено: ' + d.name, 3000); if (L.view === 'files') render(); }
    else if (type === 'send_fail') { island('Не отправлен: ' + d.name + '. Попробуйте ещё раз', 5000); if (L.view === 'files') render(); }
    else if (type === 'clip_sent') island(!d.ok ? 'Сначала скопируйте текст' : L.online ? 'Текст отправлен на компьютер' : 'Компьютер не на связи. Текст уйдёт, когда он появится', 3000);
    else if (type === 'perms') { L.perms = d; if (['home', 'design'].includes(L.view)) render(); }
    else if (type === 'cmd') {
      const a = d.a, op = L.op;
      if (a === 'cancel') {
        if (d.stage === 'done') { const k = op && op.kind; L.op = null; if (L.view === 'remote') render(); island(k === 'restart' ? 'Перезагрузка отменена' : 'Выключение отменено', 3500); }
        else if (d.stage === 'failed') island('Компьютер и так не выключается', 3500);
        return;
      }
      if (op && (d.id === op.id || (d.stage === 'done' && a === op.kind))) {
        op.step = { accepted: 1, scheduled: 2, going_down: 2, done: 3 }[d.stage] ?? op.step;
        if (d.stage === 'going_down') op.down = true;
        if (d.stage === 'failed') op.err = d.err || 'ошибка';
        if (L.view === 'remote') render();
      }
      const msg = { accepted: `${NAMES[a] || 'Команда'}: компьютер получил`, scheduled: `${NAMES[a]} через 15 секунд`, going_down: a === 'restart' ? 'Перезагружается, связь вернётся сама' : 'Компьютер выключается',
        done: a === 'restart' ? 'Перезагрузка завершена' : a === 'shutdown' ? 'Компьютер выключен' : `${NAMES[a] || 'Команда'}: выполнено`, failed: `${NAMES[a] || 'Команда'} не выполнена: ${d.err || ''}` }[d.stage];
      if (msg) island(msg, 3500);
    }
    else if (type === 'phone') { L.phone = d; autoStandby(); Standby.update && Standby.update(L); }
    else if (type === 'media') { L.media = Object.assign(L.media, d); if (L.view === 'remote') render(); }
    else if (type === 'toast') island(d.text, 3500);
    else if (type === 'island') { L.isl = d; if (L.view === 'design') render(); }
    else if (type === 'open') { if (d.view === 'pcscreen' && L.online) PcScreen.open(ctx); else if (d.view === 'pad') Soundpad.open(ctx); else if (d.view === 'code') openCode(); else if (d.view === 'files') go('files'); }
    else if (type === 'cam' && d.err) island('Камера: ' + d.err, 4500);
    else if (type === 'mic' && d.err) island(d.err, 5000);
    else if (type === 'pad_has' || type === 'pad_err' || type === 'audio_devs') Soundpad.event(type, d);
    else if (type === 'pair_code') {
      CODE.busy = false;
      if (d.ok) { CODE.msg = ''; L.paired = true; go(L.online ? 'home' : 'setup'); island('Код принят — подключаюсь', 3000); }
      else { CODE.msg = d.err || 'Не получилось'; CODE.bad = true; vib(30); if (L.view === 'code') render(); }
    }
    else if (type === 'back' && L.view === 'code') go(L.online ? 'design' : 'setup');
    else if (type === 'back') { if (Editor.isOpen()) Editor.back(); else if (PcScreen.isOpen()) PcScreen.close(); else if (Standby.isOpen()) Standby.close(); else if (Soundpad.isOpen()) Soundpad.close(); else if ($('#sheet').classList.contains('on')) closeSheet(); else if (!['home', 'setup'].includes(L.view)) go('home'); else N.exit && N.exit(); }
  }
};

// StandBy включается сам: зарядка + телефон повёрнут горизонтально
let autoOpened = false;
function autoStandby() {
  const land = innerWidth > innerHeight;
  if (land && L.phone.charging && !Standby.isOpen() && !Soundpad.isOpen() && !PcScreen.isOpen()) { autoOpened = true; Standby.open(ctx, true); }
  else if (autoOpened && Standby.isOpen() && (!land || !L.phone.charging)) { autoOpened = false; Standby.close(); }
}
addEventListener('resize', autoStandby);

applyTheme(); render(); N.ready(); N.perms && N.perms();
setTimeout(() => N.updateCheck && N.updateCheck(), 4000);   // облачное обновление: проверка при запуске
