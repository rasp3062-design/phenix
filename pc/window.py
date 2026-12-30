"""Окно Phenix на ПК (WebView2): тот же дизайн, что в макете. Закрытие окна прячет его в трей, Phenix продолжает работать."""
import json, os, sys, threading
from island import NativeIsland
from pathlib import Path


def ui_path():
    base = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent))
    return base / "ui" / "index.html"


def icon_path():
    """Логотип Phenix для окна и панели задач (без него Windows показывает значок Python)."""
    base = Path(sys._MEIPASS) if hasattr(sys, "_MEIPASS") else Path(__file__).resolve().parent.parent / "assets"
    p = base / "phenix.ico"
    return str(p) if p.exists() else None


def brand_process():
    """Своё имя приложения для Windows: окна Phenix собираются под логотипом Phenix, а не Python."""
    if sys.platform != "win32": return
    try: __import__("ctypes").windll.shell32.SetCurrentProcessExplicitAppUserModelID("Phenix")
    except Exception: pass


class Api:
    """Что может вызвать окно (window.pywebview.api.*). Все действия делает агент через app."""

    def __init__(self, app):
        self._app = app

    def ready(self): self._app.ui_ready()
    def pair(self): return self._app.pair_qr()          # QR и код покажет само окно
    def forget_phones(self): return self._app.forget_phones()
    def relay_get(self): return self._app.relay_get()
    def update_state(self): return self._app.update_state()
    def update_install(self): return self._app.update_install()
    def relay_set(self, url): return self._app.relay_set(url)
    def audio(self): return self._app.audio()
    def audio_set(self, out=None, mon=None, gain=None, inp=None, mute=None, main=None): return self._app.audio_set(out, mon, gain, inp, mute, main)
    def open_folder(self): self._app.open_folder()
    def open_file(self, path): self._app.open_file(path)
    # Ответы: ушло ли на самом деле. Без связи окно говорит об этом, а не «готово».
    def send_clip(self): return self._app.send_clip()
    def clip_auto(self, on=None): return self._app.clip_auto(on)
    def phones(self): return self._app.phones()
    def phone(self, what): return self._app.send_json({"t": "phone_cmd", "a": what})
    def request(self, what, on): return self._app.send_json({"t": "req", "what": what, "on": bool(on)})
    def phone_tap(self, x, y): self._app.send_json({"t": "tap", "x": float(x), "y": float(y)})
    def phone_nav(self, key): return self._app.send_json({"t": "nav", "k": key})

    def island(self, on): self._app.ui.island_set_mode("phenix" if on else "off")
    def island_style(self, s=None):
        """float — капсула под краем экрана, notch — вырез у верхнего края, clock — у часов на панели задач."""
        if s: self._app.ui.island_set_style(str(s))
        return self._app.ui.island_style()
    def island_on(self): return self._app.ui.island_mode()
    def island_mode(self, m=None):
        """phenix — капсула Phenix, windows — уведомления Windows, both — оба, off — выключено."""
        if m: self._app.ui.island_set_mode(str(m))
        return self._app.ui.island_mode()

    def send_file(self):
        import webview
        paths = self._app.win.create_file_dialog(webview.OPEN_DIALOG, allow_multiple=True) or []
        for p in paths: self._app.queue_file(p)
        return {"n": len(paths), "name": Path(paths[0]).name} if paths else None


ISLAND_KINDS = {"online", "phone", "media"}


class Window:
    def __init__(self, app, storage):
        self.app, self.storage, self.win, self.ready = app, storage, None, False
        self.island = NativeIsland(app)
        self._online = None
        self.cfg_path = Path(storage).parent / "ui.json"

    def _cfg(self):
        try: return json.loads(self.cfg_path.read_text("utf-8"))
        except Exception: return {}

    MODES = ("phenix", "windows", "both", "off")

    def island_mode(self):
        c = self._cfg(); m = c.get("island_mode")
        return m if m in self.MODES else ("phenix" if c.get("island", True) else "off")

    def island_wanted(self): return self.island_mode() in ("phenix", "both")

    def island_set_mode(self, m):
        if m not in self.MODES: return
        c = self._cfg(); c["island_mode"] = m; c["island"] = m != "off"; self.cfg_path.write_text(json.dumps(c), "utf-8")
        self.island.enabled = m in ("phenix", "both")
        self.push("island_mode", {"mode": m})
        if m in ("windows", "both"): self.app.notify("Phenix", "Так будут выглядеть события телефона")

    STYLES = ("float", "notch", "clock")

    def island_style(self):
        s = self._cfg().get("island_style"); return s if s in self.STYLES else "float"

    def island_set_style(self, s):
        if s not in self.STYLES: return
        c = self._cfg(); c["island_style"] = s; self.cfg_path.write_text(json.dumps(c), "utf-8")
        self.island.set_style(s)
        if s != "float" and self.island_mode() not in ("phenix", "both"): self.island_set_mode("both" if self.island_mode() == "windows" else "phenix")
        self.push("island_style", {"style": s})

    def _win_notify(self): return self.island_mode() in ("windows", "both")

    def act(self, icon, title, sub="", ms=3000, prog=None, kind=""):
        """Событие на острове рабочего стола (и/или в уведомлениях Windows)."""
        self.island.push("act", {"icon": icon, "title": title, "sub": sub, "ms": ms, "prog": prog, "kind": kind})
        if prog is None and self._win_notify(): self.app.notify(title, sub)   # прогресс в уведомления не шлём — только итог

    def push(self, kind, data):
        if kind in ISLAND_KINDS: self.island.push(kind, data)
        if kind == "online" and self._online != data.get("online"):
            was, self._online = self._online, bool(data.get("online"))
            if was is not None and self._win_notify():
                self.app.notify("Телефон подключён" if self._online else "Телефон отключился", (data.get("model") or "") if self._online else "Связь вернётся сама")
        if kind == "toast": self.act("ok", data.get("text", ""), "", data.get("ms", 2800))
        if self.win and self.ready:
            try: self.win.evaluate_js(f"window.phenix&&phenix.emit({json.dumps(kind)},{json.dumps(data, ensure_ascii=False)})")
            except Exception: pass

    def _on_drop(self, e):
        """Файлы, перетащенные в окно Phenix, уходят на телефон (папки пропускаем)."""
        try: files = [f.get("pywebviewFullPath") for f in (e.get("dataTransfer") or {}).get("files", [])]
        except Exception: files = []
        files = [f for f in files if f and os.path.isfile(f)]
        if not files:
            return self.push("drop_result", {"n": 0})
        n = 0
        for f in files:
            try: self.app.queue_file(f); n += 1
            except Exception: pass
        self.push("drop_result", {"n": n, "name": os.path.basename(files[0])})
        self.act("up", f"Отправляю: {os.path.basename(files[0])}" if n == 1 else f"Отправляю файлов: {n}", "", 3000)

    def _loaded(self):
        try:
            from webview.dom import DOMEventHandler
            self.win.dom.document.events.drop += DOMEventHandler(self._on_drop, True, True)
        except Exception as e:
            try: self.app.log(f"window drop: {e}")
            except Exception: pass

    def show_pair(self, info):
        """QR и код подключения — в окне Phenix (если окно ещё не готово, оно покажет их само при запуске)."""
        self.push("pair", info); self.show()

    def show(self, view=None):
        if self.win:
            self.win.show(); self.win.restore()
            if view: self.push("show", {"view": view})

    def start(self, hidden):
        import webview
        try: sw, sh = webview.screens[0].width, webview.screens[0].height
        except Exception: sw, sh = 1920, 1080
        w, h = min(1280, sw - 60), min(800, sh - 90)      # на экране 1280×1024 окно 1280 уходило за край
        self.win = webview.create_window("Phenix", url=str(ui_path()), js_api=Api(self.app), width=w, height=h, min_size=(min(980, w), min(640, h)),
                                         background_color="#121214", hidden=hidden, text_select=False)
        self.app.win = self.win

        def closing():           # крестик прячет окно, а не закрывает Phenix
            self.win.hide(); return False
        self.win.events.closing += closing
        self.win.events.loaded += self._loaded           # перетаскивание файлов в окно
        if sys.platform == "win32":
            try: self.island.create(webview, self.island_wanted(), self.island_style())
            except Exception: pass
        brand_process()
        ico = icon_path()
        webview.start(private_mode=False, storage_path=str(self.storage), **({"icon": ico} if ico else {}))
