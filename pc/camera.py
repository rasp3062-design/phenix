"""Phenix Camera: кадры с камеры телефона → виртуальная камера «Phenix Camera» на ПК (только Windows)."""
import ctypes, io, sys
from pathlib import Path


class PhenixCamera:
    def __init__(self):
        self.dll = self.cam = None
        self.size = (0, 0)

    def _load(self):
        if self.dll:
            return self.dll
        here = Path(getattr(sys, "_MEIPASS", Path(__file__).parent))
        for p in (Path(sys.executable).parent / "drivers" / "PhenixCamera64.dll", here / "PhenixCamera64.dll"):
            if p.exists():
                dll = ctypes.CDLL(str(p))
                dll.scCreateCamera.restype = ctypes.c_void_p
                dll.scCreateCamera.argtypes = [ctypes.c_int, ctypes.c_int, ctypes.c_float]
                dll.scSendFrame.argtypes = [ctypes.c_void_p, ctypes.c_char_p]
                dll.scDeleteCamera.argtypes = [ctypes.c_void_p]
                dll.scIsConnected.restype = ctypes.c_bool
                dll.scIsConnected.argtypes = [ctypes.c_void_p]
                self.dll = dll
                return dll
        raise RuntimeError("Phenix Camera не установлена — переустановите Phenix")

    def start(self, w, h):
        self.stop()
        w, h = max(4, int(w) // 4 * 4), max(4, int(h) // 4 * 4)   # softcam требует кратность 4
        self.cam = self._load().scCreateCamera(w, h, 0.0)          # 0 = отдаём кадр сразу, как пришёл
        if not self.cam:
            raise RuntimeError("камера уже занята другой программой Phenix")
        self.size = (w, h)

    def frame(self, jpeg: bytes):
        if not self.cam:
            return
        from PIL import Image
        img = Image.open(io.BytesIO(jpeg)).convert("RGB")
        if img.size != self.size:
            img = img.resize(self.size)
        self.dll.scSendFrame(self.cam, img.tobytes("raw", "BGR"))  # BGR, 24 бита, строки сверху вниз

    def in_use(self):
        return bool(self.cam and self.dll.scIsConnected(self.cam))

    def stop(self):
        if self.cam:
            self.dll.scDeleteCamera(self.cam)
        self.cam = None
