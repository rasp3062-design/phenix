"""Phenix на ПК: звук (микрофон телефона и саундпад → виртуальный микрофон), экран (кадры для телефона) и ввод (мышь и клавиатура с телефона)."""
import io, json, sys, threading, time, wave
from pathlib import Path

try:
    import numpy as np
    import sounddevice as sd
except Exception:   # без звуковых модулей остальной Phenix работает
    np = sd = None

RATE = 48000


CFG = Path.home() / ".phenix" / "audio.json"


class Out:
    """Один поток вывода в устройство. У каждого свои позиции звуков: устройства тикают с разной скоростью."""

    def __init__(self, mixer, candidates, mic):
        """candidates — то же устройство в разных звуковых системах Windows: пробуем по очереди."""
        self.m, self.mic = mixer, mic
        self.pads = {}                  # id → [samples float32, позиция, громкость, по кругу]
        self.stream, err = None, None
        for dev, api in candidates:
            extra = sd.WasapiSettings(auto_convert=True) if api == "Windows WASAPI" else None   # WASAPI: сам подстроит частоту
            for ch in (1, 2):           # некоторые устройства не умеют моно
                try:
                    st = sd.OutputStream(device=dev, samplerate=RATE, channels=ch, dtype="float32", blocksize=480, callback=self._cb, extra_settings=extra)
                    self.ch = ch; st.start(); self.stream, self.dev = st, dev; return
                except Exception as e:
                    err = e
                    try: st.close()
                    except Exception: pass
        raise OSError(f"устройство недоступно: {err}")

    def _cb(self, outdata, frames, t, status):
        out = self.m._mix(self, frames)
        for c in range(self.ch): outdata[:, c] = out

    def close(self):
        try: self.stream.stop(); self.stream.close()
        except Exception: pass


class Inp:
    """Ваш настоящий микрофон (гарнитура, наушники с микрофоном): его голос подмешивается в виртуальный микрофон вместе со звуками."""

    def __init__(self, mixer, candidates):
        self.m, self.stream, err = mixer, None, None
        for dev, api in candidates:
            extra = sd.WasapiSettings(auto_convert=True) if api == "Windows WASAPI" else None
            for ch in (1, 2):
                try:
                    st = sd.InputStream(device=dev, samplerate=RATE, channels=ch, dtype="float32", blocksize=480, callback=self._cb, extra_settings=extra)
                    st.start(); self.stream, self.dev = st, dev; return
                except Exception as e:
                    err = e
                    try: st.close()
                    except Exception: pass
        raise OSError(f"микрофон недоступен: {err}")

    def _cb(self, indata, frames, t, status):
        a = indata.mean(axis=1) if indata.shape[1] > 1 else indata[:, 0]
        with self.m.lock:
            self.m.voice = np.concatenate((self.m.voice, a.astype(np.float32)))[-RATE // 5:]   # не больше 0,2 с задержки
            self.m.level = max(self.m.level * 0.9, float(np.abs(a).max()))

    def close(self):
        try: self.stream.stop(); self.stream.close()
        except Exception: pass


class Mixer:
    """Голос с телефона и звуки саундпада → выбранное устройство (виртуальный микрофон VB-CABLE, наушники, колонки…)
    и, по желанию, ещё в несколько устройств, чтобы слышать звуки самому."""

    def __init__(self):
        self.lock = threading.Lock()
        self.mic = bytearray()          # PCM16 с телефона
        self.cache = {}                 # id → samples
        self.main = None                # Out основного устройства
        self.extra = {}                 # имя → Out «слышать также в»
        self.inp = None                 # Inp вашего микрофона
        self.voice = np.zeros(0, dtype=np.float32) if np is not None else None
        self.level = 0.0
        # inp — ваш микрофон для подмешивания (None — не подмешивать, "" — микрофон Windows по умолчанию); mute — другие вас не слышат
        # main — Phenix главный микрофон Windows (звуки слышны в программах с микрофоном «По умолчанию»), prev — каким был главный до этого
        base = {"out": None, "mon": [], "gain": 100, "inp": None, "mute": False, "main": False, "prev": None}
        try: self.cfg = base | json.loads(CFG.read_text(encoding="utf-8"))
        except Exception: self.cfg = base   # out None — сам ищет VB-CABLE

    # ---------- устройства ----------
    APIS = ("Windows WASAPI", "Windows DirectSound", "MME")   # WASAPI — полные имена и несколько потоков сразу

    def _api(self):
        apis = [a["name"] for a in sd.query_hostapis()]
        for want in self.APIS:
            if want in apis: return apis.index(want)
        return sd.default.hostapi

    def _candidates(self, name, inp=False):
        """Индексы устройства с этим именем в разных звуковых системах (в MME имя обрезано до 31 знака)."""
        apis = [a["name"] for a in sd.query_hostapis()]; devs = sd.query_devices(); res = []
        key = "max_input_channels" if inp else "max_output_channels"
        for want in self.APIS:
            if want not in apis: continue
            api = apis.index(want)
            if name == "":
                i = sd.query_hostapis(api)["default_input_device" if inp else "default_output_device"]
                if i >= 0: res.append((i, want))
                continue
            for i, d in enumerate(devs):
                if d["hostapi"] == api and d[key] > 0 and (d["name"] == name or (want == "MME" and len(d["name"]) >= 20 and name.startswith(d["name"]))):
                    res.append((i, want)); break
        return res

    def _outputs(self):
        api = self._api(); seen = {}
        for i, d in enumerate(sd.query_devices()):
            n = d["name"]
            if any(x in n for x in ("Primary Sound", "Первичный звуковой", "Sound Mapper", "Переназначение звуковых")): continue   # это «по умолчанию»
            if d["hostapi"] == api and d["max_output_channels"] > 0 and n not in seen: seen[n] = i
        return seen

    def _inputs(self):
        api = self._api(); seen = {}
        for i, d in enumerate(sd.query_devices()):
            n = d["name"]
            if any(x in n for x in ("Primary Sound", "Первичный звуковой", "Sound Mapper", "Переназначение звуковых", "CABLE Output", "Stereo Mix", "Стерео микшер")): continue
            if d["hostapi"] == api and d["max_input_channels"] > 0 and n not in seen: seen[n] = i
        return seen

    def find_cable(self):
        if not sd: return None
        return next((n for n in self._outputs() if "CABLE Input" in n), None)

    def devices(self):
        """Список для выбора в окне ПК и на телефоне."""
        if not sd: return {"list": [], "out": None, "mon": [], "err": "нет звуковых модулей"}
        try: outs = list(self._outputs())
        except Exception as e: return {"list": [], "out": None, "mon": [], "err": str(e)}
        cable = next((n for n in outs if "CABLE Input" in n), None)
        cur = self.cfg["out"] if self.cfg["out"] is not None else cable
        try: ins = list(self._inputs())
        except Exception: ins = []
        return {"list": outs, "out": cur, "mon": [m for m in self.cfg["mon"] if m == "" or m in outs], "cable": cable, "gain": self.cfg["gain"],
                "inputs": ins, "inp": self.cfg["inp"], "mute": bool(self.cfg["mute"]), "inp_ok": self.inp is not None,
                "main": bool(self.cfg["main"]), "prev": self.cfg["prev"]}

    def configure(self, out=None, mon=None, gain=None, inp=None, mute=None):
        """out — главное устройство (туда идёт голос и звуки), mon — где ещё слышать звуки саундпада,
        inp — ваш микрофон, который подмешивается к звукам ("-" — не подмешивать), mute — выключить голос для других, gain — его громкость."""
        before = (self.cfg["out"], list(self.cfg["mon"]), self.cfg["inp"])
        if out is not None: self.cfg["out"] = str(out)
        if mon is not None: self.cfg["mon"] = [str(m) for m in mon if str(m) != self.cfg.get("out")][:4]
        if gain is not None: self.cfg["gain"] = max(0, min(200, int(gain)))
        if inp is not None: self.cfg["inp"] = None if inp == "-" else str(inp)
        if mute is not None: self.cfg["mute"] = bool(mute)
        self._save()
        if before != (self.cfg["out"], list(self.cfg["mon"]), self.cfg["inp"]):
            self.close()                # потоки откроются заново уже в новые устройства
            self.start()
        return self.devices()

    def _save(self):
        try: CFG.parent.mkdir(parents=True, exist_ok=True); CFG.write_text(json.dumps(self.cfg, ensure_ascii=False), encoding="utf-8")
        except OSError: pass

    def _voice_dev(self):
        """Какой микрофон подмешивать. «По умолчанию» при включённом «главном микрофоне» — тот, что был главным до Phenix."""
        name = self.cfg.get("inp")
        if name == "" and self.cfg.get("main"): name = self.cfg.get("prev") or None
        if name and name.startswith("CABLE Output"): return None   # свой же выход — было бы эхо
        return name

    def start(self):
        """Если выбран ваш микрофон — сразу открыть его и виртуальный микрофон: голос идёт всегда, а не только когда играет звук."""
        if not sd: return
        if self.cfg.get("main"): self._make_main(True)   # после запуска Phenix снова главный микрофон
        name = self._voice_dev()
        if name is None: return
        if self.ensure() and not self.inp:
            try: self.inp = Inp(self, self._candidates(name, inp=True))
            except Exception: self.inp = None

    def _make_main(self, on):
        import winaudio
        ids = winaudio.mics()
        if on:
            cable = next((n for n in ids if n.startswith("CABLE Output")), None)
            return bool(cable) and winaudio.set_default(ids[cable])
        prev = self.cfg.get("prev")
        return prev in ids and winaudio.set_default(ids[prev])

    def _default_in(self):
        apis = [a["name"] for a in sd.query_hostapis()]
        if "Windows WASAPI" not in apis: return None
        i = sd.query_hostapis(apis.index("Windows WASAPI"))["default_input_device"]
        return sd.query_devices(i)["name"] if i >= 0 else None

    def set_main(self, on):
        """Звуки «в обычный микрофон»: Windows не пускает программы в настоящий микрофон, поэтому Phenix делает главным свой
        (CABLE Output) и пускает туда ваш голос из прежнего главного микрофона. Выключение возвращает прежний. Пустая строка — получилось."""
        import winaudio
        on = bool(on)
        if not sd: return "нет звуковых модулей"
        if on and not any(n.startswith("CABLE Output") for n in winaudio.mics()):
            return "нужен бесплатный драйвер VB-CABLE (vb-audio.com/Cable)"
        self.close()
        try: sd._terminate(); sd._initialize()   # Windows могла сменить главный микрофон — перечитать устройства
        except Exception: pass
        err = ""
        if on:
            cur = self._default_in()
            if cur and not cur.startswith("CABLE Output"): self.cfg["prev"] = cur
            if self.cfg["inp"] is None: self.cfg["inp"] = ""   # голос из прежнего главного микрофона
            self.cfg["out"] = None                               # звуки и голос — в виртуальный микрофон
            if not self._make_main(True): err = "Windows не дала сменить главный микрофон"
        elif self.cfg.get("main") and not self._make_main(False):
            err = "не удалось вернуть прежний микрофон — выберите его в «Параметры → Звук»"
        self.cfg["main"] = on and not err
        self._save(); self.start()
        return err

    def release(self):
        """При выходе из Phenix вернуть прежний главный микрофон: без Phenix голос в CABLE не идёт. При запуске Phenix вернёт свой."""
        if self.cfg.get("main"):
            try: self._make_main(False)
            except Exception: pass

    def set_mute(self, on=None):
        """Выключить/включить голос для других (on=None — переключить). Возвращает новое состояние."""
        self.configure(mute=(not self.cfg["mute"]) if on is None else bool(on)); return self.cfg["mute"]

    @property
    def monitor(self): return bool(self.cfg["mon"])

    @monitor.setter
    def monitor(self, on):              # старый переключатель «слышать в колонках ПК» с телефона
        if bool(on) != self.monitor: self.configure(mon=[""] if on else [])

    def ensure(self):
        if self.main or not sd: return self.main is not None
        out = self.cfg["out"]
        name = self.find_cable() if out is None else out
        if name is None: return False
        try: self.main = Out(self, self._candidates(name), True)
        except Exception: return False
        return True

    def _ensure_extra(self):
        for name in self.cfg["mon"]:
            if name in self.extra: continue
            try: self.extra[name] = Out(self, self._candidates(name), False)
            except Exception: pass

    # ---------- смешивание ----------
    def _mix(self, o, n):
        out = np.zeros(n, dtype=np.float32)
        g = 0.0 if self.cfg["mute"] else self.cfg["gain"] / 100
        with self.lock:
            if o.mic and len(self.voice):     # ваш микрофон (гарнитура)
                take = min(len(self.voice), n)
                if g: out[:take] += self.voice[:take] * g
                self.voice = self.voice[take:]
            if o.mic and self.mic:
                take = min(len(self.mic), n * 2)
                if g: out[:take // 2] += np.frombuffer(bytes(self.mic[:take]), dtype=np.int16).astype(np.float32) / 32768 * g
                del self.mic[:take]
                if len(self.mic) > RATE * 2: del self.mic[:len(self.mic) - RATE]   # не копим задержку больше ~0,5 с
            for pid in list(o.pads):
                s, pos, vol, loop = o.pads[pid]
                chunk = s[pos:pos + n]
                out[:len(chunk)] += chunk * vol
                pos += len(chunk)
                if pos >= len(s):
                    if loop: pos = 0
                    else: del o.pads[pid]; continue
                o.pads[pid][1] = pos
        return np.clip(out, -1, 1)

    # голос с телефона
    def mic_pcm(self, data):
        if self.ensure():
            with self.lock: self.mic.extend(data)

    # саундпад
    def store(self, pid, wav_bytes):
        with wave.open(io.BytesIO(wav_bytes)) as w:
            raw = w.readframes(w.getnframes()); ch = w.getnchannels(); rate = w.getframerate()
        s = np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768
        if ch > 1: s = s.reshape(-1, ch).mean(axis=1)
        if rate != RATE: s = np.interp(np.linspace(0, len(s), int(len(s) * RATE / rate), endpoint=False), np.arange(len(s)), s).astype(np.float32)
        self.cache[pid] = s

    def play(self, pid, vol=1.0, loop=False):
        if pid not in self.cache: return "нет звука на ПК — повторите загрузку"
        ok = self.ensure(); self._ensure_extra()
        outs = ([self.main] if ok else []) + list(self.extra.values())
        if not outs:
            return "выбранное устройство вывода недоступно" if self.cfg["out"] else "драйвер микрофона VB-CABLE не установлен"
        with self.lock:
            for o in outs: o.pads[pid] = [self.cache[pid], 0, float(vol), bool(loop)]
        return ""

    def stop(self, pid=None):
        with self.lock:
            for o in [self.main, *self.extra.values()]:
                if not o: continue
                if pid: o.pads.pop(pid, None)
                else: o.pads.clear()

    def close(self):
        outs = [self.main, *self.extra.values(), self.inp]; self.main = None; self.extra = {}; self.inp = None
        for o in outs:
            if o: o.close()


# ---------- экран ----------
class Screen:
    """Снимки экрана ПК в JPEG для телефона."""

    def __init__(self):
        self.sct = None
        self.size = (1, 1)

    def grab(self, max_w=1280, quality=60):
        import mss
        from PIL import Image
        if self.sct is None: self.sct = mss.mss()
        mon = self.sct.monitors[1]
        raw = self.sct.grab(mon)
        self.size = (mon["width"], mon["height"]); self.origin = (mon["left"], mon["top"])
        img = Image.frombytes("RGB", raw.size, raw.bgra, "raw", "BGRX")
        if img.width > max_w: img = img.resize((max_w, int(img.height * max_w / img.width)))
        buf = io.BytesIO(); img.save(buf, "JPEG", quality=quality, optimize=False)
        return buf.getvalue()


# ---------- ввод с телефона (Windows) ----------
if sys.platform == "win32":
    import ctypes
    from ctypes import wintypes

    user32 = ctypes.WinDLL("user32", use_last_error=True)
    INPUT_MOUSE, INPUT_KEYBOARD = 0, 1
    MOVE, LDOWN, LUP, RDOWN, RUP, WHEEL, ABS, VDESK = 0x1, 0x2, 0x4, 0x8, 0x10, 0x800, 0x8000, 0x4000
    KEYUP, UNICODE = 0x2, 0x4

    class MOUSEINPUT(ctypes.Structure):
        _fields_ = [("dx", wintypes.LONG), ("dy", wintypes.LONG), ("mouseData", wintypes.DWORD), ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD), ("dwExtraInfo", ctypes.c_size_t)]

    class KEYBDINPUT(ctypes.Structure):
        _fields_ = [("wVk", wintypes.WORD), ("wScan", wintypes.WORD), ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD), ("dwExtraInfo", ctypes.c_size_t)]

    class _U(ctypes.Union):
        _fields_ = [("mi", MOUSEINPUT), ("ki", KEYBDINPUT), ("pad", ctypes.c_byte * 32)]

    class INPUT(ctypes.Structure):
        _fields_ = [("type", wintypes.DWORD), ("u", _U)]

    def _send(*items):
        arr = (INPUT * len(items))(*items)
        user32.SendInput(len(items), arr, ctypes.sizeof(INPUT))

    def _mouse(flags, dx=0, dy=0, data=0):
        i = INPUT(); i.type = INPUT_MOUSE; i.u.mi = MOUSEINPUT(dx, dy, data & 0xFFFFFFFF, flags, 0, 0); return i

    def _key(vk=0, scan=0, flags=0):
        i = INPUT(); i.type = INPUT_KEYBOARD; i.u.ki = KEYBDINPUT(vk, scan, flags, 0, 0); return i

    VK = {"enter": 0x0D, "backspace": 0x08, "tab": 0x09, "esc": 0x1B, "left": 0x25, "up": 0x26, "right": 0x27, "down": 0x28, "win": 0x5B, "delete": 0x2E,
          # медиа и громкость ПК — работают в любом плеере, браузере и Spotify
          "play": 0xB3, "next": 0xB0, "prev": 0xB1, "mute": 0xAD, "voldown": 0xAE, "volup": 0xAF}

    def handle_input(m, screen):
        """x, y — доли экрана от 0 до 1 (так телефону не нужно знать разрешение ПК)."""
        k = m.get("k")
        if "x" in m:
            ax, ay = int(float(m["x"]) * 65535), int(float(m["y"]) * 65535)
            _send(_mouse(MOVE | ABS, ax, ay))
        if k == "click": _send(_mouse(LDOWN), _mouse(LUP))
        elif k == "down": _send(_mouse(LDOWN))
        elif k == "up": _send(_mouse(LUP))
        elif k == "rclick": _send(_mouse(RDOWN), _mouse(RUP))
        elif k == "dclick": _send(_mouse(LDOWN), _mouse(LUP), _mouse(LDOWN), _mouse(LUP))
        elif k == "scroll": _send(_mouse(WHEEL, data=int(-float(m.get("dy", 0)) * 120)))
        elif k == "rel": _send(_mouse(MOVE, int(m.get("dx", 0)), int(m.get("dy", 0))))
        elif k == "text":
            items = []
            for ch in str(m.get("text", ""))[:500]:
                items += [_key(scan=ord(ch), flags=UNICODE), _key(scan=ord(ch), flags=UNICODE | KEYUP)]
            if items: _send(*items)
        elif k == "key" and m.get("key") in VK:
            vk = VK[m["key"]]; _send(_key(vk), _key(vk, flags=KEYUP))
else:
    def handle_input(m, screen):
        pass
