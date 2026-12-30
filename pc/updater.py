"""Облачное обновление Phenix из GitHub Releases.

latest.json лежит в каждом релизе и отдаётся через CDN GitHub (без лимита API на 60 запросов в час),
в нём версия, ссылки, размеры и SHA-256 файлов. Скачанный установщик проверяется по размеру и SHA-256."""
import hashlib, json, os, sys, tempfile, threading, urllib.request

REPO = "rasp3062-design/phenix"
LATEST = f"https://github.com/{REPO}/releases/latest/download/latest.json"

try: from version import VERSION
except Exception: VERSION = "0.0.0"


def vtuple(v):
    out = []
    for p in str(v).lstrip("v").split("."):
        try: out.append(int(p))
        except ValueError: out.append(0)
    return tuple(out + [0] * (3 - len(out)))


def newer(remote, local=VERSION):
    """Своя сборка «0.0.0» (запуск из исходников) не обновляется."""
    return vtuple(local) > (0, 0, 0) and vtuple(remote) > vtuple(local)


def _get(url, timeout=20):
    req = urllib.request.Request(url, headers={"User-Agent": "Phenix-updater"})
    return urllib.request.urlopen(req, timeout=timeout)   # urllib сам берёт прокси из настроек Windows


def check():
    """Сведения о новой версии или None."""
    with _get(LATEST) as r: info = json.loads(r.read().decode("utf-8"))
    return info if newer(info.get("version", "0")) else None


def download(asset, progress=None, dest_dir=None):
    """Скачать файл из latest.json, проверить размер и SHA-256. Возвращает путь."""
    url, size, want = asset["url"], int(asset["size"]), asset["sha256"].lower()
    if not url.startswith(f"https://github.com/{REPO}/releases/download/"): raise ValueError("чужая ссылка в latest.json")
    path = os.path.join(dest_dir or tempfile.gettempdir(), url.rsplit("/", 1)[1])
    h, got = hashlib.sha256(), 0
    with _get(url, 60) as r, open(path + ".part", "wb") as f:
        while True:
            b = r.read(1 << 16)
            if not b: break
            f.write(b); h.update(b); got += len(b)
            if progress and size: progress(got / size)
    if got != size or h.hexdigest() != want:
        os.remove(path + ".part"); raise IOError("файл обновления повреждён — попробуйте ещё раз")
    os.replace(path + ".part", path)
    return path


def _runas(path):
    import ctypes
    r = ctypes.windll.shell32.ShellExecuteW(None, "runas", path, "--update", None, 1)
    if r <= 32: raise OSError("установка обновления отменена")


def run_setup(path):
    """Запустить установщик в режиме обновления.
    Обычно — через задачу PhenixUpdate (её создал установщик с правами администратора): Windows ничего не спрашивает.
    Если задачи нет (первое обновление со старой версии) — обычный запуск, Windows один раз спросит разрешение.
    Установщик сам закроет Phenix, обновит его и запустит снова."""
    import subprocess, threading
    sch = os.path.join(os.environ.get("SystemRoot", r"C:\Windows"), "System32", "schtasks.exe")
    try: ok = subprocess.run([sch, "/Run", "/TN", "PhenixUpdate"], capture_output=True, creationflags=0x08000000, timeout=20).returncode == 0
    except Exception: ok = False
    if not ok: return _runas(path)
    # установщик закроет этот процесс; если через минуту мы всё ещё живы — задача не сработала, спросим Windows
    t = threading.Timer(60, lambda: _runas(path)); t.daemon = True; t.start()


class Updater:
    """Проверка при запуске и раз в 6 часов; скачивание и установка по нажатию."""

    def __init__(self, app):
        self.app, self.info, self.busy, self.err = app, None, False, ""

    def state(self):
        return {"cur": VERSION, "new": self.info and self.info["version"], "busy": self.busy, "err": self.err}

    def loop(self):
        import time
        time.sleep(40)
        while True:
            try:
                self.info = check(); self.err = ""
                if self.info:
                    self.app.push("update", self.state())
                    self.app.act("down", f"Доступен Phenix {self.info['version']}", "Обновить — в окне Phenix или в меню значка", 6000)
                    self.app.send_json({"t": "update", "ver": self.info["version"], "apk": self.info.get("apk")})
            except Exception: pass   # нет интернета — проверим позже
            time.sleep(6 * 3600)

    def start(self): threading.Thread(target=self.loop, daemon=True).start()

    def install(self):
        """Скачать и поставить. Вызывается из окна или меню значка."""
        if self.busy: return self.state()
        try: self.info = check()   # каждый раз заново: за шесть часов могла выйти версия новее
        except Exception as e: self.err = "Нет связи с GitHub"; return self.state()
        if not self.info: self.err = ""; return self.state()
        self.busy, self.err = True, ""

        def work():
            try:
                import time
                last, shown, size = [-1], [0.0], int(self.info["setup"]["size"])
                def prog(p):
                    now = time.monotonic()
                    if p >= 1 or now - shown[0] > 0.25: shown[0] = now; self.app.push("update_prog", {"p": p, "got": int(p * size), "size": size})   # «34 из 105 МБ» в окне
                    n = int(p * 20)
                    if n != last[0]: last[0] = n; self.app.act("down", "Загружаю обновление", f"{int(p * 100)}%", 4000, prog=p)
                path = download(self.info["setup"], prog)
                self.app.act("ok", "Обновление загружено", "Устанавливаю — Phenix перезапустится сам", 6000)
                run_setup(path)   # установщик сам закроет Phenix, обновит и запустит снова
            except Exception as e:
                self.err = str(e) or "не получилось"; self.app.act("off", "Обновление не установилось", self.err, 5000)
            finally:
                self.busy = False; self.app.push("update", self.state())
        threading.Thread(target=work, daemon=True).start()
        return self.state()
