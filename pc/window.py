"""Окно Phenix на ПК (WebView2): тот же дизайн, что в макете. Закрытие окна прячет его в трей, Phenix продолжает работать."""
import ctypes, json, math, sys, threading, time
from pathlib import Path


def ui_path():
    base = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent))
    return base / "ui" / "index.html"


class Api:
    """Что может вызвать окно (window.pywebview.api.*). Все действия делает агент через app."""

    def __init__(self, app):
        self._app = app

    def ready(self): self._app.ui_ready()
    def pair(self): threading.Thread(target=self._app.pair_qr, daemon=True).start()
    def open_folder(self): self._app.open_folder()
    def open_file(self, path): self._app.open_file(path)
    def send_clip(self): self._app.send_clip()
    def phone(self, what): self._app.send_json({"t": "phone_cmd", "a": what})
    def request(self, what, on): self._app.send_json({"t": "req", "what": what, "on": bool(on)})
    def phone_tap(self, x, y): self._app.send_json({"t": "tap", "x": float(x), "y": float(y)})
    def phone_nav(self, key): self._app.send_json({"t": "nav", "k": key})

    def island(self, on): self._app.ui.island_enable(bool(on))
    def island_on(self): return self._app.ui.island_wanted()

    def send_file(self):
        import webview
        paths = self._app.win.create_file_dialog(webview.OPEN_DIALOG, allow_multiple=True) or []
        for p in paths: self._app.queue_file(p)
        return ", ".join(Path(p).name for p in paths) if paths else None


class IslandApi:
    def __init__(self, app, isl): self._app, self._isl = app, isl
    def ready(self): self._isl.on_ready()
    def shape(self, state, w, h): self._isl.shape(state, float(w), float(h))
    def open_app(self): self._app.ui.show()
    def phone(self, what): self._app.send_json({"t": "phone_cmd", "a": what})
    def send_clip(self): self._app.send_clip()


class Island:
    """Динамический остров на рабочем столе: чёрная капсула вверху по центру экрана, поверх всех окон.
    Форма окна — скруглённая область Windows, она плавно «пружинит» при раскрытии. Клики мимо капсулы проходят насквозь.
    В полноэкранных играх и видео остров прячется."""
    W, H = 420, 200

    def __init__(self, app):
        self.app, self.win, self.hwnd, self.ready = app, None, 0, False
        self.cur = [168.0, 34.0]; self.tgt = [168.0, 34.0]; self.state = "compact"
        self.anim_from, self.anim_t0 = None, 0.0
        self.lock = threading.Lock(); self.hidden = False; self.enabled = True

    def create(self, webview, enabled):
        self.enabled = enabled
        try: sw = webview.screens[0].width
        except Exception: sw = 1920
        self.win = webview.create_window("Phenix Island", url=str(ui_path().with_name("island.html")), js_api=IslandApi(self.app, self),
                                         width=self.W, height=self.H, x=int((sw - self.W) / 2), y=6, frameless=True, on_top=True,
                                         resizable=False, hidden=True, background_color="#000000", focus=False, easy_drag=False, text_select=False)
        self.win.events.loaded += self._setup

    def push(self, kind, data):
        if self.win and self.ready:
            try: self.win.evaluate_js(f"window.island&&island.emit({json.dumps(kind)},{json.dumps(data, ensure_ascii=False)})")
            except Exception: pass

    def on_ready(self): self.ready = True; self.app.ui_ready_island()

    # ---------- окно Windows ----------
    def _setup(self):
        if sys.platform != "win32": return
        u = ctypes.windll.user32
        for _ in range(50):
            self.hwnd = u.FindWindowW(None, "Phenix Island")
            if self.hwnd: break
            time.sleep(0.1)
        if not self.hwnd: return
        get = getattr(u, "GetWindowLongPtrW", u.GetWindowLongW); put = getattr(u, "SetWindowLongPtrW", u.SetWindowLongW)
        get.restype = ctypes.c_ssize_t
        ex = get(self.hwnd, -20)
        put(self.hwnd, -20, (ex | 0x80) & ~0x40000)      # не показывать в панели задач и Alt+Tab
        self._region(*self.cur)
        if self.enabled: u.ShowWindow(self.hwnd, 4)          # показать, не забирая фокус
        threading.Thread(target=self._animate, daemon=True).start()
        threading.Thread(target=self._watch_fullscreen, daemon=True).start()

    def _region(self, w, h):
        u, g = ctypes.windll.user32, ctypes.windll.gdi32
        rc = (ctypes.c_long * 4)(); u.GetClientRect(self.hwnd, ctypes.byref(rc))
        k = (rc[2] / self.W) if rc[2] else 1.0                          # масштаб экрана (125%, 150%…)
        r = h / 2 if self.state != "expanded" else min(h / 2, 30)
        x1 = int((self.W - w) / 2 * k); x2 = int((self.W + w) / 2 * k) + 1
        rgn = g.CreateRoundRectRgn(x1, 0, x2, int(h * k) + 1, int(2 * r * k), int(2 * r * k))
        u.SetWindowRgn(self.hwnd, rgn, True)

    def shape(self, state, w, h):
        with self.lock:
            self.state = state; self.anim_from = list(self.cur); self.tgt = [w, h]; self.anim_t0 = time.time()

    def _animate(self):
        dur = 0.46
        while True:
            with self.lock:
                f = self.anim_from
                if f is not None:
                    t = min(1.0, (time.time() - self.anim_t0) / dur)
                    c1 = 1.25; e = 1 + (c1 + 1) * (t - 1) ** 3 + c1 * (t - 1) ** 2     # «пружина» с лёгким перелётом
                    self.cur = [f[0] + (self.tgt[0] - f[0]) * e, f[1] + (self.tgt[1] - f[1]) * e]
                    if t >= 1: self.anim_from = None; self.cur = list(self.tgt)
                    w, h = self.cur
            if f is not None and self.hwnd: self._region(w, h)
            time.sleep(1 / 90 if f is not None else 0.05)

    def _watch_fullscreen(self):
        u = ctypes.windll.user32
        class MI(ctypes.Structure):
            _fields_ = [("cb", ctypes.c_ulong), ("rcMonitor", ctypes.c_long * 4), ("rcWork", ctypes.c_long * 4), ("flags", ctypes.c_ulong)]
        while True:
            time.sleep(1.5)
            try:
                full = False
                fg = u.GetForegroundWindow()
                if fg and fg != self.hwnd:
                    cls = ctypes.create_unicode_buffer(64); u.GetClassNameW(fg, cls, 64)
                    if cls.value not in ("Progman", "WorkerW", "Shell_TrayWnd"):
                        r = (ctypes.c_long * 4)(); u.GetWindowRect(fg, ctypes.byref(r))
                        mi = MI(); mi.cb = ctypes.sizeof(MI); u.GetMonitorInfoW(u.MonitorFromWindow(fg, 2), ctypes.byref(mi))
                        full = list(r) == list(mi.rcMonitor)
                hide = full or not self.enabled
                if hide != self.hidden:
                    self.hidden = hide; u.ShowWindow(self.hwnd, 0 if hide else 4)
                elif not hide:
                    u.SetWindowPos(self.hwnd, -1, 0, 0, 0, 0, 0x0001 | 0x0002 | 0x0010)   # держим поверх всех окон
            except Exception:
                pass


ISLAND_KINDS = {"online", "phone", "media"}


class Window:
    def __init__(self, app, storage):
        self.app, self.storage, self.win, self.ready = app, storage, None, False
        self.island = Island(app)
        self.cfg_path = Path(storage).parent / "ui.json"

    def _cfg(self):
        try: return json.loads(self.cfg_path.read_text("utf-8"))
        except Exception: return {}

    def island_wanted(self): return self._cfg().get("island", True)

    def island_enable(self, on):
        c = self._cfg(); c["island"] = on; self.cfg_path.write_text(json.dumps(c), "utf-8")
        self.island.enabled = on

    def act(self, icon, title, sub="", ms=3000, prog=None, kind=""):
        """Событие на острове рабочего стола."""
        self.island.push("act", {"icon": icon, "title": title, "sub": sub, "ms": ms, "prog": prog, "kind": kind})

    def push(self, kind, data):
        if kind in ISLAND_KINDS: self.island.push(kind, data)
        if kind == "toast": self.act("ok", data.get("text", ""), "", data.get("ms", 2800))
        if self.win and self.ready:
            try: self.win.evaluate_js(f"window.phenix&&phenix.emit({json.dumps(kind)},{json.dumps(data, ensure_ascii=False)})")
            except Exception: pass

    def show(self, view=None):
        if self.win:
            self.win.show(); self.win.restore()
            if view: self.push("show", {"view": view})

    def start(self, hidden):
        import webview
        self.win = webview.create_window("Phenix", url=str(ui_path()), js_api=Api(self.app), width=1280, height=800, min_size=(980, 640),
                                         background_color="#121214", hidden=hidden, text_select=False)
        self.app.win = self.win

        def closing():           # крестик прячет окно, а не закрывает Phenix
            self.win.hide(); return False
        self.win.events.closing += closing
        if sys.platform == "win32":
            try: self.island.create(webview, self.island_wanted())
            except Exception: pass
        webview.start(private_mode=False, storage_path=str(self.storage))
