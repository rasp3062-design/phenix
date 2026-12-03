"""Окно Phenix на ПК (WebView2): тот же дизайн, что в макете. Закрытие окна прячет его в трей, Phenix продолжает работать."""
import json, sys, threading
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

    def send_file(self):
        import webview
        paths = self._app.win.create_file_dialog(webview.OPEN_DIALOG, allow_multiple=True) or []
        for p in paths: self._app.queue_file(p)
        return ", ".join(Path(p).name for p in paths) if paths else None


class Window:
    def __init__(self, app, storage):
        self.app, self.storage, self.win, self.ready = app, storage, None, False

    def push(self, kind, data):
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
        webview.start(private_mode=False, storage_path=str(self.storage))
