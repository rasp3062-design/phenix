/* StandBy: часы и виджеты на зарядке в горизонтальном положении. 15 шаблонов, полная настройка, защита от выгорания. */
'use strict';
const Standby = (() => {
  const FONTS = { inter: ['system-ui', 600, '-4px', 'Обычный'], grotesk: ["'Roboto Condensed',sans-serif-condensed,sans-serif", 700, '-3px', 'Узкий'], mono: ['monospace', 700, '-5px', 'Моно'], serif: ['serif', 600, '-3px', 'С засечками'] };
  const W = { photo: 'Фото', digital: 'Цифровые часы', outline: 'Контурные часы', stacked: 'Часы столбиком', analog: 'Со стрелками', calendar: 'Календарь', date: 'Дата', rings: 'Кольца ПК', big: 'Число ПК', bars: 'Полосы ПК', world: 'Мировое время', timer: 'Таймер', charge: 'Зарядка' };
  const BGS = { black: 'Чёрный', graphite: 'Графит', tint: 'Цветной', light: 'Светлый', custom: 'Свой цвет', photo: 'Фото' };
  const FGS = { white: ['Белый', '#F5F5F7'], warm: ['Тёплый', '#FFE2B8'], cool: ['Холодный', '#CFE4FF'], accent: ['Как акцент', null], custom: ['Свой', null] };
  const ACC = ['#FF9F0A', '#34C759', '#0A84FF', '#5AC8FA', '#BF5AF2', '#FF375F', '#FFD60A'];
  const T = (name, layout, left, right, font, accent, bgk, night) => ({ name, layout, left, right, font, accent, bgk, night: !!night });
  const TPL = [
    T('Классика', 'full', 'digital', 'date', 'inter', '#FF9F0A', 'black'), T('Кольца ПК', 'split', 'digital', 'rings', 'grotesk', '#34C759', 'black'),
    T('Процессор', 'split', 'stacked', 'big', 'inter', '#FF9F0A', 'graphite'), T('Циферблат', 'split', 'analog', 'calendar', 'inter', '#FF375F', 'black'),
    T('Ночь', 'full', 'digital', 'date', 'inter', '#FF3B30', 'black', 1), T('Контур', 'full', 'outline', 'date', 'grotesk', '#0A84FF', 'black'),
    T('Календарь', 'split', 'calendar', 'date', 'serif', '#FF9F0A', 'graphite'), T('Мир', 'split', 'digital', 'world', 'inter', '#5AC8FA', 'black'),
    T('Фокус', 'split', 'timer', 'stacked', 'mono', '#BF5AF2', 'black'), T('Монитор', 'split', 'bars', 'rings', 'mono', '#34C759', 'black'),
    T('Столбик', 'full', 'stacked', 'date', 'grotesk', '#FFD60A', 'tint'), T('Зарядка', 'split', 'charge', 'digital', 'inter', '#30D158', 'black'),
    T('Светлый', 'full', 'digital', 'date', 'serif', '#FF375F', 'light'), T('Фото', 'split', 'digital', 'photo', 'inter', '#FF9F0A', 'black'),
    T('Фото на фоне', 'full', 'digital', 'date', 'grotesk', '#FFFFFF', 'photo')
  ];
  const ZONES = [['Москва', 'Europe/Moscow'], ['Лондон', 'Europe/London'], ['Нью-Йорк', 'America/New_York'], ['Токио', 'Asia/Tokyo']];
  const pad = (n) => String(n).padStart(2, '0');
  const cap = (s) => s.charAt(0).toUpperCase() + s.slice(1);
  const hexA = (h, a) => { const n = parseInt(h.slice(1), 16); return `rgba(${n >> 16},${(n >> 8) & 255},${n & 255},${a})`; };

  const DEFC = { idx: 1, secs: false, ratio: 'even', swap: false, align: 'center', dir: 'row', fgk: 'white', fgc: '#F5F5F7', bgc: '#10243A', burn: 'shift' };
  let C = Object.assign({}, DEFC, TPL[1], JSON.parse(localStorage.getItem('phenix.sb') || '{}'));
  const save = () => localStorage.setItem('phenix.sb', JSON.stringify(C));
  /** Сменить шаблон, не трогая обои: выбранное фото на фоне остаётся при любом шаблоне. */
  function tpl(cfg, n) { const wall = cfg.bgk === 'photo'; Object.assign(cfg, TPL[n], { idx: n }); if (wall) cfg.bgk = 'photo'; return cfg; }
  let photo = localStorage.getItem('phenix.sb.photo');
  let ctx, root, tick, open = false, shift = [0, 0], touched = Date.now(), timer = 1500, run = false, sx = null, sy = null, L = { m: {}, phone: {} };
  /** Нарисовать с чужими настройками (черновик редактора), не трогая сохранённые. */
  function withCfg(cfg, ph, fn) { const oc = C, op = photo; C = cfg; photo = ph; try { return fn(); } finally { C = oc; photo = op; } }

  function colors() {
    const night = C.night, light = C.bgk === 'light' && !night;
    const acc = night ? '#FF3B30' : C.accent;
    const bg = night ? '#000' : { graphite: '#161618', tint: hexA(C.accent, .22), light: '#ECECEF', custom: C.bgc }[C.bgk] || '#000';
    const fg = night ? '#E5332A' : light ? '#121214' : C.fgk === 'accent' ? C.accent : C.fgk === 'custom' ? C.fgc : FGS[C.fgk][1];
    const sub = night ? 'rgba(229,51,42,.62)' : light ? '#5C5C64' : 'rgba(245,245,247,.6)';
    const track = night ? 'rgba(229,51,42,.18)' : light ? 'rgba(0,0,0,.08)' : 'rgba(255,255,255,.1)';
    const panel = night ? 'rgba(229,51,42,.06)' : light ? 'rgba(0,0,0,.05)' : 'rgba(255,255,255,.07)';
    return { night, light, acc, bg, fg, sub, track, panel };
  }

  function widget(k, full, c) {
    const d = new Date(), F = FONTS[C.font], H = d.getHours(), M = d.getMinutes(), Sx = d.getSeconds();
    const hm = pad(H) + ':' + pad(M), font = `font-family:${F[0]};font-weight:${F[1]};letter-spacing:${F[2]}`;
    const weekday = cap(d.toLocaleDateString('ru-RU', { weekday: 'long' }));
    const monthGen = d.toLocaleDateString('ru-RU', { day: 'numeric', month: 'long' }).replace(/^\d+\s/, '');
    const ringSvg = (pct, color, size, w = 8) => `<svg viewBox="0 0 100 100" width="${size}" height="${size}" aria-hidden="true"><circle cx="50" cy="50" r="42" fill="none" stroke="${c.track}" stroke-width="${w}"/><circle cx="50" cy="50" r="42" fill="none" stroke="${color}" stroke-width="${w}" stroke-linecap="round" stroke-dasharray="263.9" stroke-dashoffset="${263.9 * (1 - Math.max(0, Math.min(1, pct)))}" transform="rotate(-90 50 50)"/></svg>`;
    const m = L.m || {}, val = (v) => v == null ? null : Math.round(v);
    const met = [['Процессор', val(m.cpu), '%'], ['Память', val(m.ram), '%'], ['Видеокарта', val(m.gpu), '%'], ['Температура', val(m.temp), '°']];
    switch (k) {
      case 'digital': case 'outline': {
        const size = full ? (C.font === 'mono' ? 190 : 220) : (C.font === 'mono' ? 104 : 120);
        const style = k === 'outline' ? `color:transparent;-webkit-text-stroke:${full ? 3 : 2}px ${c.fg}` : `color:${c.fg}`;
        return `<div style="text-align:center"><div style="${font};font-size:${size}px;line-height:1;${style};font-variant-numeric:tabular-nums;white-space:nowrap">${hm}${C.secs ? `<span style="font-size:.34em;color:${c.acc};-webkit-text-stroke:0;margin-left:.12em">${pad(Sx)}</span>` : ''}</div><div style="font-size:${full ? 24 : 18}px;color:${c.sub};font-weight:500;margin-top:6px">${weekday}, ${d.getDate()} ${monthGen}</div></div>`;
      }
      case 'stacked': return `<div style="${font};font-size:${full ? 170 : 148}px;line-height:.86;text-align:center;font-variant-numeric:tabular-nums"><div style="color:${c.fg}">${pad(H)}</div><div style="color:${c.acc}">${pad(M)}</div></div>`;
      case 'analog': {
        let t = ''; for (let i = 0; i < 12; i++) { const a = i * Math.PI / 6, r = i % 3 ? 42 : 38; t += `M${(50 + Math.sin(a) * r).toFixed(1)} ${(50 - Math.cos(a) * r).toFixed(1)}L${(50 + Math.sin(a) * 46).toFixed(1)} ${(50 - Math.cos(a) * 46).toFixed(1)}`; }
        const s = full ? 320 : 300;
        return `<svg viewBox="0 0 100 100" width="${s}" height="${s}" role="img" aria-label="Часы ${hm}"><circle cx="50" cy="50" r="49" fill="${c.panel}"/><path d="${t}" stroke="${c.sub}" stroke-width="1.6" stroke-linecap="round"/>
          <line x1="50" y1="50" x2="50" y2="27" stroke="${c.fg}" stroke-width="4" stroke-linecap="round" transform="rotate(${(H % 12 + M / 60) * 30} 50 50)"/>
          <line x1="50" y1="50" x2="50" y2="14" stroke="${c.fg}" stroke-width="2.6" stroke-linecap="round" transform="rotate(${M * 6 + Sx * .1} 50 50)"/>
          <line x1="50" y1="58" x2="50" y2="10" stroke="${c.acc}" stroke-width="1.1" stroke-linecap="round" transform="rotate(${Sx * 6} 50 50)"/><circle cx="50" cy="50" r="2.6" fill="${c.acc}"/></svg>`;
      }
      case 'calendar': {
        const first = new Date(d.getFullYear(), d.getMonth(), 1), lead = (first.getDay() + 6) % 7, dim = new Date(d.getFullYear(), d.getMonth() + 1, 0).getDate();
        let cells = ['пн', 'вт', 'ср', 'чт', 'пт', 'сб', 'вс'].map((w) => `<span style="font-size:12px;color:${c.sub}">${w}</span>`).join('');
        for (let i = 0; i < lead; i++) cells += '<span></span>';
        for (let i = 1; i <= dim; i++) { const td = i === d.getDate(); cells += `<span style="height:32px;display:flex;align-items:center;justify-content:center;border-radius:50%;font-size:15px;${td ? `background:${c.acc};color:#000;font-weight:700` : ''}">${i}</span>`; }
        return `<div style="width:300px"><div style="${font};letter-spacing:0;font-size:22px;color:${c.acc};margin:0 0 8px 4px">${cap(d.toLocaleDateString('ru-RU', { month: 'long' }))}</div><div style="display:grid;grid-template-columns:repeat(7,1fr);gap:3px;text-align:center">${cells}</div></div>`;
      }
      case 'date': return `<div style="text-align:center;${font};letter-spacing:0"><div style="font-size:30px;color:${c.acc}">${weekday}</div><div style="font-size:${full ? 170 : 150}px;line-height:1;letter-spacing:-4px">${d.getDate()}</div><div style="font-size:24px;color:${c.sub};font-weight:400">${monthGen}</div></div>`;
      case 'rings': return `<div style="display:grid;grid-template-columns:repeat(2,1fr);gap:12px 26px">${met.map(([n, v, u]) => `<div style="text-align:center"><div style="position:relative;width:110px;height:110px">${ringSvg((v || 0) / 100, v > 85 && !c.night ? '#FF5A5F' : c.acc, 110)}<span style="position:absolute;inset:0;display:flex;align-items:center;justify-content:center;font-size:22px;font-weight:600">${v == null ? '—' : v + u}</span></div><div style="font-size:13px;color:${c.sub};margin-top:4px">${n}</div></div>`).join('')}</div>`;
      case 'big': return `<div style="position:absolute;inset:0;padding:26px 30px;display:flex;flex-direction:column;justify-content:flex-end"><span style="position:absolute;top:24px;left:30px;color:${c.sub}">Процессор ПК</span><div style="${font};font-size:120px;line-height:.95;font-weight:500;color:${m.cpu > 85 && !c.night ? '#FF5A5F' : c.fg}">${m.cpu == null ? '—' : Math.round(m.cpu)}<span style="font-size:36px">%</span></div><span style="color:${c.sub};margin-top:6px">Нагрузка процессора</span></div>`;
      case 'bars': return `<div style="width:100%;padding:0 32px;display:flex;flex-direction:column;gap:16px">${met.map(([n, v, u]) => `<div><div style="display:flex;justify-content:space-between;font-size:15px"><span style="color:${c.sub}">${n}</span><b>${v == null ? '—' : v + u}</b></div><div style="height:12px;border-radius:6px;background:${c.track};overflow:hidden;margin-top:6px"><div style="height:100%;width:${v || 0}%;background:${v > 85 && !c.night ? '#FF5A5F' : c.acc};border-radius:6px;transition:width .8s"></div></div></div>`).join('')}</div>`;
      case 'world': return `<div style="width:100%;padding:0 30px">${ZONES.map(([city, tz], i) => { const there = new Date(d.toLocaleString('en-US', { timeZone: tz })), diff = Math.round((there - new Date(d.toLocaleString('en-US'))) / 36e5);
        return `<div style="display:flex;justify-content:space-between;align-items:baseline;padding:9px 0;${i ? `border-top:1px solid ${c.track}` : ''}"><span><b style="font-size:18px">${city}</b><br><span style="font-size:12px;color:${c.sub}">${diff === 0 ? 'Как у вас' : (diff > 0 ? '+' : '−') + Math.abs(diff) + ' ч от вас'}</span></span><span style="${font};letter-spacing:0;font-size:38px;color:${i ? c.fg : c.acc}">${d.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit', timeZone: tz })}</span></div>`; }).join('')}</div>`;
      case 'timer': return `<div style="text-align:center"><div style="position:relative;width:220px;height:220px">${ringSvg(timer / 1500, c.acc, 220, 5)}<span style="position:absolute;inset:0;display:flex;flex-direction:column;align-items:center;justify-content:center"><span style="${font};letter-spacing:0;font-size:54px">${pad(Math.floor(timer / 60))}:${pad(timer % 60)}</span><span style="color:${c.sub}">Фокус</span></span></div><button data-sb="timer" style="margin-top:12px;min-width:120px;min-height:44px;border-radius:22px;background:${c.acc};color:#000;font-weight:600">${run ? 'Пауза' : timer === 0 ? 'Заново' : 'Старт'}</button></div>`;
      case 'charge': { const lv = L.phone.level || 0, left = Math.round((100 - lv) * 1.4);
        return `<div style="text-align:center"><div style="position:relative;width:230px;height:230px">${ringSvg(lv / 100, c.acc, 230, 7)}<span style="position:absolute;inset:0;display:flex;flex-direction:column;align-items:center;justify-content:center"><svg viewBox="0 0 24 24" width="30" height="30" fill="${c.acc}" aria-hidden="true"><path d="M13 2 4 14h7l-1 8 9-12h-7z"/></svg><span style="${font};letter-spacing:0;font-size:60px">${lv}%</span></span></div><div style="color:${c.sub};margin-top:8px">${L.phone.charging ? (lv >= 100 ? 'Заряжен' : `До полного: ~${Math.floor(left / 60)} ч ${left % 60} мин`) : 'Не заряжается'}</div></div>`; }
      case 'photo': return photo ? `<img src="${photo}" alt="Ваше фото" style="position:absolute;inset:0;width:100%;height:100%;object-fit:cover">` : `<button data-sb="photo" style="display:flex;flex-direction:column;align-items:center;gap:10px;color:${c.sub};font-size:15px">${ctx.svg('M3 5h18v14H3zM3 16l5-5 4 4 3-3 6 6M15.5 9.5h.01', 40, 1.6)}Добавить своё фото</button>`;
    }
    return '';
  }

  /** Всё содержимое StandBy одной строкой HTML: фон, фото, виджеты, точки шаблонов. */
  function scene(sh, dim) {
    const c = colors(), full = C.layout === 'full';
    const types = full ? [C.left] : C.swap ? [C.right, C.left] : [C.left, C.right];
    const flex = full ? ['1'] : C.ratio === 'left' ? ['2', '1'] : C.ratio === 'right' ? ['1', '2'] : ['1', '1'];
    const align = { top: 'flex-start', center: 'center', bottom: 'flex-end' }[C.align];
    const bgPhoto = C.bgk === 'photo' && photo ? `<img src="${photo}" alt="" style="position:absolute;inset:-12px;width:calc(100% + 24px);height:calc(100% + 24px);object-fit:cover;transform:translate(${sh[0]}px,${sh[1]}px);transition:transform 3s"><div style="position:absolute;inset:0;background:rgba(0,0,0,${c.night ? .7 : .35})"></div>` : '';
    return { c, html: `${bgPhoto}<div style="position:absolute;inset:0;transform:translate(${sh[0]}px,${sh[1]}px);filter:brightness(${dim ? .45 : 1});transition:transform 3s ease-in-out,filter 1.5s">
      <div style="position:absolute;inset:0;display:flex;flex-direction:${C.dir};gap:18px;padding:22px 26px 34px">${types.map((k, i) => {
      const clock = ['digital', 'outline', 'stacked', 'analog'].includes(k);
      return `<div style="flex:${flex[i]};min-width:0;display:flex;align-items:${align};justify-content:center;border-radius:34px;position:relative;overflow:hidden;padding:10px 0;background:${clock || (k === 'photo' && photo) ? 'transparent' : c.panel}">${widget(k, full, c)}</div>`; }).join('')}</div></div>
      <div style="position:absolute;left:0;right:0;bottom:12px;display:flex;justify-content:center;gap:7px">${TPL.map((t, i) => `<button data-sb-tpl="${i}" aria-label="Шаблон ${t.name}" style="width:${C.idx === i ? 22 : 7}px;height:7px;border-radius:4px;background:${C.idx === i ? c.acc : c.track};transition:width .4s"></button>`).join('')}</div>` };
  }

  function stage() {
    if (!root) return;
    const dim = C.burn === 'dim' && Date.now() - touched > 20000;
    const { c, html } = scene(C.burn === 'off' ? [0, 0] : shift, dim);
    root.style.background = c.bg; root.style.color = c.fg;
    $('#sbStage', root).innerHTML = html;
    $('#sbBtns', root).style.color = c.fg;
  }

  function useTpl(i) {
    const n = (i + TPL.length) % TPL.length, st = $('#sbStage', root); st.style.opacity = 0;
    setTimeout(() => { tpl(C, n); save(); st.style.opacity = 1; stage(); }, 180);
  }

  /** Фото уменьшаем, чтобы хранилось на телефоне без тормозов. */
  function readPhoto(f, done) {
    const img = new Image(), url = URL.createObjectURL(f);
    img.onload = () => {
      const k = Math.min(1, 1600 / Math.max(img.width, img.height)), cv = document.createElement('canvas');
      cv.width = Math.round(img.width * k); cv.height = Math.round(img.height * k); cv.getContext('2d').drawImage(img, 0, 0, cv.width, cv.height);
      URL.revokeObjectURL(url); done(cv.toDataURL('image/jpeg', .85));
    };
    img.onerror = () => { URL.revokeObjectURL(url); ctx && ctx.island('Не получилось открыть это фото'); };
    img.src = url;
  }
  function storePhoto(p) {
    try { if (p) localStorage.setItem('phenix.sb.photo', p); else localStorage.removeItem('phenix.sb.photo'); photo = p; return true; }
    catch (e) { ctx && ctx.island('Фото слишком большое — выберите другое'); return false; }
  }

  // Одно постоянное поле выбора файла: StandBy перерисовывается каждую секунду, и поле внутри него успевало исчезнуть,
  // пока открыт выбор фото, — поэтому фото «не добавлялось».
  let fileCb = null;
  function pickPhoto(cb) {
    let inp = document.getElementById('sbFile');
    if (!inp) {
      inp = document.createElement('input'); inp.type = 'file'; inp.accept = 'image/*'; inp.id = 'sbFile'; inp.hidden = true;
      inp.addEventListener('change', () => { const f = inp.files[0]; inp.value = ''; if (f && fileCb) readPhoto(f, fileCb); });
      document.body.appendChild(inp);
    }
    fileCb = cb; inp.click();
  }

  function build() {
    root = document.createElement('div');
    root.id = 'sb';
    // touch-action:none — пальцем не прокручивается страница под StandBy (не было ползунка), а свайп доходит до StandBy
    root.style.cssText = 'position:fixed;inset:0;z-index:90;overflow:hidden;user-select:none;touch-action:none;overscroll-behavior:none;transition:background-color .5s,color .5s;animation:in .4s both';
    root.innerHTML = `<div id="sbStage" style="position:absolute;inset:0;transition:opacity .18s"></div>
      <div id="sbBtns"><button data-sb="close" aria-label="Выйти из StandBy" style="position:absolute;top:14px;left:14px;width:40px;height:40px;border-radius:20px;background:rgba(127,127,127,.22);opacity:.5">✕</button>
      <button data-sb="edit" style="position:absolute;top:14px;right:14px;height:40px;padding:0 14px;border-radius:20px;background:rgba(127,127,127,.22);opacity:.5;font-size:13px;font-weight:600">Изменить</button></div>`;
    root.addEventListener('click', (e) => {
      const t = e.target.closest('[data-sb],[data-sb-tpl]'); if (!t) return;
      ctx.vib(6);
      if (t.dataset.sbTpl != null) return useTpl(+t.dataset.sbTpl);
      const a = t.dataset.sb;
      if (a === 'close') Standby.close();
      else if (a === 'edit') { const c = ctx; Standby.close(); Standby.edit(c); }
      else if (a === 'timer') { if (timer === 0) { timer = 1500; run = true; } else run = !run; stage(); }
      else if (a === 'photo') pickPhoto((p) => { if (storePhoto(p)) stage(); });
    });
    root.addEventListener('pointerdown', (e) => { sx = e.clientX; sy = e.clientY; touched = Date.now(); });
    root.addEventListener('pointercancel', () => { sx = null; });
    root.addEventListener('pointerup', (e) => {
      if (sx == null) return; const dx = e.clientX - sx, dy = e.clientY - sy; sx = null;
      if (Math.abs(dx) > 60 && Math.abs(dx) > Math.abs(dy) * 1.3) { ctx.vib(8); useTpl(C.idx + (dx < 0 ? 1 : -1)); }   // свайп влево/вправо — другой стиль
    });
    document.body.appendChild(root);
  }

  // ---------- «Изменить StandBy»: превью сверху, настройки снизу, сохранение кнопкой ----------
  function edBody(d) {
    const ch = (text, on, key, val, extra = '') => `<button class="chip spring press ${on ? 'sel' : ''}" data-e="set" data-k="${key}" data-val='${JSON.stringify(val)}' style="${extra}">${text}</button>`;
    const g = (t, opts) => `<div class="edg"><b>${t}</b><div class="chips">${opts.join('')}</div></div>`;
    const wopts = (key) => Object.keys(W).map((k) => ch(W[k], d[key] === k, key, k));
    const color = (t, key, v, also) => `<label class="edcol"><input type="color" value="${v}" data-e-color="${key}" ${also ? `data-also='${also}'` : ''}>${t}</label>`;
    const tpls = TPL.map((t, i) => { const F = FONTS[t.font], light = t.bgk === 'light', fg = t.night ? '#E5332A' : light ? '#121214' : '#F5F5F7';
      const bg = t.night ? '#000' : { graphite: '#161618', tint: hexA(t.accent, .3), light: '#ECECEF' }[t.bgk] || '#000';
      return `<button data-e="tpl" data-i="${i}" class="edtpl ${d.idx === i ? 'sel' : ''}" style="--a:${t.night ? '#FF3B30' : t.accent}"><span style="background:${bg}"><span style="font-family:${F[0]};font-weight:${F[1]};font-size:${t.layout === 'full' ? 22 : 13}px;color:${t.left === 'outline' ? 'transparent' : fg};-webkit-text-stroke:${t.left === 'outline' ? '1px ' + fg : 0}">12:45</span>${t.layout === 'split' ? `<i style="background:${light ? 'rgba(0,0,0,.07)' : 'rgba(255,255,255,.1)'}"><s style="border-color:${t.night ? '#FF3B30' : t.accent}"></s></i>` : ''}</span>${t.name}</button>`; }).join('');
    return `<div class="edg"><b>Шаблон <span class="hint" style="font-weight:400">— или листайте превью пальцем</span></b><div class="edtpls">${tpls}</div></div>
      ${g('Расположение', [['full', 'Один на весь экран'], ['split', 'Два рядом']].map(([k, n]) => ch(n, d.layout === k, 'layout', k)))}
      ${g(d.layout === 'full' ? 'Виджет' : 'Левый виджет', wopts('left'))}
      ${d.layout === 'full' ? '' : g('Правый виджет', wopts('right'))}
      ${g('Фон', Object.keys(BGS).map((k) => ch(BGS[k], d.bgk === k, 'bgk', k)))}
      ${g('Шрифт часов', Object.keys(FONTS).map((k) => ch(FONTS[k][3], d.font === k, 'font', k, `font-family:${FONTS[k][0]}`)))}
      ${g('Цвет акцента', ACC.map((c) => `<button class="sw spring press ${d.accent === c ? 'sel' : ''}" data-e="set" data-k="accent" data-val='"${c}"' style="background:${c}" aria-label="Цвет ${c}"></button>`))}
      ${g('Цвет цифр', Object.keys(FGS).map((k) => ch(FGS[k][0], d.fgk === k, 'fgk', k)))}
      ${d.layout === 'full' ? '' : g('Ширина виджетов', [['left', 'Левый шире'], ['even', 'Поровну'], ['right', 'Правый шире']].map(([k, n]) => ch(n, d.ratio === k, 'ratio', k)))}
      ${g('Положение', [ch('Поменять местами', d.swap, 'swap', !d.swap)].concat([['top', 'Выше'], ['center', 'По центру'], ['bottom', 'Ниже']].map(([k, n]) => ch(n, d.align === k, 'align', k))))}
      ${g('Расстановка', [['row', 'Рядом'], ['column', 'Один над другим']].map(([k, n]) => ch(n, d.dir === k, 'dir', k)))}
      ${g('Защита от выгорания экрана', [['off', 'Выключена'], ['shift', 'Сдвигать картинку'], ['dim', 'Сдвигать и приглушать']].map(([k, n]) => ch(n, d.burn === k, 'burn', k)))}
      ${g('Ночной режим (красный, не слепит)', [[false, 'Выключен'], [true, 'Включён']].map(([k, n]) => ch(n, d.night === k, 'night', k)))}
      ${g('Секунды', [[false, 'Скрыть'], [true, 'Показать']].map(([k, n]) => ch(n, d.secs === k, 'secs', k)))}
      ${g('Свои цвета и фото', [color('Акцент', 'accent', d.accent), color('Цифры', 'fgc', d.fgc, '{"fgk":"custom"}'), color('Фон', 'bgc', d.bgc, '{"bgk":"custom"}'),
        `<button class="chip spring press sel" data-e="photo">${d._photo ? 'Заменить фото' : 'Выбрать фото'}</button>`, d._photo ? '<button class="chip spring press" data-e="nophoto" style="color:var(--red)">Убрать фото</button>' : ''])}
      <button class="btn spring press" data-e="reset" style="background:var(--chip)">Вернуть шаблон «${TPL[d.idx] ? TPL[d.idx].name : 'Классика'}» как был</button>`;
  }
  function edPreview(d) {
    const cfg = Object.assign({}, d); delete cfg._photo;
    return withCfg(cfg, d._photo, () => { const { c, html } = scene([0, 0], false);
      return `<div class="sbprev" style="background:${c.bg};color:${c.fg}">${html}</div>`; });
  }
  function edFit(box) {   // StandBy рисуется в размере 844×390 и уменьшается под ширину превью
    const p = box.querySelector('.sbprev'); if (!p) return;
    const k = Math.min(box.clientWidth / 844, (box.clientHeight || 9999) / 390); p.style.transform = `scale(${k})`; box.style.height = Math.round(390 * k) + 'px';
  }
  let edX = null, edY = null;

  return {
    open(c, auto) {
      if (open) return; ctx = c; open = true; L = c.L;
      if (!auto) c.N.orient('landscape');
      c.N.keepOn(true); c.N.immersive && c.N.immersive(true);     // во весь экран: без часов и кнопок навигации
      document.getElementById('dock').classList.add('hide'); document.getElementById('island').style.display = 'none';
      document.documentElement.classList.add('locked');
      build(); stage();
      let n = 0;
      tick = setInterval(() => {
        n++;
        if (C.burn !== 'off' && n % 30 === 0) shift = [Math.round(Math.random() * 16 - 8), Math.round(Math.random() * 12 - 6)];
        if (run) { timer = Math.max(0, timer - 1); if (timer === 0) { run = false; c.vib(400); } }
        stage();
      }, 1000);
    },
    close() {
      if (!open) return; open = false; clearInterval(tick);
      root.remove(); root = null;
      document.getElementById('island').style.display = ''; document.documentElement.classList.remove('locked');
      ctx.N.keepOn(false); ctx.N.immersive && ctx.N.immersive(false); ctx.back();
    },
    /** Экран «Изменить StandBy» (из «Дизайна» или кнопкой в самом StandBy). */
    edit(c) {
      ctx = c; L = c.L;
      Editor.open({
        title: 'Изменить StandBy',
        draft: Object.assign({}, C, { _photo: photo || null }),
        preview: edPreview, body: edBody, fit: edFit, extra: '[data-sb],[data-sb-tpl]',
        click(t, d) {
          const a = t.dataset.e; c.vib(6);
          if (a === 'tpl') { tpl(d, +t.dataset.i); return 'all'; }
          if (a === 'set') { d[t.dataset.k] = JSON.parse(t.dataset.val); return 'all'; }
          if (a === 'photo') { pickPhoto((p) => Editor.set({ _photo: p, bgk: d.bgk === 'photo' || d.left === 'photo' || d.right === 'photo' ? d.bgk : 'photo' })); return; }
          if (a === 'nophoto') { d._photo = null; if (d.bgk === 'photo') d.bgk = 'black'; return 'all'; }
          if (a === 'reset') { tpl(d, TPL[d.idx] ? d.idx : 0); return 'all'; }
          if (t.dataset.sbTpl != null) { tpl(d, +t.dataset.sbTpl); return 'all'; }
          if (t.dataset.sb === 'photo') { pickPhoto((p) => Editor.set({ _photo: p })); return; }
        },
        input(t, d) { if (!t.dataset.eColor) return; d[t.dataset.eColor] = t.value; if (t.dataset.also) Object.assign(d, JSON.parse(t.dataset.also)); return 'prev'; },
        change(t, d) { if (t.dataset.eColor) return 'body'; },
        save(d) {
          const p = d._photo; const cfg = Object.assign({}, d); delete cfg._photo;
          if (p !== photo && !storePhoto(p)) return;
          C = Object.assign({}, DEFC, cfg); save(); c.island('StandBy сохранён');
        }
      });
      // свайп по превью — другой шаблон (тоже в черновик)
      const prev = document.getElementById('edPrev');
      prev.addEventListener('pointerdown', (e) => { edX = e.clientX; edY = e.clientY; });
      prev.addEventListener('pointerup', (e) => {
        if (edX == null) return; const dx = e.clientX - edX, dy = e.clientY - edY; edX = null; const d = Editor.draft(); if (!d) return;
        if (Math.abs(dx) > 50 && Math.abs(dx) > Math.abs(dy) * 1.3) { const n = (d.idx + (dx < 0 ? 1 : -1) + TPL.length) % TPL.length; c.vib(8); Editor.set(tpl(Object.assign({}, d), n)); }
      });
    },
    isOpen: () => open,
    update(l) { L = l; }
  };
})();
