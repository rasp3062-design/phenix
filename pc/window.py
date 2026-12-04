"""Окно Phenix на ПК (WebView2): тот же дизайн, что в макете. Закрытие окна прячет его в трей, Phenix продолжает работать."""
import json, sys, threading
from island import NativeIsland
from pathlib import Path


def ui_path():
    base = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent))
    return base / "ui" / "index.html"


class Api:
    """Что может вызвать окно (window.pywebview.api.*). Все действия делает агент через app."""

    def __init__(self, app):
        self._app = app

    def ready(self): self._app.ui_ready()
    def pair(self): return self._app.pair_qr()          # QR и код покажет само окно
    def forget_phones(self): return self._app.forget_phones()
    def audio(self): return self._app.audio()
    def audio_set(self, out=None, mon=None, gain=None): return self._app.audio_set(out, mon, gain)
    def open_folder(self): self._app.open_folder()
    def open_file(self, path): self._app.open_file(path)
    def send_clip(self): self._app.send_clip()
    def phone(self, what): self._app.send_json({"t": "phone_cmd", "a": what})
    def request(self, what, on): self._app.send_json({"t": "req", "what": what, "on": bool(on)})
    def phone_tap(self, x, y): self._app.send_json({"t": "tap", "x": float(x), "y": float(y)})
    def phone_nav(self, key): self._app.send_json({"t": "nav", "k": key})

    def island(self, on): self._app.ui.island_set_mode("phenix" if on else "off")
    def island_on(self): return self._app.ui.island_mode()
    def island_mode(self, m=None):
        """phenix — капсула Phenix, windows — уведомления Windows, both — оба, off — выключено."""
        if m: self._app.ui.island_set_mode(str(m))
        return self._app.ui.island_mode()

    def send_file(self):
        import webview
        paths = self._app.win.create_file_dialog(webview.OPEN_DIALOG, allow_multiple=True) or []
        for p in paths: self._app.queue_file(p)
        return ", ".join(Path(p).name for p in paths) if paths else None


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
        if m in ("windows", "both"): self.app.notify("Phenix", "Так будут выглядеть события телефона")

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
        if sys.platform == "win32":
            try: self.island.create(webview, self.island_wanted())
            except Exception: pass
        webview.start(private_mode=False, storage_path=str(self.storage))
