/* Саундпад: кнопки со звуками. Свои звуки — файлы с телефона или запись голоса; встроенные — синтезированные. */
'use strict';
const Soundpad = (() => {
  const PAL = ['#FF6FB0', '#B48CFF', '#5ED8F5', '#7CF29A', '#F7E26B', '#FFA35C', '#6FA8FF', '#5CF2CF'];
  const GRIDS = { '5x3': [5, 3], '6x4': [6, 4], '8x4': [8, 4], '8x8': [8, 8] };
  const MODES = [['once', 'Один раз'], ['hold', 'Пока держу'], ['loop', 'По кругу']];
  const SHAPES = { round: '16px', square: '6px', circle: '50%' };
  // встроенные звуки — синтез, без файлов
  const SYN = { kick: 'Бочка', snare: 'Малый', hat: 'Хэт', clap: 'Хлопок', gong: 'Гонг', bell: 'Колокольчик', chord: 'Аккорд', bass: 'Бас', rise: 'Подъём', drop: 'Падение', beep: 'Сигнал', click: 'Щелчок' };
  const startBanks = () => [{ name: 'Ударные', pads: ['kick', 'snare', 'hat', 'clap', 'bass', 'click'].map((s) => ({ name: SYN[s], syn: s, mode: 'once', vol: 100 })) },
    { name: 'Эффекты', pads: ['gong', 'bell', 'chord', 'rise', 'drop', 'beep'].map((s) => ({ name: SYN[s], syn: s, mode: 'once', vol: 100 })) }, { name: 'Мои звуки', pads: [] }];

  const P = Object.assign({ banks: startBanks(), bank: 0, grid: '6x4', shape: 'round', labels: true, glow: true, colors: 'rows', vol: 80 }, JSON.parse(localStorage.getItem('phenix.pad') || '{}'));
  const save = () => localStorage.setItem('phenix.pad', JSON.stringify(P));
  let ctx, root, open = false, edit = false, playing = {}, ac, raf;

  // ---------- хранилище своих звуков (IndexedDB) ----------
  const db = new Promise((ok) => { const r = indexedDB.open('phenix-sounds', 1); r.onupgradeneeded = () => r.result.createObjectStore('s'); r.onsuccess = () => ok(r.result); r.onerror = () => ok(null); });
  const put = async (id, blob) => { const d = await db; if (!d) return; d.transaction('s', 'readwrite').objectStore('s').put(blob, id); };
  const get = async (id) => { const d = await db; if (!d) return null; return new Promise((ok) => { const r = d.transaction('s').objectStore('s').get(id); r.onsuccess = () => ok(r.result); r.onerror = () => ok(null); }); };
  const del = async (id) => { const d = await db; if (d) d.transaction('s', 'readwrite').objectStore('s').delete(id); };

  // ---------- звук ----------
  function audio() { ac = ac || new (window.AudioContext || window.webkitAudioContext)(); if (ac.state === 'suspended') ac.resume(); return ac; }
  function synth(kind, vol) {
    const a = audio(), t = a.currentTime, g = a.createGain(), out = a.createGain();
    out.gain.value = vol; out.connect(a.destination); g.connect(out);
    const osc = (type, f) => { const o = a.createOscillator(); o.type = type; o.frequency.value = f; o.connect(g); return o; };
    const noise = (dur) => { const b = a.createBuffer(1, a.sampleRate * dur, a.sampleRate), d = b.getChannelData(0); for (let i = 0; i < d.length; i++) d[i] = Math.random() * 2 - 1; const s = a.createBufferSource(); s.buffer = b; return s; };
    const env = (peak, dur) => { g.gain.setValueAtTime(.0001, t); g.gain.exponentialRampToValueAtTime(peak, t + .005); g.gain.exponentialRampToValueAtTime(.0001, t + dur); };
    let dur = .5;
    if (kind === 'kick') { const o = osc('sine', 150); o.frequency.exponentialRampToValueAtTime(40, t + .4); env(1, .45); o.start(t); o.stop(t + .5); }
    else if (kind === 'snare' || kind === 'clap' || kind === 'hat') {
      dur = kind === 'hat' ? .08 : kind === 'clap' ? .25 : .22; const n = noise(dur), f = a.createBiquadFilter();
      f.type = kind === 'hat' ? 'highpass' : 'bandpass'; f.frequency.value = kind === 'hat' ? 7000 : kind === 'clap' ? 1500 : 1800; n.connect(f); f.connect(g);
      env(kind === 'hat' ? .5 : .9, dur); n.start(t); if (kind === 'snare') { const o = osc('triangle', 180); o.start(t); o.stop(t + .1); }
    } else if (kind === 'gong') { dur = 3; [110, 176, 237, 330].forEach((f) => { const o = osc('sine', f); o.start(t); o.stop(t + dur); }); env(.5, dur); }
    else if (kind === 'bell') { dur = 1.6; [880, 1320, 2200].forEach((f) => { const o = osc('sine', f); o.start(t); o.stop(t + dur); }); env(.35, dur); }
    else if (kind === 'chord') { dur = 1.4; [261.6, 329.6, 392, 523.3].forEach((f) => { const o = osc('triangle', f); o.start(t); o.stop(t + dur); }); env(.35, dur); }
    else if (kind === 'bass') { dur = .7; const o = osc('sawtooth', 55), f = a.createBiquadFilter(); f.type = 'lowpass'; f.frequency.value = 400; o.disconnect(); o.connect(f); f.connect(g); o.start(t); o.stop(t + dur); env(.7, dur); }
    else if (kind === 'rise' || kind === 'drop') { dur = 1.2; const o = osc('sawtooth', kind === 'rise' ? 200 : 1600); o.frequency.exponentialRampToValueAtTime(kind === 'rise' ? 1600 : 120, t + dur); o.start(t); o.stop(t + dur); env(.25, dur); }
    else if (kind === 'beep') { dur = .3; const o = osc('square', 1000); o.start(t); o.stop(t + dur); env(.2, dur); }
    else if (kind === 'click') { dur = .05; const o = osc('square', 2000); o.start(t); o.stop(t + dur); env(.4, dur); }
    return dur * 1000;
  }

  const bank = () => P.banks[P.bank] || P.banks[0];
  async function play(i, p) {
    const key = P.bank + ':' + i, vol = p.vol / 100 * P.vol / 100;
    if (p.file) {
      const blob = await get(p.file); if (!blob) { ctx.island('Файл звука не найден'); return; }
      const el = new Audio(URL.createObjectURL(blob)); el.loop = p.mode !== 'once'; el.volume = vol; el.play().catch(() => {});
      el.onended = () => { delete playing[key]; draw(); };
      playing[key] = { el, start: performance.now(), dur: 0, name: p.name, mode: p.mode };
      el.onloadedmetadata = () => { if (playing[key]) playing[key].dur = el.duration * 1000; };
    } else {
      const dur = synth(p.syn, vol);
      playing[key] = { start: performance.now(), dur, name: p.name, mode: p.mode, syn: p.syn, vol };
      if (p.mode === 'loop') playing[key].loopT = setInterval(() => synth(p.syn, vol), dur);
    }
    draw(); anim();
  }
  function stop(key) { const p = playing[key]; if (!p) return; if (p.el) p.el.pause(); clearInterval(p.loopT); delete playing[key]; }
  function stopAll() { Object.keys(playing).forEach(stop); draw(); }

  // ---------- отрисовка ----------
  function color(p, i, cols) { return p.color || (P.colors === 'rows' ? PAL[Math.floor(i / cols) % 8] : P.colors === 'one' ? '#6FA8FF' : PAL[(i * 5 + 3) % 8]); }
  function draw() {
    if (!root) return;
    const [cols, rows] = GRIDS[P.grid], n = cols * rows, b = bank();
    const names = Object.values(playing).map((p) => p.name);
    root.innerHTML = `<div style="display:flex;gap:12px;height:100%;padding:calc(env(safe-area-inset-top,0px) + 12px) 12px 12px">
     <aside style="width:220px;flex:none;display:flex;flex-direction:column;gap:10px">
      <div style="display:flex;align-items:center;gap:10px"><button data-p="close" aria-label="Назад" style="width:40px;height:40px;border-radius:20px;background:var(--card)">${ctx.svg('M15 5l-7 7 7 7', 18, 2)}</button><b style="font-size:21px">Саундпад</b></div>
      <div class="card" style="flex:1;padding:14px;display:flex;flex-direction:column;gap:8px">
       <label style="font-size:12px;color:var(--sub)">Громкость звуков ${P.vol}%<input type="range" min="0" max="100" value="${P.vol}" data-p-vol style="width:100%;accent-color:var(--acc)"></label>
       <div style="font-size:12px;color:var(--sub);line-height:1.45;margin-top:auto">Звуки играют на телефоне. Вывод в микрофон компьютера (для Discord и игр) появится в следующем обновлении.</div>
      </div>
      <div class="card" style="padding:8px 8px 8px 14px;display:flex;align-items:center;gap:8px"><span style="flex:1;min-width:0"><span style="display:block;font-size:11px;color:var(--sub)">${names.length ? 'Сейчас играет' : 'Ничего не играет'}</span><b style="font-size:13px;display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">${names.length ? ctx.esc(names.join(', ')) : 'Нажмите на кнопку'}</b></span>
       <button data-p="stop" aria-label="Остановить всё" style="width:40px;height:40px;border-radius:20px;background:${names.length ? 'var(--red)' : 'var(--chip)'};color:#111">■</button></div>
     </aside>
     <main style="flex:1;min-width:0;display:flex;flex-direction:column;gap:10px">
      <div style="display:flex;gap:6px;align-items:center"><div style="flex:1;min-width:0;display:flex;gap:6px;overflow-x:auto">${P.banks.map((bk, i) => `<button data-p-bank="${i}" style="flex:none;height:40px;padding:0 14px;border-radius:20px;font-size:13px;font-weight:600;background:${P.bank === i ? 'var(--text)' : 'var(--card)'};color:${P.bank === i ? 'var(--bg)' : 'var(--sub)'}">${ctx.esc(bk.name)}</button>`).join('')}<button data-p="addBank" aria-label="Новый набор" style="flex:none;width:40px;height:40px;border-radius:20px;background:var(--card);color:var(--sub);font-size:20px">+</button></div>
       <button data-p="new" style="height:40px;padding:0 14px;border-radius:20px;background:var(--acc);color:#07140C;font-size:13px;font-weight:700">+ Свой звук</button>
       <button data-p="edit" style="height:40px;padding:0 14px;border-radius:20px;background:${edit ? 'var(--text)' : 'var(--card)'};color:${edit ? 'var(--bg)' : 'var(--text)'};font-size:13px;font-weight:600">${edit ? 'Готово' : 'Изменить'}</button>
       <button data-p="cfg" aria-label="Вид" style="width:40px;height:40px;border-radius:20px;background:var(--card)">${ctx.svg('M4 7h10M18 7h2M4 17h4M12 17h8M16 5v4M10 15v4', 18)}</button></div>
      <div style="flex:1;min-height:0;background:#0A0A0C;border-radius:22px;padding:10px;display:grid;grid-template-columns:repeat(${cols},minmax(0,1fr));grid-template-rows:repeat(${rows},minmax(0,1fr));gap:${cols === 8 ? 5 : 8}px">
       ${Array.from({ length: n }, (_, i) => { const p = b.pads[i], key = P.bank + ':' + i, pl = playing[key];
         if (!p || !p.name) return `<button data-pad="${i}" aria-label="Добавить звук" style="border-radius:${SHAPES[P.shape]};background:#1A1A1D;color:#55555C;font-size:20px">+</button>`;
         const c = color(p, i, cols);
         return `<button data-pad="${i}" class="${edit ? 'jig' : ''}" style="position:relative;overflow:hidden;border-radius:${SHAPES[P.shape]};background:${pl ? c : c + 'D9'};color:#121214;text-align:left;padding:6px 8px;display:flex;align-items:flex-end;touch-action:none;transition:transform .3s cubic-bezier(.34,1.56,.64,1),box-shadow .25s;${pl ? `transform:scale(.97);${P.glow ? `box-shadow:0 0 0 2px #fff,0 0 24px ${c}` : ''}` : ''}"><span data-prog="${key}" style="position:absolute;left:0;top:0;bottom:0;width:0;background:rgba(255,255,255,.35)"></span>${P.labels && cols < 8 ? `<b style="position:relative;font-size:${cols >= 6 ? 12 : 14}px;line-height:1.1">${ctx.esc(p.name)}</b>` : ''}${p.mode === 'loop' && rows < 8 ? '<span style="position:absolute;top:5px;right:7px;font-size:12px">⟳</span>' : ''}</button>`; }).join('')}
      </div></main></div>
     <style>@keyframes jig{0%,100%{transform:rotate(-1.4deg)}50%{transform:rotate(1.4deg)}}.jig{animation:jig .28s ease-in-out infinite}</style>`;
  }
  function anim() {
    cancelAnimationFrame(raf);
    const f = () => {
      const now = performance.now(); let any = false;
      for (const [key, p] of Object.entries(playing)) {
        const el = root && root.querySelector(`[data-prog="${key}"]`); any = true;
        const w = p.mode !== 'once' || !p.dur ? ((now - p.start) % 1400) / 14 : Math.min(100, (now - p.start) / p.dur * 100);
        if (el) el.style.width = w + '%';
        if (!p.el && p.mode === 'once' && now - p.start > p.dur) { delete playing[key]; draw(); }
      }
      if (any) raf = requestAnimationFrame(f);
    };
    raf = requestAnimationFrame(f);
  }

  // ---------- настройка кнопки ----------
  function padSheet(i) {
    const b = bank(), old = b.pads[i], d = Object.assign({ name: '', mode: 'once', vol: 100, color: null }, old || {});
    const isNew = !old || !old.name;
    let confirm = false, fileBlob = null;
    const sheet = document.getElementById('sheet');
    const paint = () => {
      sheet.innerHTML = `<div class="grab"></div><div style="display:flex;flex-direction:column;gap:12px">
       <b style="font-size:17px">${isNew ? 'Новый звук' : 'Кнопка'}</b>
       <label style="font-size:12px;color:var(--sub)">Название кнопки<input id="pName" value="${ctx.esc(d.name)}" placeholder="Например, Аплодисменты" style="display:block;width:100%;height:44px;border-radius:12px;background:var(--chip);padding:0 12px;font-size:15px;margin-top:4px"></label>
       <div class="row"><label class="btn" style="display:flex;align-items:center;justify-content:center;background:var(--chip);font-size:13px">${d.file || fileBlob ? 'Заменить файл' : 'Выбрать файл'}<input type="file" accept="audio/*" id="pFile" style="display:none"></label>
        <button class="btn" id="pRec" style="background:var(--chip);font-size:13px">Записать голос</button></div>
       <span style="font-size:12px;color:var(--sub)" id="pInfo">${fileBlob ? 'Файл: ' + ctx.esc(fileBlob.name || 'запись') : d.file ? 'Свой звук' : d.syn ? 'Встроенный звук' : 'MP3, WAV, OGG или M4A с телефона'}</span>
       <div style="display:flex;gap:6px">${PAL.map((c) => `<button data-c="${c}" aria-label="Цвет" style="flex:1;height:34px;border-radius:10px;background:${c};box-shadow:inset 0 0 0 ${d.color === c ? '3px var(--text)' : '0 transparent'}"></button>`).join('')}</div>
       <div class="chips">${MODES.map(([k, t]) => `<button class="chip ${d.mode === k ? 'sel' : ''}" data-m="${k}">${t}</button>`).join('')}</div>
       <label style="font-size:12px;color:var(--sub)">Громкость кнопки ${d.vol}%<input type="range" min="0" max="100" value="${d.vol}" id="pVol" style="width:100%;accent-color:var(--acc)"></label>
       <div class="row"><button class="btn pri" id="pSave">${isNew ? 'Добавить' : 'Сохранить'}</button>${isNew ? '' : `<button class="btn" id="pDel" style="background:${confirm ? 'var(--red)' : 'var(--chip)'};color:${confirm ? '#111' : '#FF8A8A'}">${confirm ? 'Точно удалить?' : 'Удалить'}</button>`}</div></div>`;
      sheet.querySelectorAll('[data-c]').forEach((x) => x.onclick = () => { d.color = x.dataset.c; paint(); });
      sheet.querySelectorAll('[data-m]').forEach((x) => x.onclick = () => { d.mode = x.dataset.m; paint(); });
      $('#pName').oninput = (e) => d.name = e.target.value;
      $('#pVol').oninput = (e) => { d.vol = +e.target.value; };
      $('#pFile').onchange = (e) => { const f = e.target.files[0]; if (f) { fileBlob = f; if (!d.name) d.name = f.name.replace(/\.[^.]+$/, ''); paint(); } };
      $('#pRec').onclick = () => record((blob) => { fileBlob = blob; if (!d.name) d.name = 'Моя запись'; paint(); });
      $('#pSave').onclick = async () => {
        if (!d.name.trim()) { ctx.island('Введите название кнопки'); return; }
        if (fileBlob) { d.file = 'snd-' + Date.now(); delete d.syn; await put(d.file, fileBlob); }
        if (!d.file && !d.syn) { ctx.island('Выберите файл или запишите звук'); return; }
        while (b.pads.length <= i) b.pads.push(null);
        b.pads[i] = Object.assign({}, d, { name: d.name.trim() }); save(); closeSheet(); draw(); ctx.island(isNew ? 'Звук добавлен' : 'Сохранено');
      };
      const dl = $('#pDel'); if (dl) dl.onclick = () => { if (!confirm) { confirm = true; return paint(); } if (d.file) del(d.file); stop(P.bank + ':' + i); b.pads[i] = null; save(); closeSheet(); draw(); ctx.island('Кнопка удалена'); };
    };
    paint(); sheet.classList.add('on'); document.getElementById('scrim').classList.add('on');
  }
  function closeSheet() { document.getElementById('sheet').classList.remove('on'); document.getElementById('scrim').classList.remove('on'); }

  let rec;
  async function record(done) {
    const btn = $('#pRec');
    if (rec) { rec.stop(); return; }
    try {
      const st = await navigator.mediaDevices.getUserMedia({ audio: true });
      const chunks = []; rec = new MediaRecorder(st);
      rec.ondataavailable = (e) => chunks.push(e.data);
      const mime = rec.mimeType || 'audio/webm';
      rec.onstop = () => { st.getTracks().forEach((t) => t.stop()); rec = null; done(new Blob(chunks, { type: mime })); };
      rec.start(); btn.textContent = 'Остановить запись'; btn.style.background = 'var(--red)';
    } catch (e) { ctx.island('Нет доступа к микрофону'); }
  }

  function cfgSheet() {
    const sheet = document.getElementById('sheet');
    const g = (t, opts) => `<div style="display:flex;flex-direction:column;gap:6px"><span style="font-size:12px;font-weight:600;color:var(--sub)">${t}</span><div class="chips">${opts}</div></div>`;
    const ch = (k, v, t) => `<button class="chip ${P[k] === v ? 'sel' : ''}" data-k="${k}" data-v='${JSON.stringify(v)}'>${t}</button>`;
    const paint = () => {
      sheet.innerHTML = `<div class="grab"></div><div style="display:flex;flex-direction:column;gap:12px"><b style="font-size:17px">Вид и набор</b>
       <label style="font-size:12px;color:var(--sub)">Название набора<input id="bName" value="${ctx.esc(bank().name)}" style="display:block;width:100%;height:44px;border-radius:12px;background:var(--chip);padding:0 12px;font-size:15px;margin-top:4px"></label>
       ${g('Сетка', Object.keys(GRIDS).map((k) => ch('grid', k, k.replace('x', ' × '))).join(''))}
       ${g('Форма кнопок', [['round', 'Скруглённые'], ['square', 'Квадратные'], ['circle', 'Круглые']].map(([k, t]) => ch('shape', k, t)).join(''))}
       ${g('Цвета', [['rows', 'Рядами'], ['one', 'Один цвет'], ['mix', 'Вперемешку']].map(([k, t]) => ch('colors', k, t)).join(''))}
       ${g('Подписи', ch('labels', true, 'Показывать') + ch('labels', false, 'Скрыть'))}
       ${g('Подсветка при нажатии', ch('glow', true, 'Включена') + ch('glow', false, 'Выключена'))}
       <button class="btn" id="bDel" style="background:var(--chip);color:#FF8A8A">Удалить этот набор</button></div>`;
      sheet.querySelectorAll('[data-k]').forEach((x) => x.onclick = () => { P[x.dataset.k] = JSON.parse(x.dataset.v); save(); draw(); paint(); });
      $('#bName').oninput = (e) => { bank().name = e.target.value; save(); draw(); };
      let sure = false;
      $('#bDel').onclick = (e) => {
        if (P.banks.length < 2) return ctx.island('Нужен хотя бы один набор');
        if (!sure) { sure = true; e.target.textContent = 'Точно удалить набор и его звуки?'; e.target.style.background = 'var(--red)'; e.target.style.color = '#111'; return; }
        bank().pads.forEach((p) => p && p.file && del(p.file)); P.banks.splice(P.bank, 1); P.bank = 0; save(); closeSheet(); draw(); ctx.island('Набор удалён');
      };
    };
    paint(); sheet.classList.add('on'); document.getElementById('scrim').classList.add('on');
  }

  function onDown(e) {
    const t = e.target.closest('[data-pad]'); if (!t) return;
    const i = +t.dataset.pad, p = bank().pads[i], key = P.bank + ':' + i;
    if (edit || !p || !p.name) return padSheet(i);
    if (playing[key] && p.mode === 'loop') { stop(key); return draw(); }
    ctx.vib(10); play(i, p);
  }
  function onUp(e) {
    const t = e.target.closest('[data-pad]'); if (!t) return;
    const i = +t.dataset.pad, p = bank().pads[i];
    if (p && p.mode === 'hold') { stop(P.bank + ':' + i); draw(); }
  }

  return {
    open(c) {
      if (open) return; ctx = c; open = true;
      c.N.orient('landscape');
      document.getElementById('dock').classList.add('hide'); document.getElementById('island').style.display = 'none';
      root = document.createElement('div'); root.id = 'pad';
      root.style.cssText = 'position:fixed;inset:0;z-index:85;background:var(--bg);color:var(--text);animation:in .35s both';
      document.body.appendChild(root); draw();
      root.addEventListener('pointerdown', onDown); root.addEventListener('pointerup', onUp); root.addEventListener('pointerleave', onUp);
      root.addEventListener('input', (e) => { if (e.target.matches('[data-p-vol]')) { P.vol = +e.target.value; save(); } });
      root.addEventListener('change', (e) => { if (e.target.matches('[data-p-vol]')) draw(); });
      root.addEventListener('click', (e) => {
        const t = e.target.closest('[data-p],[data-p-bank]'); if (!t) return;
        if (t.dataset.pBank != null) { stopAll(); P.bank = +t.dataset.pBank; save(); return draw(); }
        const a = t.dataset.p;
        if (a === 'close') Soundpad.close();
        else if (a === 'stop') stopAll();
        else if (a === 'edit') { edit = !edit; draw(); }
        else if (a === 'cfg') cfgSheet();
        else if (a === 'addBank') { P.banks.push({ name: 'Набор ' + (P.banks.length + 1), pads: [] }); P.bank = P.banks.length - 1; save(); draw(); }
        else if (a === 'new') { const n = GRIDS[P.grid][0] * GRIDS[P.grid][1], pads = bank().pads; let i = 0; while (i < n && pads[i] && pads[i].name) i++; if (i >= n) ctx.island('Свободных кнопок нет'); else padSheet(i); }
      });
    },
    close() { if (!open) return; open = false; stopAll(); closeSheet(); root.remove(); root = null; document.getElementById('island').style.display = ''; ctx.back(); },
    isOpen: () => open
  };
})();
