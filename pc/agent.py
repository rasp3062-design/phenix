"""Phenix — агент для ПК.
Первый запуск:  python agent.py --pair      (QR для телефона)
Автозапуск:      python agent.py --install   (после перезагрузки агент поднимется и переподключится сам)
Отключить:       python agent.py --uninstall
Дальше:  python agent.py
Удалённый режим (необязательно): SYNC_SERVER=wss://sync.example.com SYNC_TOKEN=токен-реле
Защита: Ed25519 (кто есть кто) + X25519 (одноразовые ключи сессии) + HKDF + ChaCha20-Poly1305.
Реле видит только шифротекст. Локально и через реле действует один и тот же протокол."""
import asyncio, base64, hashlib, hmac, ipaddress, json, os, platform, re, secrets, socket, struct, subprocess, sys, time
from pathlib import Path
import ctypes, logging, random, shutil, threading
if sys.stdout is None: sys.stdout = sys.stderr = open(os.devnull, "w", encoding="utf-8")  # .exe без консоли
for _s in (sys.stdout, sys.stderr):  # вывод в файл или канал идёт в кодировке Windows (cp1251), где нет символов QR «█»
    try: _s.reconfigure(encoding="utf-8", errors="replace")
    except Exception: pass
from collections import OrderedDict
import psutil, pyperclip, qrcode, websockets
from cryptography.hazmat.primitives import hashes, serialization as ser
from cryptography.hazmat.primitives.asymmetric import ed25519, x25519
from cryptography.hazmat.primitives.ciphers.aead import ChaCha20Poly1305
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from zeroconf import ServiceInfo
from zeroconf.asyncio import AsyncZeroconf
from camera import PhenixCamera
from media import Mixer, Screen, handle_input
from window import Window
import updater

PORT = 47800
# Сервер для связи через интернет. Порядок: переменная SYNC_SERVER → ~/.phenix/config.json → встроенный адрес.
DEFAULT_RELAY = "wss://phenix-relay.rasp3062.workers.dev"   # бесплатный сервер Phenix (server/cloudflare), видит только шифротекст
def _cfg():
    try: return json.loads((Path.home() / ".phenix" / "config.json").read_text())
    except Exception: return {}
RELAY = (os.environ.get("SYNC_SERVER") or _cfg().get("relay", DEFAULT_RELAY) or "").rstrip("/")   # пустой адрес в config.json — «только дома»
RTOKEN = os.environ.get("SYNC_TOKEN") or _cfg().get("relay_token", "")
APK_URL = f"https://github.com/{updater.REPO}/releases/latest/download/Phenix.apk"   # приложение для телефона
CLIP_AUTO = [_cfg().get("clip_auto", True) is not False]   # скопированный на ПК текст сам уходит на телефон
CLIP_MANY = [_cfg().get("clip_many", False) is True]       # …и когда телефонов несколько: только если это включили сами
b64, unb = (lambda b: base64.b64encode(b).decode()), base64.b64decode
pub = lambda k: k.public_key().public_bytes(ser.Encoding.Raw, ser.PublicFormat.Raw)
OLD = Path.home() / ".phonesync"; D = Path.home() / ".phenix"
if OLD.exists() and not D.exists(): OLD.rename(D)
D.mkdir(exist_ok=True)
STF = D / "state.json"
ROOT = Path.home() / "Phenix"
INBOX, OUTBOX, SENT = ROOT / "inbox", ROOT / "outbox", ROOT / "sent"
for p in (INBOX, OUTBOX, SENT): p.mkdir(parents=True, exist_ok=True)

def write_safe(path, text):
    """Записать файл целиком или не трогать: сбой питания посреди записи не оставит обрезанных настроек."""
    tmp = path.with_name(f"{path.name}.{os.getpid()}-{threading.get_ident()}.tmp"); tmp.write_text(text, encoding="utf-8")
    for _ in range(20):
        try: os.replace(tmp, path); return
        except PermissionError: time.sleep(0.05)   # файл в этот миг читает другая программа
    path.write_text(text, encoding="utf-8"); tmp.unlink(missing_ok=True)

def set_cfg(**kw):
    cfg = _cfg(); cfg.update(kw); write_safe(D / "config.json", json.dumps(cfg, ensure_ascii=False))

def save(s): write_safe(STF, json.dumps(s)); os.chmod(STF, 0o600)
if STF.exists(): ST = json.loads(STF.read_text())
else:
    k = ed25519.Ed25519PrivateKey.generate()
    ST = {"sk": b64(k.private_bytes(ser.Encoding.Raw, ser.PrivateFormat.Raw, ser.NoEncryption())),
          "room": b64(secrets.token_bytes(16)), "peer": None, "psk": None}
    save(ST)
SK = ed25519.Ed25519PrivateKey.from_private_bytes(unb(ST["sk"]))

def peers():
    """Все запомненные телефоны. Раньше хранился один («peer») — переносим его в список."""
    lst = ST.get("peers")
    if lst is None: lst = ST["peers"] = [ST["peer"]] if ST.get("peer") else []
    return lst
ROOMB = unb(ST["room"])

def clip_on():
    """Уходит ли скопированный текст сам. Телефонов несколько — только если это включили уже при них: текст увидят все."""
    return CLIP_AUTO[0] and (len(peers()) < 2 or CLIP_MANY[0])

DELAY = 15
OS = platform.system()
logging.basicConfig(filename=D / "agent.log", level=logging.INFO, format="%(asctime)s %(message)s")
log = logging.info

# Только белый список: из сети в shell не попадает ни одной строки.
SIMPLE = {
    "Windows": {"lock": ["rundll32.exe", "user32.dll,LockWorkStation"], "sleep": ["rundll32.exe", "powrprof.dll,SetSuspendState", "0,1,0"]},
    "Linux": {"lock": ["loginctl", "lock-session"], "sleep": ["systemctl", "suspend"]},
    "Darwin": {"lock": ["pmset", "displaysleepnow"], "sleep": ["pmset", "sleepnow"]},
}.get(OS, {})
NOW = {  # выполняется в момент выключения (на Windows отсчёт ведёт сама система)
    "Linux": {"shutdown": ["systemctl", "poweroff"], "restart": ["systemctl", "reboot"]},
    "Darwin": {"shutdown": ["osascript", "-e", 'tell app "System Events" to shut down'],
               "restart": ["osascript", "-e", 'tell app "System Events" to restart']},
}.get(OS, {})

def run(cmd):
    try:
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=10)
        return r.returncode == 0, (r.stderr or r.stdout).strip()[:200]
    except Exception as e:
        return False, str(e)[:200]

def win_sleep():
    """Сон напрямую через Windows: rundll32 передаёт этой функции случайные параметры, и вместо сна может включиться гибернация без пробуждения по сети."""
    t = time.time()
    try:
        f = ctypes.WinDLL("powrprof").SetSuspendState; f.argtypes, f.restype = [ctypes.c_ubyte] * 3, ctypes.c_ubyte
        ok = f(0, 0, 0)   # вернётся, когда компьютер проснётся
    except OSError: ok = 0
    if not ok and time.time() - t < 3: log(f"sleep: {run(SIMPLE['sleep'])}")

class Power:
    """Ставит выключение/перезагрузку с отсчётом, умеет отмену и помнит команду через перезагрузку."""
    def __init__(s): s.timer = None; s.warn = None

    def schedule(s, kind, cid, notify):
        s.cancel(quiet=True)
        if OS == "Windows":
            ok, err = run(["shutdown", "/r" if kind == "restart" else "/s", "/t", str(DELAY)])
        else:
            ok, err = (kind in NOW), ("" if kind in NOW else "не поддерживается")
        if not ok:
            return False, err or "система отказала"
        ST["pending"] = {"id": cid, "a": kind, "boot": psutil.boot_time()}; save(ST)
        loop = asyncio.get_running_loop()
        s.warn = loop.call_later(max(1, DELAY - 2), lambda: asyncio.ensure_future(notify("going_down")))
        if OS != "Windows":
            s.timer = loop.call_later(DELAY, lambda: run(NOW[kind]))
        return True, ""

    def cancel(s, quiet=False):
        for h in (s.timer, s.warn):
            if h: h.cancel()
        s.timer = s.warn = None
        had = bool(ST.get("pending")); ST["pending"] = None; save(ST)
        if OS == "Windows" and not quiet:
            ok, _ = run(["shutdown", "/a"]); return ok or had
        return had or quiet

POWER = Power()
CAM = PhenixCamera()
MIX = Mixer()
SCREEN = Screen()
PADS = D / "pads"; PADS.mkdir(exist_ok=True)


class App:
    """Мост между окном и связью с телефоном. Окно работает в своём потоке, связь — в asyncio."""
    def __init__(self):
        self.loop = self.sess = self.win = None
        self.ui = Window(self, D / "webview")
        self.phone = {}
        self.tray = None

    def notify(self, title, text=""):
        """Уведомление Windows (значок Phenix у часов)."""
        try:
            if self.tray: self.tray.notify((text or " ")[:250], (title or "Phenix")[:60])
        except Exception as e: log(f"notify: {e}")

    def send_json(self, obj):
        """Отправить телефону. False — телефон не на связи, команда никуда не ушла."""
        s = self.sess
        if not (s and self.loop): return False
        asyncio.run_coroutine_threadsafe(s.send(b"J", J(obj)), self.loop); return True

    def push(self, kind, data): self.ui.push(kind, data)
    def act(self, *a, **k): self.ui.act(*a, **k)
    def ui_ready_island(self):
        self.ui.island.push("online", {"online": bool(self.sess), "model": self.phone.get("model")})
        if self.phone: self.ui.island.push("phone", self.phone)
    def ui_ready(self):
        self.ui.ready = True
        self.push("online", {"online": bool(self.sess), "model": self.phone.get("model")})
        if self.phone: self.push("phone", self.phone)
        self.push_files()
        if not peers() and ST.get("psk"):   # телефон ещё не подключён — сразу показываем QR и код
            self.push("pair", dict(PAIR_INFO) if PAIR_INFO and time.time() < CODE["until"] else pair(show=False))

    def push_files(self):
        def info(p, src):
            sz = p.stat().st_size
            return {"name": p.name, "path": str(p), "size": f"{sz / 1048576:.1f} МБ".replace(".", ","), "from": src, "t": p.stat().st_mtime}
        items = [info(p, "С телефона") for p in INBOX.iterdir() if p.is_file() and p.suffix != ".part"] + [info(p, "На телефон") for p in SENT.iterdir() if p.is_file()]
        self.push("files", sorted(items, key=lambda x: -x["t"])[:40])

    def queue_file(self, path):
        import shutil
        shutil.copy(path, unique(OUTBOX, Path(path).name))   # цикл отправки сам заберёт файл из outbox

    def send_clip(self):
        """ok — ушло, empty — в буфере нет текста (пустой отправлять нельзя: сотрёт буфер телефона), off — телефон не на связи."""
        if not self.sess: return "off"
        text = paste()[:20000]
        if not text: return "empty"
        return "ok" if self.send_json({"t": "clip", "text": text}) else "off"
    def clip_auto(self, on=None):
        """Отправлять ли скопированный на ПК текст на телефон без нажатия."""
        if on is not None:
            CLIP_AUTO[0] = bool(on); CLIP_MANY[0] = CLIP_AUTO[0] and len(peers()) > 1
            set_cfg(clip_auto=CLIP_AUTO[0], clip_many=CLIP_MANY[0])
        return clip_on()
    def phones(self): return len(peers())
    def pair_qr(self): return pair(show=False)
    def audio(self): return MIX.devices()
    def audio_set(self, out=None, mon=None, gain=None, inp=None, mute=None, main=None):
        err = MIX.set_main(main) if main is not None else ""
        d = MIX.configure(out, mon, gain, inp, mute) | ({"err_main": err} if err else {})
        self.send_json({"t": "audio_devs", **d})   # телефон тоже видит новый выбор
        return d
    def relay_get(self): return {"url": RELAY, "online": RELAY_UP[0]}
    def update_state(self): return UPD.state()
    def update_install(self): return UPD.install()
    def relay_set(self, url):
        """Адрес сервера для связи вне дома (wss://…). Пустой — только домашняя сеть. Телефоны узнают адрес сами при следующей связи."""
        global RELAY
        url = re.sub(r"/(health|ws)?$", "", str(url or "").strip())
        url = re.sub(r"^http(s?)://", r"ws\1://", url, flags=re.I)         # адрес из браузера тоже подходит
        if url and "://" not in url: url = "wss://" + url
        if url and not re.fullmatch(r"wss?://[\w.-]+(:\d+)?", url): return {"err": "Не похоже на адрес сервера. Пример: wss://1-2-3-4.sslip.io"}
        set_cfg(relay=url)
        RELAY = url; RELAY_UP[0] = False
        if self.loop:
            def kick():
                global RELAY_TASK
                if RELAY_TASK: RELAY_TASK.cancel()
                RELAY_TASK = asyncio.ensure_future(relay()) if RELAY else None
            self.loop.call_soon_threadsafe(kick)
            # подключённый телефон узнаёт адрес сразу — можно тут же уходить из дома
            self.send_json(hello())
        return self.relay_get()
    def forget_phones(self):
        """Забыть все телефоны: подключиться снова можно будет только по новому QR или коду."""
        ST["peers"], ST["peer"] = [], None; save(ST)
        for s in list(SESS):   # рвём связь со всеми телефонами: и дома, и через сервер
            s.dead = True      # с этого момента от телефона ничего не принимаем и ничего ему не шлём
            if self.loop: asyncio.run_coroutine_threadsafe(s.ch.close(), self.loop)
        return pair(show=False)
    def open_folder(self):
        if OS == "Windows": os.startfile(ROOT)
    def open_file(self, path):
        if OS == "Windows" and Path(path).resolve().is_relative_to(ROOT.resolve()): os.startfile(path)


APP = App()
UPD = updater.Updater(APP)
RECENT = OrderedDict()  # id команды -> последний ответ (телефон повторяет команду, пока не получит ответ)

# ---------- транспорты ----------
class TCP:
    def __init__(s, r, w): s.r, s.w = r, w
    async def send(s, b): s.w.write(struct.pack(">I", len(b)) + b); await s.w.drain()
    async def recv(s):
        n, = struct.unpack(">I", await s.r.readexactly(4))
        if not 0 < n <= 1 << 20: raise ValueError("bad frame")
        return await s.r.readexactly(n)
    async def close(s): s.w.close()

class WS:
    strict = False
    def __init__(s, ws): s.ws = ws
    async def send(s, b): await s.ws.send(b)
    async def recv(s):
        while True:
            m = await s.ws.recv()
            if isinstance(m, bytes): return m
            if s.strict and not json.loads(m).get("phone"): raise ConnectionError("телефон отключился")
    async def close(s): await s.ws.close()

class NewHello(Exception):
    """Через сервер пришло новое приветствие: телефон сменил сеть и подключается заново, а прежняя связь ещё не закрылась."""

# ---------- защищённая сессия ----------
class Session:
    dead = False   # телефон «забыли»
    def __init__(s, ch, sk, rk):
        s.ch, s.a, s.b, s.sn, s.rn, s.lock = ch, ChaCha20Poly1305(sk), ChaCha20Poly1305(rk), 0, 0, asyncio.Lock()
    async def send(s, kind, data):
        async with s.lock:
            if s.dead: raise ConnectionError("телефон забыли")
            n = s.sn; s.sn += 1  # счётчик = nonce: повтор или перестановка кадра рвут сессию
            await s.ch.send(s.a.encrypt(n.to_bytes(12, "big"), kind + data, None))
    async def recv(s):
        c = await s.ch.recv(); n = s.rn; s.rn += 1
        if s.dead: raise ConnectionError("телефон забыли")
        try: p = s.b.decrypt(n.to_bytes(12, "big"), c, None)
        except Exception:
            if isinstance(s.ch, WS) and c[:1] == b"H" and len(c) >= 129: raise NewHello(c) from None
            raise
        return p[:1], p[1:]

PAIR_TTL = 900   # QR и код действуют 15 минут

def psk_ok():
    """Одноразовый код из QR есть и ещё не устарел. Срок лежит в state.json: код мог создать другой запуск Phenix."""
    return bool(ST.get("psk")) and time.time() <= (ST.get("psk_until") or 0)

async def handshake(ch, wait=10, first=None):
    ST.update(json.loads(STF.read_text()))  # код сопряжения мог создать другой запуск Phenix
    m = first if first is not None else await asyncio.wait_for(ch.recv(), wait)
    if m[:1] != b"H" or len(m) < 129: raise ValueError("bad hello")
    ep, sp, sig, mac = m[1:33], m[33:65], m[65:129], m[129:161]
    known = any(hmac.compare_digest(sp, unb(x)) for x in peers())   # телефон уже знаком — пускаем без кода
    if not known and (not psk_ok() or not hmac.compare_digest(mac, hmac.new(unb(ST["psk"]), sp + ep, "sha256").digest())):
        try: await ch.send(b"R")   # телефон узнает, что его тут не помнят, и подскажет подключиться заново
        except Exception: pass
        raise PermissionError("телефон не сопряжён")
    ed25519.Ed25519PublicKey.from_public_bytes(sp).verify(sig, b"phenix1P" + ep + ROOMB)
    if not known:   # новый телефон: запоминаем навсегда, старые не забываем
        was = clip_on() and bool(peers())
        ST["peers"] = (peers() + [b64(sp)])[-8:]; ST["peer"], ST["psk"] = b64(sp), None; save(ST)   # код одноразовый
        CODE.update(code=None, until=0); APP.push("paired", {})
        if len(peers()) > 1:   # ещё один телефон: сам текст больше не уходит, пока это не включат снова
            if CLIP_MANY[0]: CLIP_MANY[0] = False; set_cfg(clip_many=False)
            APP.push("phones", {"n": len(peers()), "clip": False, "off": was})
        for n in ("pair-code.txt", "pair-pin.txt"):   # код использован — на диске ему делать нечего
            try: (D / n).unlink(missing_ok=True)
            except OSError: pass
    e = x25519.X25519PrivateKey.generate(); myep = pub(e)
    await ch.send(b"H" + myep + pub(SK) + SK.sign(b"phenix1C" + myep + ROOMB))
    shared = e.exchange(x25519.X25519PublicKey.from_public_bytes(ep))
    okm = HKDF(hashes.SHA256(), 64, hashlib.sha256(ep + myep).digest(), b"phenix1").derive(shared)
    ch.strict = True
    return Session(ch, okm[32:], okm[:32])

# ---------- работа с телефоном ----------
def safe_name(name):
    """Имя с телефона может содержать знаки, которых не бывает в Windows (? : * и другие): такой файл не создался бы и оборвал связь."""
    n = re.sub(r'[<>:"|?*\x00-\x1f]', "_", re.split(r"[\\/]", str(name))[-1]).rstrip(". ")
    if len(n) > 180: ext = Path(n).suffix[:20]; n = n[:180 - len(ext)] + ext   # слишком длинное имя Windows не создаст
    return n or "file"

def part(folder):
    """Имя для недокачанного файла: настоящее он получает, только когда дошёл целиком."""
    return folder / f"~phenix-{secrets.token_hex(6)}.part"

def clean_parts():
    for folder in (INBOX, PADS):   # остались, если Phenix закрылся посреди приёма
        for p in folder.glob("~phenix-*.part"):
            try: p.unlink()
            except OSError: pass

async def settle(src, name, pad):
    """Дать принятому файлу настоящее имя. None — не вышло. Антивирус может ненадолго держать новый файл, поэтому несколько попыток."""
    for _ in range(15):
        try:
            if pad: dst = PADS / (name[7:].rsplit(".", 1)[0] + ".wav"); os.replace(src, dst)
            else: dst = unique(INBOX, name); src.rename(dst)
            return dst
        except OSError as e: err = e; await asyncio.sleep(0.2)
    log(f"file settle: {type(err).__name__}"); src.unlink(missing_ok=True); return None

def unique(folder, name):
    name = Path(name).name or "file"; p = folder / name; i = 1
    while p.exists(): p = folder / f"{Path(name).stem} ({i}){Path(name).suffix}"; i += 1
    return p

_NET = {"t": time.time(), "b": psutil.net_io_counters().bytes_recv}
_GPU = {"cmd": shutil.which("nvidia-smi")}

def _net_mbit():
    now, b = time.time(), psutil.net_io_counters().bytes_recv
    dt = max(0.5, now - _NET["t"]); v = (b - _NET["b"]) * 8 / dt / 1e6
    _NET.update(t=now, b=b); return round(v, 1)

def _gpu():
    if not _GPU["cmd"]: return None   # только NVIDIA; для других видеокарт — нет данных
    try:
        out = subprocess.run([_GPU["cmd"], "--query-gpu=utilization.gpu,temperature.gpu", "--format=csv,noheader,nounits"],
                             capture_output=True, text=True, timeout=3, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)).stdout
        u, t = out.strip().splitlines()[0].split(",")
        return int(u), int(t)
    except Exception:
        return None

def _temp():
    try:
        for v in (psutil.sensors_temperatures() or {}).values():
            if v: return round(v[0].current)
    except Exception: pass
    return None

_STATUS = {"t": 0.0, "v": None}

def status():
    """Показатели ПК. Нужны и окну, и телефону — считаем не чаще раза в 1,5 с (иначе портится замер скорости сети)."""
    if _STATUS["v"] and time.time() - _STATUS["t"] < 1.5: return _STATUS["v"]
    _STATUS["v"] = _status(); _STATUS["t"] = time.time(); return _STATUS["v"]

def _status():
    b = psutil.sensors_battery(); g = _gpu()
    return {"t": "status", "host": platform.node(), "cpu": psutil.cpu_percent(), "ram": psutil.virtual_memory().percent,
            "ramTotal": round(psutil.virtual_memory().total / 2**30), "disk": psutil.disk_usage(Path.home().anchor).percent,
            "diskFree": round(psutil.disk_usage(Path.home().anchor).free / 2**30), "net": _net_mbit(),
            "gpu": g and g[0], "temp": _temp() or (g and g[1]),
            "bat": b and round(b.percent), "plugged": bool(b and b.power_plugged), "batLeft": b and b.secsleft if b and b.secsleft and b.secsleft > 0 else None}

J = lambda o: json.dumps(o).encode()

def paste():
    """Буфер обмена; если его держит другая программа — пусто, а не обрыв связи."""
    try: return pyperclip.paste() or ""
    except Exception: return ""

def _clip_dword(u, k, fmt):
    """Число, которое программа положила в буфер рядом с текстом, или None."""
    if not u.IsClipboardFormatAvailable(fmt) or not u.OpenClipboard(None): return None
    try:
        h = u.GetClipboardData(fmt); p = h and k.GlobalLock(h)
        if not p: return None
        try: return ctypes.c_uint32.from_address(p).value
        finally: k.GlobalUnlock(h)
    finally: u.CloseClipboard()

def clip_secret():
    """Помечен ли текст как секретный. Так Windows просят делать менеджеры паролей и браузеры: такой текст сам на телефон не уходит."""
    if OS != "Windows": return False
    try:
        u, k = ctypes.WinDLL("user32"), ctypes.WinDLL("kernel32")
        u.RegisterClipboardFormatW.argtypes = [ctypes.c_wchar_p]; u.OpenClipboard.argtypes = [ctypes.c_void_p]
        u.GetClipboardData.argtypes = [ctypes.c_uint]; u.GetClipboardData.restype = ctypes.c_void_p
        k.GlobalLock.argtypes = k.GlobalUnlock.argtypes = [ctypes.c_void_p]; k.GlobalLock.restype = ctypes.c_void_p
        fmt = u.RegisterClipboardFormatW
        if any(u.IsClipboardFormatAvailable(fmt(n)) for n in ("ExcludeClipboardContentFromMonitorProcessing", "Clipboard Viewer Ignore")): return True
        return any(_clip_dword(u, k, fmt(n)) == 0 for n in ("CanIncludeInClipboardHistory", "CanUploadToCloudClipboard"))
    except Exception as e:
        log(f"clip mark: {type(e).__name__}"); return True   # не смогли проверить — лучше не отправлять

def clip_seq(): return ctypes.windll.user32.GetClipboardSequenceNumber() if OS == "Windows" else 0

VIRTUAL = re.compile(r"vethernet|virtual|vmware|vmnet|vbox|hyper-v|wsl|docker|vpn|tap|tun|wireguard|zerotier|hamachi|tailscale|bluetooth", re.I)

def wake_targets():
    """MAC и широковещательный адрес сетевых карт в домашней сети: по ним телефон включит выключенный ПК (Wake-on-LAN)."""
    out, main = [], local_ip()
    try:
        stats = psutil.net_if_stats()
        for name, addrs in psutil.net_if_addrs().items():
            if not (name in stats and stats[name].isup): continue
            mac = next((a.address.replace("-", ":").lower() for a in addrs if a.family == psutil.AF_LINK), "")
            if not re.fullmatch(r"([0-9a-f]{2}:){5}[0-9a-f]{2}", mac) or mac == "00:00:00:00:00:00": continue
            for a in addrs:
                if a.family != socket.AF_INET or not a.netmask: continue
                net = ipaddress.ip_interface(f"{a.address}/{a.netmask}")
                if not net.ip.is_private or net.ip.is_link_local or net.ip.is_loopback: continue
                virt = bool(VIRTUAL.search(name)) and not (name.lower().startswith("vethernet") and not mac.startswith("00:15:5d"))   # внешний коммутатор Hyper-V работает с настоящим MAC
                out.append(((virt, a.address != main), {"mac": mac, "bc": str(net.network.broadcast_address)}))
    except Exception as e: log(f"wol: {type(e).__name__}")   # без этого списка связь всё равно работает
    return [t for _, t in sorted(out, key=lambda x: x[0])][:4]   # первой — настоящая карта, через которую ПК в сети; виртуальные — последними

def hello():
    """Первое сообщение телефону. relay — сервер для связи вне дома, fack — подтверждаем каждый принятый файл, wol — как включить этот ПК."""
    return {"t": "hello", "host": platform.node(), "boot": psutil.boot_time(), "relay": RELAY, "rt": RTOKEN, "fack": 1, "wol": wake_targets()}

async def command(sess, m):
    cid, a = str(m.get("id", ""))[:40], m.get("a")
    reply = lambda stage, **kw: sess.send(b"J", J({"t": "ack", "id": cid, "a": a, "stage": stage, **kw}))
    if cid in RECENT:  # повтор той же команды: не выполняем второй раз, только напоминаем ответ
        await sess.send(b"J", RECENT[cid]); return
    p = ST.get("pending") or {}
    if a in ("shutdown", "restart") and cid and cid in (p.get("id"), ST.get("done_cmd")):   # ответ потерялся, а ПК уже перезагрузился: второй раз не выключаем
        await reply("done" if cid == ST.get("done_cmd") or psutil.boot_time() > p["boot"] + 1 else "scheduled"); return
    await reply("accepted")
    if a in ("shutdown", "restart"):
        ok, err = POWER.schedule(a, cid, lambda st: reply(st))
        msg = {"t": "ack", "id": cid, "a": a, "stage": "scheduled" if ok else "failed", "in": DELAY, "err": err}
    elif a == "cancel":
        ok = POWER.cancel()
        msg = {"t": "ack", "id": cid, "a": a, "stage": "done" if ok else "failed", "err": "" if ok else "нечего отменять"}
    elif a == "sleep" and OS == "Windows":   # сначала ответ телефону, потом сон
        loop = asyncio.get_running_loop(); loop.call_later(1, lambda: loop.run_in_executor(None, win_sleep))
        msg = {"t": "ack", "id": cid, "a": a, "stage": "done", "err": ""}
    elif a in SIMPLE:
        ok, err = run(SIMPLE[a])
        msg = {"t": "ack", "id": cid, "a": a, "stage": "done" if ok else "failed", "err": err}
    else:
        msg = {"t": "ack", "id": cid, "a": a, "stage": "failed", "err": "неизвестная команда"}
    log(f"cmd {a} {cid}: {msg['stage']} {msg.get('err', '')}")
    RECENT[cid] = J(msg)
    while len(RECENT) > 50: RECENT.popitem(last=False)
    await sess.send(b"J", RECENT[cid])

LINKS = 0  # сколько телефонов на связи (для значка в трее)
SESS = []                  # все телефоны на связи, последний подключившийся — в конце
SENDING, RETRY, GIVEN = set(), {}, {}  # файлы из outbox: какие отправляются, какие повторить позже, какие дошли, но ещё не переложены в sent
FILES_DONE = OrderedDict()  # принятые с телефона файлы: если подтверждение потерялось, второй раз не сохраняем

async def serve(sess):
    global LINKS
    # Подключённым считаем телефон, который прислал хоть одно расшифрованное сообщение: приветствие можно подслушать и повторить, ключи сессии — нет
    first = await asyncio.wait_for(sess.recv(), 15)
    LINKS += 1; SESS.append(sess)
    APP.sess, APP.loop = sess, asyncio.get_running_loop()
    APP.push("online", {"online": True})
    try:
        await _serve(sess, first)
    finally:
        LINKS -= 1; SESS.remove(sess)
        if APP.sess is sess:   # остался другой телефон — работаем с ним, а не пишем «не подключён»
            APP.sess = SESS[-1] if SESS else None; APP.push("online", {"online": bool(APP.sess)})
        MIX.mic.clear(); MIX.stop()

async def _serve(sess, first):
    last = {"clip": paste()}
    await sess.send(b"J", J(hello()))
    if UPD.info: await sess.send(b"J", J({"t": "update", "ver": UPD.info["version"], "apk": UPD.info.get("apk")}))   # телефону тоже есть обновление
    p = ST.get("pending")
    if p and psutil.boot_time() > p["boot"] + 1:  # мы уже после перезагрузки
        if p["a"] == "restart": await sess.send(b"J", J({"t": "ack", "id": p["id"], "a": p["a"], "stage": "done"}))   # команда выполнена
        else: ST["pending"], ST["done_cmd"] = None, p["id"]; save(ST)   # компьютер снова включён: писать «выключен» поздно

    screen_task = None
    last_mirror = [0.0]
    # Телефон сообщает, сколько байт файла (b) и экрана (s) уже получил. Не шлём сильно вперёд: через медленный
    # мобильный интернет экран не копит отставание, а сервер-посредник — память. Старые телефоны молчат: got = None.
    sent, got = {"b": 0, "s": 0}, {"b": None, "s": None}
    # Телефон подтверждает файлы (старые версии — нет). Новый говорит об этом первым же сообщением, поэтому файлы не уйдут раньше, чем мы это узнаем
    hi = json.loads(first[1]) if first[0] == b"J" else {}
    phone_ack, acks = [hi.get("t") == "caps" and bool(hi.get("fack"))], {}   # acks: id файла → ожидание ответа

    async def stream(kind, key, data, ahead):
        while got[key] is not None and sent[key] - got[key] > ahead: await asyncio.sleep(0.01)
        sent[key] += len(data); await sess.send(kind, data)

    async def stream_screen(fps):
        while True:
            while got["s"] is not None and sent["s"] - got["s"] > 400_000: await asyncio.sleep(0.01)   # снимок делаем, только когда его есть куда слать: он всегда свежий
            t0 = time.time()
            jpg = await asyncio.to_thread(SCREEN.grab)
            await stream(b"S", "s", jpg, 400_000)
            await asyncio.sleep(max(0.0, 1 / fps - (time.time() - t0)))

    async def listen():
        nonlocal screen_task, first
        f = None; fname = ""; fid = ""; fsize = fgot = 0; fshown = -1
        def drop():   # закрыть и убрать недокачанный файл
            nonlocal f
            if not f: return
            p = Path(f.name)
            try: f.close()
            except OSError: pass
            f = None
            try: p.unlink()
            except OSError: pass
        async def answer(ok):
            if fid: await sess.send(b"J", J({"t": "file_ok", "id": fid, "ok": ok}))
        try:
            while True:
                k, d = first or await asyncio.wait_for(sess.recv(), 30); first = None
                if k == b"B":
                    if f:
                        try: f.write(d); fgot += len(d)
                        except OSError as e:   # нет места на диске — сказать телефону, а не рвать связь
                            log(f"file write: {e}"); drop(); APP.act("off", "Файл с телефона не сохранился", "Проверьте место на диске", 5000); await answer(False); continue
                        pc = fgot * 20 // fsize if fsize else 0
                        if pc != fshown and not fname.startswith("__pad__"):
                            fshown = pc; APP.act("down", "Файл с телефона", fname, 8000, fgot / fsize if fsize else 0)
                    continue
                if k == b"A":  # голос с микрофона телефона → виртуальный микрофон
                    MIX.mic_pcm(d); continue
                if k == b"M":  # экран телефона → окно Phenix (не чаще ~15 кадров в секунду)
                    if time.time() - last_mirror[0] > 0.066:
                        last_mirror[0] = time.time()
                        APP.push("mirror", "data:image/jpeg;base64," + base64.b64encode(d).decode())
                    continue
                if k == b"V":  # кадр камеры телефона (JPEG)
                    try: await asyncio.to_thread(CAM.frame, d)
                    except Exception as e: log(f"cam frame: {e}")
                    continue
                m = json.loads(d); t = m.get("t")
                if t == "ping":
                    continue
                if t == "got":
                    got.update(b=int(m.get("b", 0)), s=int(m.get("s", 0))); continue
                if t == "caps": phone_ack[0] = bool(m.get("fack")); continue
                if t == "file_ok":
                    w = acks.get(str(m.get("id")))
                    if w and not w.done(): w.set_result(bool(m.get("ok")))
                    continue
                if t == "seen":  # телефон увидел «перезагрузка завершена»
                    if (ST.get("pending") or {}).get("id") == m.get("id"): ST["pending"], ST["done_cmd"] = None, m.get("id"); save(ST)
                    continue
                if t == "cmd":
                    await command(sess, m)
                    continue
                if t == "cam_start":
                    try: CAM.start(m.get("w", 1280), m.get("h", 720)); await sess.send(b"J", J({"t": "cam", "on": True, "name": "Phenix Camera"})); APP.push("media", {"cam": True})
                    except Exception as e: await sess.send(b"J", J({"t": "cam", "on": False, "err": str(e)}))
                    continue
                if t == "cam_stop":
                    CAM.stop(); await sess.send(b"J", J({"t": "cam", "on": False})); APP.push("media", {"cam": False})
                    continue
                if t == "mic_start":
                    ok = MIX.ensure()
                    err = "" if ok else ("Выбранное на ПК устройство вывода недоступно — выберите другое в саундпаде." if MIX.cfg.get("out") else "На ПК нет драйвера микрофона VB-CABLE. Переустановите Phenix с галочкой «Драйвер микрофона».")
                    await sess.send(b"J", J({"t": "mic", "on": ok, "err": err}))
                    APP.push("media", {"mic": ok}); continue
                if t == "mic_stop":
                    MIX.mic.clear(); APP.push("media", {"mic": False}); continue
                if t == "mirror_start": APP.push("media", {"mirrorOn": True}); APP.ui.show("phone"); continue
                if t == "mirror_stop": APP.push("media", {"mirrorOn": False, "mirror": None}); continue
                if t == "screen_start":
                    if screen_task: screen_task.cancel()
                    screen_task = asyncio.create_task(stream_screen(max(2, min(20, int(m.get("fps", 12))))))
                    continue
                if t == "screen_stop":
                    if screen_task: screen_task.cancel(); screen_task = None
                    continue
                if t == "input":
                    await asyncio.to_thread(handle_input, m, SCREEN); continue
                if t == "phone":   # заряд, память и Wi‑Fi телефона — для виджетов на ПК
                    APP.phone.update({k: v for k, v in m.items() if k != "t"}); APP.push("phone", APP.phone); continue
                if t == "pad_play":
                    err = MIX.play(str(m.get("id")), m.get("vol", 1), m.get("loop", False))
                    if err: await sess.send(b"J", J({"t": "pad_err", "id": m.get("id"), "err": err}))
                    continue
                if t == "pad_stop": MIX.stop(m.get("id")); continue
                if t == "toast": APP.push("toast", {"text": str(m.get("text", ""))[:200]}); continue
                if t == "open_url":   # «Поделиться → Phenix» на телефоне: ссылка открывается в браузере ПК
                    url = str(m.get("url", "")).strip()[:4000]
                    if url.lower().startswith(("http://", "https://")) and url.isprintable():
                        import webbrowser; webbrowser.open(url, new=2)
                        APP.act("link", "Ссылка с телефона", url.split("//", 1)[1][:60], 3500)
                    continue
                if t == "pad_monitor": MIX.monitor = bool(m.get("on")); continue
                if t == "audio_devs":   # куда на ПК идут звуки саундпада и голос
                    await sess.send(b"J", J({"t": "audio_devs", **await asyncio.to_thread(MIX.devices)})); continue
                if t == "audio_set":
                    err = await asyncio.to_thread(MIX.set_main, m["main"]) if m.get("main") is not None else ""
                    d = await asyncio.to_thread(MIX.configure, m.get("out"), m.get("mon"), m.get("gain"), m.get("inp"), m.get("mute"))
                    if err: d["err_main"] = err
                    if m.get("main") is not None and not err: APP.act("mic", "Звуки идут в обычный микрофон" if d.get("main") else "Прежний микрофон возвращён", "Программы с микрофоном «По умолчанию»" if d.get("main") else "", 3000)
                    if m.get("mute") is not None: APP.act("mic", "Микрофон выключен" if d.get("mute") else "Микрофон включён", "Для других в Discord и играх", 2200)
                    await sess.send(b"J", J({"t": "audio_devs", **d})); APP.push("audio", d); continue
                if t == "pad_has":   # какие звуки саундпада уже есть на ПК
                    await sess.send(b"J", J({"t": "pad_has", "ids": [p.stem for p in PADS.glob("*.wav")]})); continue
                elif t == "clip":
                    last["clip"] = str(m["text"])[:20000]
                    try: pyperclip.copy(last["clip"])
                    except Exception as e: log(f"clip: {e}")
                    APP.act("clip", "Скопировано с телефона", last["clip"].replace("\n", " ")[:60], 3000)
                elif t == "file_start":
                    drop()
                    fid = str(m.get("id") or "")[:40]; fname = safe_name(m.get("name", "file"))
                    if fid and fid in FILES_DONE: await answer(True); continue   # этот файл уже принят
                    fsize = int(m.get("size") or 0); fgot = 0; fshown = -1
                    pad = fname.startswith("__pad__")   # звук саундпада — в свою папку, не в «Входящие»
                    try: f = open(part(PADS if pad else INBOX), "wb")
                    except OSError as e:   # не рвём связь: иначе телефон отправлял бы этот файл без конца
                        log(f"file open: {type(e).__name__}"); APP.act("off", "Файл с телефона не сохранился", fname[:60], 5000); await answer(False)
                elif t == "file_end" and f:
                    if m.get("size") is not None and int(m["size"]) != fgot:   # дошло не всё — телефон отправит ещё раз
                        log(f"file short: {fgot} of {m['size']}"); drop(); await answer(False); continue
                    tmp = Path(f.name)
                    try: f.close()
                    except OSError as e: log(f"file close: {e}"); drop(); await answer(False); continue
                    f = None
                    path = await settle(tmp, fname, fname.startswith("__pad__"))
                    if not path: APP.act("off", "Файл с телефона не сохранился", fname[:60], 5000); await answer(False); continue
                    if fid:
                        FILES_DONE[fid] = 1
                        while len(FILES_DONE) > 200: FILES_DONE.popitem(last=False)
                        await answer(True)
                    if path.parent == PADS:
                        try: MIX.store(path.stem, path.read_bytes())
                        except Exception as e: log(f"pad store: {e}")
                    else:
                        APP.push_files(); APP.act("ok", "Файл с телефона получен", path.name, 3500)
                        if APP.ui.ready: APP.ui.win.evaluate_js(f"window.phenix&&phenix.emit('toast',{json.dumps({'text': 'Файл с телефона: ' + path.name}, ensure_ascii=False)})")
        finally: drop()   # связь оборвалась посреди файла

    async def send_out(p):
        """Файл из outbox на телефон. В sent он переезжает, только когда телефон подтвердил, что сохранил его."""
        def later(title):   # файл занят другой программой: не рвём связь, попробуем позже
            if p.name not in RETRY: APP.act("off", title, f"{p.name}: попробую ещё раз через минуту", 5000)
            RETRY[p.name] = time.time() + 60
        try: st = p.stat(); sig = (st.st_size, st.st_mtime_ns)
        except OSError: return
        if GIVEN.get(p.name) != sig:   # уже дошедший файл, который не удалось переложить, второй раз не шлём
            try: fh = open(p, "rb")
            except OSError as e: log(f"outbox open: {type(e).__name__}"); return later("Файл занят другой программой")
            fid = secrets.token_hex(6); acks[fid] = asyncio.get_running_loop().create_future()
            try:
                total, done, shown = st.st_size, 0, -1
                await sess.send(b"J", J({"t": "file_start", "id": fid, "name": p.name, "size": total}))
                while True:
                    try: c = fh.read(49152)
                    except OSError as e: log(f"outbox read: {type(e).__name__}"); return later("Файл занят другой программой")
                    if not c: break
                    await stream(b"B", "b", c, 1 << 20); done += len(c)
                    pc = done * 20 // total if total else 0
                    if pc != shown: shown = pc; APP.act("up", "Отправляю на телефон", p.name, 8000, done / total if total else 0)
                await sess.send(b"J", J({"t": "file_end", "id": fid, "size": done}))
                if phone_ack[0]:
                    try: ok = await asyncio.wait_for(acks[fid], 60)
                    except asyncio.TimeoutError: ok = False
                    if not ok: return later("Телефон не сохранил файл")
            finally: acks.pop(fid, None); fh.close()
            GIVEN[p.name] = sig; APP.act("ok", "Отправлено на телефон", p.name, 3000)
        try: p.rename(unique(SENT, p.name))
        except OSError: RETRY[p.name] = time.time() + 20; return   # открыт в программе: переложим, когда закроют
        GIVEN.pop(p.name, None); RETRY.pop(p.name, None); APP.push_files()

    async def push():
        n = 0
        while True:
            if n % 5 == 0: await sess.send(b"J", J(status()))
            seq = clip_seq(); cur = paste()
            if cur and cur != last["clip"]:
                secret = clip_secret()
                if clip_seq() == seq:   # буфер не сменился, пока проверяли; иначе разберёмся через секунду
                    last["clip"] = cur
                    if clip_on() and not secret: await sess.send(b"J", J({"t": "clip", "text": cur[:20000]}))
            for p in list(OUTBOX.iterdir()):
                # файл получает один телефон — тот, с которым сейчас работает окно
                if sess is not APP.sess or p.name in SENDING or time.time() < RETRY.get(p.name, 0): continue
                try: fresh = not p.is_file() or time.time() - p.stat().st_mtime <= 2
                except OSError: continue
                if fresh: continue
                SENDING.add(p.name)
                try: await send_out(p)
                finally: SENDING.discard(p.name)
            n += 1; await asyncio.sleep(1)

    ts = [asyncio.create_task(x) for x in (listen(), push())]
    done, pend = await asyncio.wait(ts, return_when=asyncio.FIRST_COMPLETED)
    if screen_task: pend.add(screen_task)
    for t in pend: t.cancel()
    await asyncio.gather(*pend, return_exceptions=True)   # дождаться, чтобы хвост старой связи не попал в новую
    CAM.stop()  # телефон отключился — камера пропадает, а не висит с последним кадром
    errs = [e for e in (t.exception() for t in done) if e]
    if errs: raise next((e for e in errs if isinstance(e, NewHello)), errs[0])

async def lan(r, w):
    try:
        ch = TCP(r, w)
        first = await asyncio.wait_for(ch.recv(), 10)
        if first[:1] == b"C": await code_pair(ch, first); return
        await serve(await handshake(ch, first=first))
    except Exception as e: print("LAN:", type(e).__name__); await asyncio.sleep(1)  # пауза против перебора
    finally: w.close()

RELAY_UP = [False]; RELAY_TASK = None
async def relay():
    pause, proxy = 1, True   # сначала через прокси из настроек Windows; не вышло — напрямую, и так по очереди
    while True:
        up = False
        try:
            async with websockets.connect(f"{RELAY}/ws?role=pc&room={hashlib.sha256(ROOMB).hexdigest()}&token={RTOKEN}", ping_interval=15, ping_timeout=15, max_size=2**21, proxy=proxy) as ws:
                pause = 1; RELAY_UP[0] = up = True   # связь с сервером есть — сбрасываем паузу
                ch, hi = WS(ws), None
                while True:
                    try: await serve(await handshake(ch, None, hi)); break
                    except NewHello as e: hi, ch.strict = e.args[0], False   # отвечаем сразу, не переподключаясь к серверу
        except asyncio.CancelledError: RELAY_UP[0] = False; raise
        except Exception as e: log(f"relay: {type(e).__name__}")
        RELAY_UP[0] = False
        if not up: proxy = None if proxy else True
        await asyncio.sleep(pause + random.random()); pause = min(30, pause * 2)

# Код из 6 цифр для входа без камеры: телефон находит ПК в той же сети Wi‑Fi и обменивается с ним ключами,
# код подтверждает обмен. 15 минут и 5 попыток, потом вход по коду закрыт, пока на ПК не нажмут «Новый код». QR надёжнее: он защищает и от подмены в сети.
CODE_TRIES = 5
CODE = {"code": None, "until": 0.0, "tries": 0, "wrong": 0}   # tries — занятые попытки, вместе с теми, что ещё идут
PAIR_INFO = {}

def _pair_payload():
    return json.dumps({"v": 1, "pc": b64(pub(SK)), "room": ST["room"], "psk": ST["psk"], "relay": RELAY, "rt": RTOKEN}, separators=(",", ":"))

def _new_code():
    CODE.update(code=f"{secrets.randbelow(10**6):06d}", until=ST["psk_until"], tries=0, wrong=0)
    try: (D / "pair-pin.txt").write_text(CODE["code"], encoding="utf-8")   # установщик показывает код рядом с QR
    except OSError: pass

def pair_info():
    """QR (картинкой) и код для окна Phenix."""
    import io
    def png(text):
        q = qrcode.QRCode(border=2, box_size=10); q.add_data(text); q.make()
        buf = io.BytesIO(); q.make_image(fill_color="#0B1A13", back_color="white").save(buf, format="PNG")
        return "data:image/png;base64," + b64(buf.getvalue())
    c = CODE["code"] or ""
    return {"qr": png(_pair_payload()), "apk_qr": png(APK_URL), "first": not peers(), "code": f"{c[:3]} {c[3:]}" if c else "", "until": CODE["until"], "lan": local_ip()}

def pair(show=True):
    """Новый одноразовый код для ещё одного телефона. Уже подключённые телефоны остаются в памяти."""
    peers(); ST["psk"] = b64(secrets.token_bytes(16)); ST["psk_until"] = time.time() + PAIR_TTL; save(ST)
    d = _pair_payload(); _new_code()
    (D / "pair-code.txt").write_text(d, encoding="utf-8")   # установщик ждёт этот файл — пишем его первым
    PAIR_INFO.clear(); PAIR_INFO.update(pair_info())
    if show: APP.ui.show_pair(dict(PAIR_INFO))          # QR и код — прямо в окне Phenix
    return dict(PAIR_INFO)

async def code_pair(ch, m):
    """Вход по коду. Телефон: «C»+ключ. ПК: «C»+ключ. Телефон: «P»+шифр «ok» ключом из обмена и кода. ПК: «P»+данные как в QR."""
    ST.update(json.loads(STF.read_text())); code = CODE["code"]
    if len(m) != 33 or not code or time.time() > CODE["until"] or not psk_ok() or CODE["tries"] >= CODE_TRIES:
        await ch.send(b"N"); return
    CODE["tries"] += 1; proof = None   # попытку занимаем до ответа: иначе сотня одновременных соединений обходит предел
    try:
        e = x25519.X25519PrivateKey.generate(); myep = pub(e)
        await ch.send(b"C" + myep)
        shared = e.exchange(x25519.X25519PublicKey.from_public_bytes(m[1:33]))
        key = HKDF(hashes.SHA256(), 32, hashlib.sha256(m[1:33] + myep).digest(), b"phenix-code1" + code.encode()).derive(shared)
        proof = await asyncio.wait_for(ch.recv(), 15)
    finally:
        if proof is None and CODE["code"] == code: CODE["tries"] -= 1   # цифры не прислали — попытка не потрачена
    if CODE["code"] != code or time.time() > CODE["until"]:   # пока ждали, код сменили или закрыли
        await ch.send(b"N"); return
    aead = ChaCha20Poly1305(key)
    try: ok = proof[:1] == b"P" and aead.decrypt(bytes(12), proof[1:], b"phenix-code") == b"ok"
    except Exception: ok = False
    if not ok:
        CODE["wrong"] += 1; log(f"pair code: wrong ({CODE['wrong']})")
        if CODE["wrong"] >= CODE_TRIES:   # похоже на перебор: дальше только QR или новый код с экрана ПК
            CODE["code"] = None; (D / "pair-pin.txt").unlink(missing_ok=True)
            PAIR_INFO["code"] = ""; APP.push("pair_locked", {})
        await ch.send(b"N"); await asyncio.sleep(1); return
    CODE["tries"] -= 1   # верный код попытку не тратит
    await ch.send(b"P" + aead.encrypt(bytes(11) + b"\1", _pair_payload().encode(), b"phenix-code"))
    log("pair code: ok")

SVC = "_phenix._tcp.local."

def local_ip():
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.connect(("10.255.255.255", 1)); return s.getsockname()[0]
    except OSError:
        return None

async def announce():
    zc, info, ip = AsyncZeroconf(), None, None
    while True:
        cur = local_ip()
        if cur != ip:
            try:
                if info: await zc.async_unregister_service(info)
                info = None
                if cur:
                    info = ServiceInfo(SVC, f"Phenix-{ROOMB[:2].hex()}.{SVC}", addresses=[socket.inet_aton(cur)], port=PORT)
                    await zc.async_register_service(info)
                ip = cur; log(f"lan ip {ip}")
            except Exception as e:   # без этого сбой mDNS ронял весь агент: телефон больше не находил ПК
                info = None; log(f"mdns: {type(e).__name__}: {e}")
        await asyncio.sleep(10)

async def ui_loop():
    for p in PADS.glob("*.wav"):
        try: MIX.store(p.stem, p.read_bytes())
        except Exception: pass
    while True:
        try: APP.push("pc", await asyncio.to_thread(status))
        except Exception as e: log(f"ui: {e}")
        await asyncio.sleep(2)

async def main():
    clean_parts()
    threading.Thread(target=MIX.start, daemon=True).start()   # ваш микрофон → виртуальный микрофон, если выбран
    APP.loop = asyncio.get_running_loop()
    while True:  # сеть после перезагрузки может появиться не сразу — ждём, а не падаем
        try: srv = await asyncio.start_server(lan, "0.0.0.0", PORT); break
        except OSError as e: log(f"port busy: {e}"); await asyncio.sleep(5)
    global RELAY_TASK
    if RELAY: RELAY_TASK = asyncio.ensure_future(relay())
    await asyncio.gather(srv.serve_forever(), announce(), ui_loop())

TASK_SETTINGS = """<Settings>
    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>
    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>
  </Settings>"""

def task_xml(xml):
    """Задача без ограничений по умолчанию: работает от батареи и не останавливается через 72 часа."""
    new, n = re.subn(r"<Settings>.*?</Settings>", TASK_SETTINGS, xml, count=1, flags=re.S)
    return new if n else None

def _task_fix(name):
    """schtasks не умеет задать эти настройки ключами — берём готовую задачу, меняем настройки и сохраняем её же."""
    import tempfile
    tmp = Path(tempfile.gettempdir()) / f"phenix-task-{os.getpid()}.xml"
    try:
        r = subprocess.run(["schtasks", "/Query", "/TN", name, "/XML"], capture_output=True, timeout=10)
        xml = task_xml(r.stdout.decode("oem", "replace").strip()) if r.returncode == 0 else None
        if not xml: return False, "не прочитал задачу"
        tmp.write_text(xml, encoding="utf-16")
        return run(["schtasks", "/Create", "/TN", name, "/XML", str(tmp), "/F"])
    except Exception as e: return False, str(e)[:200]
    finally: tmp.unlink(missing_ok=True)

def autostart(on):
    exe = [sys.executable] if getattr(sys, "frozen", False) else [sys.executable, str(Path(__file__).resolve())]
    if OS == "Windows":
        if getattr(sys, "frozen", False): tr = f'"{exe[0]}" --hidden'
        else: tr = '"' + str(Path(sys.executable).with_name("pythonw.exe")) + f'" "{exe[1]}" --hidden'
        cmd = ["schtasks", "/Create", "/TN", "Phenix", "/SC", "ONLOGON", "/RL", "LIMITED", "/F", "/TR", tr] if on else ["schtasks", "/Delete", "/TN", "Phenix", "/F"]
        res = run(cmd); print(res)
        if on and res[0]:
            res = _task_fix("Phenix"); print(res)
            if not res[0]: log(f"autostart: {res[1]}")
    elif OS == "Linux":
        unit = Path.home() / ".config/systemd/user/phenix.service"
        if on:
            unit.parent.mkdir(parents=True, exist_ok=True)
            unit.write_text("[Unit]\nDescription=Phenix\nAfter=network-online.target\n\n[Service]\nExecStart="
                            + " ".join(exe) + " --hidden\nRestart=always\nRestartSec=3\n\n[Install]\nWantedBy=default.target\n")
            print(run(["systemctl", "--user", "daemon-reload"]), run(["systemctl", "--user", "enable", "--now", "phenix"]))
        else:
            print(run(["systemctl", "--user", "disable", "--now", "phenix"])); unit.unlink(missing_ok=True)
    elif OS == "Darwin":
        pl = Path.home() / "Library/LaunchAgents/app.phenix.agent.plist"
        if on:
            args = "".join(f"<string>{a}</string>" for a in exe)
            pl.write_text('<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict><key>Label</key><string>app.phenix.agent</string>'
                          f'<key>ProgramArguments</key><array>{args}</array><key>RunAtLoad</key><true/><key>KeepAlive</key><true/></dict></plist>')
            print(run(["launchctl", "load", "-w", str(pl)]))
        else:
            print(run(["launchctl", "unload", "-w", str(pl)])); pl.unlink(missing_ok=True)

def resource(name):
    base = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent.parent / "assets"))
    return base / name

def message(text):
    if OS == "Windows": ctypes.windll.user32.MessageBoxW(0, text, "Phenix", 0x40)
    else: print(text)

def single_instance():
    """Один Phenix на компьютере: второй запуск просит первый показать окно."""
    lock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    try:
        lock.bind(("127.0.0.1", PORT + 1)); lock.listen(4)
    except OSError:
        try:
            with socket.create_connection(("127.0.0.1", PORT + 1), timeout=2) as c: c.sendall(b"pair" if "--pair" in sys.argv else b"show")
        except OSError: pass
        return None
    def accept():
        import threading
        while True:
            c, _ = lock.accept()
            with c: msg = c.recv(16)
            if msg == b"pair": threading.Thread(target=pair, daemon=True).start()
            APP.ui.show()
    import threading; threading.Thread(target=accept, daemon=True).start()
    return lock

def gui(hidden):
    import threading, pystray
    from PIL import Image
    from window import brand_process; brand_process()     # до первого окна и значка у часов
    threading.Thread(target=lambda: asyncio.run(main()), daemon=True).start()
    UPD.start()   # облачные обновления: проверка при запуске и раз в 6 часов
    def title():
        return "Phenix — телефон на связи" if LINKS else "Phenix — ждёт телефон"
    icon = pystray.Icon("Phenix", Image.open(resource("phenix.ico")), title(), pystray.Menu(
        pystray.MenuItem("Открыть Phenix", lambda: APP.ui.show(), default=True),
        pystray.MenuItem("Подключить телефон (QR)", lambda: pair()),
        pystray.MenuItem("Остров", pystray.Menu(*[
            pystray.MenuItem(name, (lambda s: lambda: APP.ui.island_set_style(s))(st), checked=(lambda s: lambda _: APP.ui.island_style() == s)(st), radio=True)
            for st, name in (("float", "Капсула под краем экрана"), ("notch", "Вырез сверху, как камера"), ("clock", "У часов на панели задач"))] + [
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("Показывать остров", lambda: APP.ui.island_set_mode("off" if APP.ui.island_wanted() else "phenix"), checked=lambda _: APP.ui.island_wanted())])),
        pystray.MenuItem(lambda _: f"Обновить до {UPD.info['version']}" if UPD.info else "Проверить обновления", lambda: UPD.install()),
        pystray.MenuItem("Открыть папку Phenix", lambda: os.startfile(ROOT) if OS == "Windows" else None),
        pystray.MenuItem("Журнал", lambda: os.startfile(D / "agent.log") if OS == "Windows" else None),
        pystray.MenuItem("Выход", lambda i: (i.stop(), MIX.release(), os._exit(0))),
    ))
    def refresh():
        while True:
            try: icon.title = title()
            except Exception: pass
            time.sleep(3)
    icon.run_detached(); APP.tray = icon
    threading.Thread(target=refresh, daemon=True).start()
    APP.ui.start(hidden)      # окно — в главном потоке; закрытие прячет его в трей

if "--install" in sys.argv: autostart(True); sys.exit()
if "--uninstall" in sys.argv: autostart(False); MIX.release(); sys.exit()   # удаление: убрать автозапуск и вернуть прежний микрофон Windows
LOCK = single_instance()
if "--pair" in sys.argv and LOCK is not None: pair()   # если Phenix уже запущен, код создаёт он сам: два разных кода мешали бы друг другу
elif LOCK is not None and not peers(): pair(show=False)   # телефон ещё не подключён — готовим код заранее
if LOCK is None:  # Phenix уже работает: он сам примет телефон по новому коду
    if "--pair" not in sys.argv: message("Phenix уже работает. Значок — в правом нижнем углу, у часов.")
    sys.exit()
try:
    gui(hidden="--hidden" in sys.argv)
except Exception as e:  # нет графической среды — работаем без окна
    log(f"gui: {e}")
    asyncio.run(main())
