"""Phenix на ПК: звук (микрофон телефона и саундпад → виртуальный микрофон), экран (кадры для телефона) и ввод (мышь и клавиатура с телефона)."""
import io, sys, threading, time, wave
from pathlib import Path

try:
    import numpy as np
    import sounddevice as sd
except Exception:   # без звуковых модулей остальной Phenix работает
    np = sd = None

RATE = 48000


class Mixer:
    """Один поток вывода в виртуальный микрофон VB-CABLE: смешивает голос с телефона и звуки саундпада."""

    def __init__(self):
        self.lock = threading.Lock()
        self.mic = bytearray()          # PCM16 с телефона
        self.pads = {}                  # id → [samples float32, позиция, громкость, по кругу]
        self.cache = {}                 # id → samples
        self.monitor = False            # звуки саундпада ещё и в колонки
        self.stream = self.speakers = None
        self.device = None

    def find_cable(self):
        if not sd: return None
        for i, d in enumerate(sd.query_devices()):
            if "CABLE Input" in d["name"] and d["max_output_channels"] > 0:
                return i
        return None

    def ensure(self):
        if self.stream or not sd: return self.stream is not None
        self.device = self.find_cable()
        if self.device is None: return False
        self.stream = sd.OutputStream(device=self.device, samplerate=RATE, channels=1, dtype="float32", blocksize=480, callback=self._cb)
        self.stream.start()
        return True

    def _mix(self, n, with_mic):
        out = np.zeros(n, dtype=np.float32)
        with self.lock:
            if with_mic and self.mic:
                take = min(len(self.mic), n * 2)
                out[:take // 2] += np.frombuffer(bytes(self.mic[:take]), dtype=np.int16).astype(np.float32) / 32768
                del self.mic[:take]
                if len(self.mic) > RATE * 2: del self.mic[:len(self.mic) - RATE]   # не копим задержку больше ~0,5 с
            for pid in list(self.pads):
                s, pos, vol, loop = self.pads[pid]
                chunk = s[pos:pos + n]
                out[:len(chunk)] += chunk * vol
                pos += len(chunk)
                if pos >= len(s):
                    if loop: pos = 0
                    else: del self.pads[pid]; continue
                self.pads[pid][1] = pos
        return np.clip(out, -1, 1)

    def _cb(self, outdata, frames, t, status):
        outdata[:, 0] = self._mix(frames, True)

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
        if not self.ensure(): return "драйвер микрофона VB-CABLE не установлен"
        with self.lock: self.pads[pid] = [self.cache[pid], 0, float(vol), bool(loop)]
        if self.monitor and sd:
            try: sd.play(self.cache[pid] * float(vol), RATE)
            except Exception: pass
        return ""

    def stop(self, pid=None):
        with self.lock:
            if pid: self.pads.pop(pid, None)
            else: self.pads.clear()
        if self.monitor and sd:
            try: sd.stop()
            except Exception: pass

    def close(self):
        if self.stream: self.stream.stop(); self.stream.close(); self.stream = None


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

    VK = {"enter": 0x0D, "backspace": 0x08, "tab": 0x09, "esc": 0x1B, "left": 0x25, "up": 0x26, "right": 0x27, "down": 0x28, "win": 0x5B, "delete": 0x2E}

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
