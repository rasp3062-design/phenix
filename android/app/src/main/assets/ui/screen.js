/* Экран компьютера на телефоне: картинка ~12 кадров в секунду и управление пальцем.
   Касание — клик, долгое касание — правый клик, ведение пальцем — перетаскивание, два пальца — прокрутка. */
'use strict';
const PcScreen = (() => {
  let ctx, root, open = false, seq = -1, timer, img;
  const N = () => ctx.N;
  const send = (m) => N().input(JSON.stringify(m));

  function pos(t) {   // доля от картинки с учётом полей (object-fit: contain)
    const r = img.getBoundingClientRect(), nw = img.naturalWidth || 16, nh = img.naturalHeight || 9, k = Math.min(r.width / nw, r.height / nh);
    const x = (t.clientX - r.left - (r.width - nw * k) / 2) / (nw * k), y = (t.clientY - r.top - (r.height - nh * k) / 2) / (nh * k);
    return { x: Math.max(0, Math.min(1, x)), y: Math.max(0, Math.min(1, y)) };
  }

  function poll() {
    if (!open) return;
    const s = N().screenSeq();
    if (s !== seq && s > 0) { seq = s; img.src = '/live/screen.jpg?' + s; return; }   // следующий опрос — после загрузки
    timer = setTimeout(poll, 30);
  }

  // жесты
  let start = null, lpT, dragging = false, lastMove = 0, two = null;
  function down(e) {
    if (e.touches.length === 2) { clearTimeout(lpT); if (dragging) { send({ k: 'up' }); dragging = false; } start = null; two = (e.touches[0].clientY + e.touches[1].clientY) / 2; return; }
    const t = e.touches[0]; start = { x: t.clientX, y: t.clientY, p: pos(t), at: Date.now() };
    lpT = setTimeout(() => { if (start && !dragging) { send({ k: 'rclick', ...start.p }); ctx.vib(25); start = null; } }, 550);
  }
  function move(e) {
    e.preventDefault();
    if (two != null && e.touches.length === 2) {
      const y = (e.touches[0].clientY + e.touches[1].clientY) / 2, d = (y - two) / 40;
      if (Math.abs(d) >= 1) { send({ k: 'scroll', dy: -Math.round(d) }); two = y; }
      return;
    }
    if (!start) return;
    const t = e.touches[0];
    if (!dragging && Math.hypot(t.clientX - start.x, t.clientY - start.y) > 12) { clearTimeout(lpT); dragging = true; send({ k: 'down', ...start.p }); }
    if (dragging && Date.now() - lastMove > 30) { lastMove = Date.now(); send(pos(t)); }
  }
  function up(e) {
    clearTimeout(lpT);
    if (e.touches.length) return;
    if (two != null) { two = null; return; }
    if (dragging) { send({ k: 'up', ...pos(e.changedTouches[0]) }); dragging = false; }
    else if (start) { send({ k: 'click', ...start.p }); ctx.vib(6); }
    start = null;
  }

  function keyboard() {
    const k = root.querySelector('#kb'); k.value = ''; k.focus();
  }

  const KEYS = [['esc', 'Esc'], ['tab', 'Tab'], ['win', 'Win'], ['left', '←'], ['up', '↑'], ['down', '↓'], ['right', '→'], ['backspace', '⌫'], ['enter', 'Ввод']];
  return {
    open(c) {
      if (open) return; ctx = c; open = true; seq = -1;
      N().orient('landscape'); N().keepOn(true); N().screen(true);
      document.getElementById('dock').classList.add('hide'); document.getElementById('island').style.display = 'none';
      root = document.createElement('div');
      root.style.cssText = 'position:fixed;inset:0;z-index:86;background:#000;display:flex;flex-direction:column;animation:in .35s both';
      root.innerHTML = `<div style="flex:1;min-height:0;position:relative">
        <img id="pcimg" alt="Экран компьютера" style="width:100%;height:100%;object-fit:contain;touch-action:none;display:block">
        <div id="wait" style="position:absolute;inset:0;display:flex;align-items:center;justify-content:center;color:#A3A3AA;font-size:14px;pointer-events:none">Жду картинку с компьютера…</div>
       </div>
       <div style="display:flex;align-items:center;gap:6px;padding:8px 10px calc(8px + env(safe-area-inset-bottom,0px));background:#121214;overflow-x:auto">
        <button data-s="close" aria-label="Закрыть" style="flex:none;width:40px;height:40px;border-radius:20px;background:#2A2A2E;color:#F5F5F7">${ctx.svg('M15 5l-7 7 7 7', 18, 2)}</button>
        <button data-s="kb" style="flex:none;height:40px;padding:0 14px;border-radius:20px;background:var(--acc);color:#07140C;font-weight:700;font-size:13px">Клавиатура</button>
        ${KEYS.map(([k, n]) => `<button data-key="${k}" style="flex:none;min-width:44px;height:40px;padding:0 10px;border-radius:12px;background:#2A2A2E;color:#F5F5F7;font-size:13px;font-weight:600">${n}</button>`).join('')}
        <input id="kb" autocomplete="off" autocapitalize="off" style="position:absolute;left:-9999px;opacity:0;width:1px">
       </div>`;
      document.body.appendChild(root);
      img = root.querySelector('#pcimg');
      img.onload = () => { root.querySelector('#wait').style.display = 'none'; timer = setTimeout(poll, 15); };
      img.onerror = () => { timer = setTimeout(poll, 120); };
      img.addEventListener('touchstart', down, { passive: true });
      img.addEventListener('touchmove', move, { passive: false });
      img.addEventListener('touchend', up); img.addEventListener('touchcancel', up);
      const kb = root.querySelector('#kb');
      kb.addEventListener('input', () => { if (kb.value) { send({ k: 'text', text: kb.value }); kb.value = ''; } });
      kb.addEventListener('keydown', (e) => { const m = { Backspace: 'backspace', Enter: 'enter' }[e.key]; if (m) { e.preventDefault(); send({ k: 'key', key: m }); } });
      root.addEventListener('click', (e) => {
        const t = e.target.closest('[data-s],[data-key]'); if (!t) return;
        if (t.dataset.key) { send({ k: 'key', key: t.dataset.key }); ctx.vib(6); }
        else if (t.dataset.s === 'close') PcScreen.close();
        else if (t.dataset.s === 'kb') keyboard();
      });
      poll();
    },
    close() {
      if (!open) return; open = false; clearTimeout(timer);
      N().screen(false); N().keepOn(false);
      root.remove(); root = null; document.getElementById('island').style.display = ''; ctx.back();
    },
    isOpen: () => open
  };
})();
