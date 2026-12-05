"""Микрофон Windows по умолчанию: список микрофонов и смена главного (как в «Параметры → Звук → Ввод»).
Windows не даёт программам подмешивать звук в настоящий микрофон, поэтому Phenix делает главным свой
виртуальный микрофон (VB-CABLE) и пускает в него голос из вашего микрофона вместе со звуками саундпада."""
import ctypes, sys
from ctypes import wintypes

CAP = r"SOFTWARE\Microsoft\Windows\CurrentVersion\MMDevices\Audio\Capture"
NAME = "{a45c254e-df1c-4efd-8020-67d146a850e0},2"      # имя входа: «Микрофон»
ADAPTER = "{b3f8fa53-0004-438e-9003-51a46e139bfc},6"   # устройство: «MCHOSE V9 PRO»


def mics():
    """Включённые микрофоны: «Имя (Устройство)» → id для Windows."""
    if sys.platform != "win32": return {}
    import winreg
    res = {}
    try: root = winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, CAP)
    except OSError: return res
    with root:
        i = 0
        while True:
            try: g = winreg.EnumKey(root, i)
            except OSError: break
            i += 1
            try:
                with winreg.OpenKey(root, g) as d:
                    if winreg.QueryValueEx(d, "DeviceState")[0] != 1: continue   # 1 — устройство подключено и включено
                with winreg.OpenKey(root, g + r"\Properties") as p:
                    n, a = winreg.QueryValueEx(p, NAME)[0], winreg.QueryValueEx(p, ADAPTER)[0]
                res[f"{n} ({a})"] = "{0.0.1.00000000}." + g
            except OSError: pass
    return res


class _GUID(ctypes.Structure):
    _fields_ = [("a", ctypes.c_ulong), ("b", ctypes.c_ushort), ("c", ctypes.c_ushort), ("d", ctypes.c_ubyte * 8)]


def _guid(s):
    g = _GUID(); ctypes.oledll.ole32.CLSIDFromString(ctypes.c_wchar_p(s), ctypes.byref(g)); return g


def set_default(dev_id):
    """Сделать устройство главным для всех ролей (игры, связь, мультимедиа). True — получилось."""
    if sys.platform != "win32" or not dev_id: return False
    ole = ctypes.windll.ole32
    ole.CoInitialize(None)
    p = ctypes.c_void_p()
    # CPolicyConfigClient / IPolicyConfig — тот же интерфейс, которым пользуются «Параметры» Windows
    hr = ole.CoCreateInstance(ctypes.byref(_guid("{870af99c-171d-4f9e-af0d-e63df40c2bc9}")), None, 23,
                              ctypes.byref(_guid("{f8679f50-850a-41cf-9c72-430f290290c8}")), ctypes.byref(p))
    if hr != 0 or not p: return False
    vt = ctypes.cast(p, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p)))[0]
    try:
        f = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, ctypes.c_wchar_p, ctypes.c_int)(vt[13])   # SetDefaultEndpoint
        return all(f(p, dev_id, role) == 0 for role in (0, 1, 2))
    finally:
        ctypes.WINFUNCTYPE(ctypes.c_ulong, ctypes.c_void_p)(vt[2])(p)   # Release
