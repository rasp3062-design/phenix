/* Экран правки с подтверждением: сверху живое превью, снизу настройки.
   Всё меняется сразу, но сохраняется только кнопкой «Сохранить». Выход без сохранения — вопрос «Сохранить изменения?».
   Черновик живёт только в памяти: если приложение закрылось, ничего не меняется. */
'use strict';
const Editor = (() => {
  let E = null;   // { o, d, orig, root }
  const same = () => JSON.stringify(E.d) === JSON.stringify(E.orig);

  function paint(part) {
    if (!E) return;
    if (part !== 'body') E.root.querySelector('#edPrev').innerHTML = E.o.preview(E.d);
    if (part !== 'prev') E.root.querySelector('#edBody').innerHTML = E.o.body(E.d);
    const s = E.root.querySelector('[data-ed=save]'); s.disabled = same(); s.classList.toggle('off', same());
    if (E.o.fit) E.o.fit(E.root.querySelector('#edPrev'));
  }

  function ask() {
    const q = E.root.querySelector('#edAsk'); q.classList.add('on');
  }

  function finish(saveIt) {
    if (!E) return;
    if (saveIt) E.o.save(E.d);
    const r = E.root; E.o.closed && E.o.closed(saveIt); E = null;
    document.documentElement.classList.remove('locked');
    r.classList.add('out'); setTimeout(() => r.remove(), 260);
  }

  return {
    /** o: { title, extra (доп. селектор нажатий), draft, preview(d), body(d), click(el, d) → 'prev'|'body'|'all'|undefined, input(el, d) → то же, save(d), fit(prevEl), closed(saved) } */
    open(o) {
      if (E) finish(false);
      const root = document.createElement('div'); root.id = 'ed';
      root.innerHTML = `<header><button data-ed="close" aria-label="Закрыть">${'<svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M6 6l12 12M18 6 6 18"/></svg>'}</button>
        <b>${o.title}</b><button data-ed="save" class="off" disabled>Сохранить</button></header>
        <div id="edWrap"><div id="edPrev"></div><div id="edBody"></div></div>
        <div id="edAsk" role="dialog" aria-modal="true"><div><b>Сохранить изменения?</b><span>Если нет — всё останется как было</span>
          <div><button data-ed="no">Нет</button><button data-ed="yes">Да</button></div></div></div>`;
      document.body.appendChild(root);
      document.documentElement.classList.add('locked');   // страница под редактором не прокручивается
      E = { o, d: JSON.parse(JSON.stringify(o.draft)), orig: JSON.parse(JSON.stringify(o.draft)), root };
      root.addEventListener('click', (e) => {
        const t = e.target.closest('[data-ed],[data-e]' + (o.extra ? ',' + o.extra : '')); if (!t || !E) return;
        const a = t.dataset.ed;
        if (a === 'close') return same() ? finish(false) : ask();
        if (a === 'save') return finish(true);
        if (a === 'yes') return finish(true);
        if (a === 'no') return finish(false);
        const part = o.click(t, E.d); if (part) paint(part);
      });
      root.addEventListener('input', (e) => { if (!E || !o.input) return; const part = o.input(e.target, E.d); if (part) paint(part); });
      root.addEventListener('change', (e) => { if (!E || !o.change) return; const part = o.change(e.target, E.d); if (part) paint(part); });
      root.querySelector('#edAsk').addEventListener('click', (e) => { if (e.target.id === 'edAsk') e.target.classList.remove('on'); });
      addEventListener('resize', () => E && o.fit && o.fit(root.querySelector('#edPrev')));
      paint('all');
    },
    isOpen: () => !!E,
    /** «Назад» на телефоне: если есть несохранённое — спросить. */
    back() { if (!E) return; if (E.root.querySelector('#edAsk.on')) E.root.querySelector('#edAsk').classList.remove('on'); else if (same()) finish(false); else ask(); },
    /** Изменить черновик снаружи (например, выбранное фото) и перерисовать. */
    set(patch, part = 'all') { if (!E) return; Object.assign(E.d, patch); paint(part); },
    draft: () => E && E.d
  };
})();
