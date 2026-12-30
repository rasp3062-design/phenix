"""Динамический остров на рабочем столе Windows.

Рисуется самим Phenix (Pillow) в полупрозрачном окне Windows (WS_EX_LAYERED + UpdateLayeredWindow):
вокруг капсулы нет никакого фона, а клики мимо неё проходят насквозь — Windows пропускает их там, где пиксели прозрачны.
(Через WebView2 так нельзя: под прозрачной страницей он всегда рисует серую подложку.)

В покое: точка связи, камера/микрофон/экран и заряд телефона. События раскрывают капсулу на пару секунд.
Нажатие — карточка телефона с быстрыми кнопками. В играх и видео на весь экран остров прячется.

Вид (style): float — капсула под верхним краем экрана; notch — вырез, приклеенный к верхнему краю, как камера
у телефона; clock — маленькая «капля» на панели задач рядом с часами, раскрывается вверх.

Файл, перетащенный на остров, уходит на телефон (OLE IDropTarget: пока файл над островом, тот раскрывается
и подсказывает «Отпустите…»).
"""
import ctypes, ctypes.wintypes as W, math, os, sys, threading, time
from PIL import Image, ImageChops, ImageDraw, ImageFont

ACC, RED, ORANGE, BLUE, SUB, TEXT = (43, 217, 107), (255, 90, 95), (255, 159, 10), (10, 132, 255), (163, 163, 170), (245, 245, 247)
SIZE = {"compact": (168, 34), "activity": (380, 54), "expanded": (400, 186), "drop": (360, 64)}
WW, WH = 440, 214           # окно (в точках при 100%): самый большой вид + запас на «пружину»
STYLES = ("float", "notch", "clock")
EAR = 10                    # «ушки» выреза: плавный переход от края экрана к острову
M = 10                      # отступ капсулы от края окна у вида «у часов»

LRESULT = ctypes.c_ssize_t
WNDPROC = ctypes.WINFUNCTYPE(LRESULT, W.HWND, W.UINT, W.WPARAM, W.LPARAM)
HOOKPROC = ctypes.WINFUNCTYPE(LRESULT, ctypes.c_int, W.WPARAM, W.LPARAM)


class MSLLHOOKSTRUCT(ctypes.Structure):
    _fields_ = [("pt", W.POINT), ("mouseData", W.DWORD), ("flags", W.DWORD), ("time", W.DWORD), ("extra", ctypes.c_size_t)]


class WNDCLASSEX(ctypes.Structure):
    _fields_ = [("cbSize", W.UINT), ("style", W.UINT), ("lpfnWndProc", WNDPROC), ("cbClsExtra", ctypes.c_int), ("cbWndExtra", ctypes.c_int),
                ("hInstance", W.HINSTANCE), ("hIcon", W.HICON), ("hCursor", W.HANDLE), ("hbrBackground", W.HBRUSH),
                ("lpszMenuName", W.LPCWSTR), ("lpszClassName", W.LPCWSTR), ("hIconSm", W.HICON)]


class BITMAPINFOHEADER(ctypes.Structure):
    _fields_ = [("biSize", W.DWORD), ("biWidth", W.LONG), ("biHeight", W.LONG), ("biPlanes", W.WORD), ("biBitCount", W.WORD),
                ("biCompression", W.DWORD), ("biSizeImage", W.DWORD), ("biXPelsPerMeter", W.LONG), ("biYPelsPerMeter", W.LONG),
                ("biClrUsed", W.DWORD), ("biClrImportant", W.DWORD)]


class BLEND(ctypes.Structure):
    _fields_ = [("op", ctypes.c_ubyte), ("flags", ctypes.c_ubyte), ("alpha", ctypes.c_ubyte), ("fmt", ctypes.c_ubyte)]


class MONITORINFO(ctypes.Structure):
    _fields_ = [("cbSize", W.DWORD), ("rcMonitor", W.RECT), ("rcWork", W.RECT), ("dwFlags", W.DWORD)]


def _api():
    u, g, k = ctypes.WinDLL("user32", use_last_error=True), ctypes.WinDLL("gdi32"), ctypes.WinDLL("kernel32")
    P, I, U = ctypes.c_void_p, ctypes.c_int, ctypes.c_uint
    for f, a, r in [
        (u.DefWindowProcW, [W.HWND, W.UINT, W.WPARAM, W.LPARAM], LRESULT),
        (u.RegisterClassExW, [ctypes.POINTER(WNDCLASSEX)], W.ATOM),
        (u.CreateWindowExW, [W.DWORD, W.LPCWSTR, W.LPCWSTR, W.DWORD, I, I, I, I, W.HWND, W.HMENU, W.HINSTANCE, P], W.HWND),
        (u.SetWindowPos, [W.HWND, W.HWND, I, I, I, I, U], W.BOOL),
        (u.ShowWindow, [W.HWND, I], W.BOOL),
        (u.UpdateLayeredWindow, [W.HWND, W.HDC, ctypes.POINTER(W.POINT), ctypes.POINTER(W.SIZE), W.HDC, ctypes.POINTER(W.POINT), W.DWORD, ctypes.POINTER(BLEND), W.DWORD], W.BOOL),
        (u.GetDC, [W.HWND], W.HDC), (u.ReleaseDC, [W.HWND, W.HDC], I),
        (u.SetTimer, [W.HWND, ctypes.c_size_t, U, P], ctypes.c_size_t),
        (u.GetMessageW, [ctypes.POINTER(W.MSG), W.HWND, U, U], W.BOOL),
        (u.TranslateMessage, [ctypes.POINTER(W.MSG)], W.BOOL), (u.DispatchMessageW, [ctypes.POINTER(W.MSG)], LRESULT),
        (u.GetCursorPos, [ctypes.POINTER(W.POINT)], W.BOOL), (u.GetForegroundWindow, [], W.HWND),
        (u.GetClassNameW, [W.HWND, W.LPWSTR, I], I), (u.GetWindowRect, [W.HWND, ctypes.POINTER(W.RECT)], W.BOOL),
        (u.MonitorFromWindow, [W.HWND, W.DWORD], W.HMONITOR), (u.GetMonitorInfoW, [W.HMONITOR, ctypes.POINTER(MONITORINFO)], W.BOOL),
        (u.LoadCursorW, [W.HINSTANCE, P], W.HANDLE), (u.SetCursor, [W.HANDLE], W.HANDLE),
        (g.CreateCompatibleDC, [W.HDC], W.HDC), (g.DeleteDC, [W.HDC], W.BOOL), (g.SelectObject, [W.HDC, W.HGDIOBJ], W.HGDIOBJ),
        (g.DeleteObject, [W.HGDIOBJ], W.BOOL),
        (g.CreateDIBSection, [W.HDC, ctypes.POINTER(BITMAPINFOHEADER), U, ctypes.POINTER(P), W.HANDLE, W.DWORD], W.HBITMAP),
        (k.GetModuleHandleW, [W.LPCWSTR], W.HMODULE),
        (u.FindWindowW, [W.LPCWSTR, W.LPCWSTR], W.HWND), (u.FindWindowExW, [W.HWND, W.HWND, W.LPCWSTR, W.LPCWSTR], W.HWND),
        (u.MonitorFromPoint, [W.POINT, W.DWORD], W.HMONITOR),
        (u.SetWindowsHookExW, [ctypes.c_int, HOOKPROC, W.HINSTANCE, W.DWORD], W.HHOOK),
        (u.UnhookWindowsHookEx, [W.HHOOK], W.BOOL), (u.CallNextHookEx, [W.HHOOK, ctypes.c_int, W.WPARAM, W.LPARAM], LRESULT),
    ]:
        f.argtypes, f.restype = a, r
    try:
        u.GetDpiForWindow.argtypes, u.GetDpiForWindow.restype = [W.HWND], U
    except AttributeError:
        pass
    return u, g, k


class FORMATETC(ctypes.Structure):
    _fields_ = [("cfFormat", ctypes.c_ushort), ("ptd", ctypes.c_void_p), ("dwAspect", W.DWORD), ("lindex", ctypes.c_long), ("tymed", W.DWORD)]


class STGMEDIUM(ctypes.Structure):
    _fields_ = [("tymed", W.DWORD), ("hGlobal", ctypes.c_void_p), ("pUnkForRelease", ctypes.c_void_p)]


HRESULT = ctypes.c_long
IID_IUNKNOWN = bytes.fromhex("00000000000000000000c00000000046".replace(" ", ""))
IID_IDROPTARGET = bytes.fromhex("22010000000000000000c00000000046")   # {00000122-0000-0000-C000-000000000046}


class DropTarget:
    """Минимальный COM-объект IDropTarget на ctypes: окно острова принимает файлы из Проводника."""
    _QI = ctypes.WINFUNCTYPE(HRESULT, ctypes.c_void_p, ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p))
    _REF = ctypes.WINFUNCTYPE(ctypes.c_ulong, ctypes.c_void_p)
    _ENTER = ctypes.WINFUNCTYPE(HRESULT, ctypes.c_void_p, ctypes.c_void_p, W.DWORD, ctypes.c_int64, ctypes.POINTER(W.DWORD))
    _OVER = ctypes.WINFUNCTYPE(HRESULT, ctypes.c_void_p, W.DWORD, ctypes.c_int64, ctypes.POINTER(W.DWORD))
    _LEAVE = ctypes.WINFUNCTYPE(HRESULT, ctypes.c_void_p)
    _GETDATA = ctypes.WINFUNCTYPE(HRESULT, ctypes.c_void_p, ctypes.POINTER(FORMATETC), ctypes.POINTER(STGMEDIUM))
    _QGD = ctypes.WINFUNCTYPE(HRESULT, ctypes.c_void_p, ctypes.POINTER(FORMATETC))

    def __init__(self, enter, over, leave, drop):
        self.ok = False
        def qi(this, riid, ppv):
            iid = ctypes.string_at(riid, 16)
            if iid in (IID_IUNKNOWN, IID_IDROPTARGET): ppv[0] = this; return 0
            ppv[0] = None; return 0x80004002 - (1 << 32)          # E_NOINTERFACE
        def eff(pe, ok): pe[0] = 1 if ok else 0                 # DROPEFFECT_COPY / NONE
        def on_enter(this, data, keys, pt, pe):
            self.ok = self._has_files(data); eff(pe, self.ok); self._safe(enter, self.ok); return 0
        def on_over(this, keys, pt, pe): eff(pe, self.ok); self._safe(over); return 0
        def on_leave(this): self._safe(leave); return 0
        def on_drop(this, data, keys, pt, pe):
            files = self._files(data); eff(pe, bool(files)); self._safe(drop, files); return 0
        self._fns = [self._QI(qi), self._REF(lambda t: 1), self._REF(lambda t: 1),
                     self._ENTER(on_enter), self._OVER(on_over), self._LEAVE(on_leave), self._ENTER(on_drop)]
        self._vt = (ctypes.c_void_p * 7)(*[ctypes.cast(f, ctypes.c_void_p) for f in self._fns])
        self._obj = ctypes.c_void_p(ctypes.addressof(self._vt))     # объект COM = указатель на таблицу методов

    @staticmethod
    def _safe(f, *a):
        try: f(*a)
        except Exception: pass

    @property
    def ptr(self): return ctypes.byref(self._obj)

    @staticmethod
    def _fmt(): return FORMATETC(15, None, 1, -1, 1)          # CF_HDROP, DVASPECT_CONTENT, TYMED_HGLOBAL

    def _method(self, data, idx, proto):
        vt = ctypes.cast(data, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p)))[0]
        return proto(vt[idx])

    def _has_files(self, data):
        try: return self._method(data, 5, self._QGD)(data, ctypes.byref(self._fmt())) == 0     # IDataObject::QueryGetData
        except Exception: return False

    def _files(self, data):
        out = []
        try:
            stg = STGMEDIUM()
            if self._method(data, 3, self._GETDATA)(data, ctypes.byref(self._fmt()), ctypes.byref(stg)) != 0: return out   # GetData
            sh = ctypes.WinDLL("shell32"); sh.DragQueryFileW.argtypes = [ctypes.c_void_p, ctypes.c_uint, ctypes.c_wchar_p, ctypes.c_uint]; sh.DragQueryFileW.restype = ctypes.c_uint
            n = sh.DragQueryFileW(stg.hGlobal, 0xFFFFFFFF, None, 0)
            for i in range(n):
                ln = sh.DragQueryFileW(stg.hGlobal, i, None, 0); buf = ctypes.create_unicode_buffer(ln + 1)
                sh.DragQueryFileW(stg.hGlobal, i, buf, ln + 1); out.append(buf.value)
            ole = ctypes.WinDLL("ole32"); ole.ReleaseStgMedium.argtypes = [ctypes.POINTER(STGMEDIUM)]; ole.ReleaseStgMedium(ctypes.byref(stg))
        except Exception:
            pass
        return out


def _plural(n, one, few, many):
    return one if n % 10 == 1 and n % 100 != 11 else few if 2 <= n % 10 <= 4 and not 12 <= n % 100 <= 14 else many


def _font(names, size):
    for n in names:
        try: return ImageFont.truetype(os.path.join(os.environ.get("WINDIR", r"C:\Windows"), "Fonts", n), size)
        except OSError: pass
    return ImageFont.load_default()


class NativeIsland:
    """Тот же интерфейс, что у прежнего острова на WebView2: create(), push(), enabled."""

    def __init__(self, app):
        self.app, self.hwnd, self.ready, self.enabled, self.hidden = app, None, False, True, True
        self.lock = threading.Lock()
        self.P = {"online": False, "bat": None, "charging": False, "storage": None, "wifi": None, "model": "Телефон", "cam": False, "mic": False, "mirror": False}
        self.state = "compact"; self.cur = list(SIZE["compact"]); self.frm = None; self.tgt = list(SIZE["compact"]); self.t0 = 0.0
        self.act = {"icon": "ok", "title": "", "sub": "", "prog": None, "kind": ""}
        self.back_at = 0.0; self.out_since = None; self.hover = None; self.buttons = []
        self.dirty = True; self.k = 1.0; self.pos = (0, 0); self.fonts = {}
        self.later = []   # (время, функция) — отложенные действия в потоке окна
        self.fade = 1.0
        self.style = "float"; self.restyle = False
        self.hook = None; self.away_click = False; self.scr = (0, 0, 0, 0)   # клик мимо раскрытой карточки

    # ---------- вид острова ----------
    def set_style(self, style):
        """Сменить вид на ходу: остров «схлопывается» и заново появляется уже на новом месте."""
        if style not in STYLES or style == self.style: return
        with self.lock:
            self.style = style; self.restyle = True; self.dirty = True

    def _size(self, s):
        """У часов остров в покое — маленькая «капля»: точка связи, значки и заряд, без лишнего."""
        if s == "compact" and self.style == "clock":
            P = self.P; n = sum(1 for key in ("cam", "mic", "mirror") if P[key])
            if not P["online"]: return (52, 28)
            return ((74 if P["bat"] is not None else 40) + 10 * n, 28)
        return SIZE[s]

    def _x0(self, w): return WW - M - w if self.style == "clock" else (WW - w) / 2
    def _y0(self, h): return WH - h if self.style == "clock" else 0

    def _pop(self):
        """Появление: капсула вырастает из маленькой и проявляется."""
        self.tgt = list(self._size(self.state))
        self.frm = [max(30.0, self.tgt[0] * 0.35), max(20.0, self.tgt[1] * 0.75)]; self.cur = list(self.frm); self.t0 = time.time(); self.fade = 0.0

    # ---------- снаружи (любой поток) ----------
    def create(self, _webview=None, enabled=True, style="float"):
        self.enabled = enabled
        if style in STYLES: self.style = style
        if sys.platform == "win32":
            threading.Thread(target=self._run, name="island", daemon=True).start()

    def push(self, kind, d):
        with self.lock:
            P = self.P
            if kind == "online":
                was = P["online"]; P["online"] = bool(d.get("online"))
                if d.get("model"): P["model"] = d["model"]
                if was != P["online"]:
                    self._activity("phone" if P["online"] else "off", "Телефон подключён" if P["online"] else "Телефон отключился",
                                   P["model"] if P["online"] else "Связь вернётся сама", 2600, None, "" if P["online"] else "bad")
            elif kind == "phone":
                low = P["bat"] is not None and P["bat"] >= 20 and (d.get("bat") or 100) < 20 and not d.get("charging")
                plug = not P["charging"] and d.get("charging") and P["bat"] is not None
                for key in ("bat", "charging", "storage", "wifi", "model"):
                    if key in d: P[key] = d[key]
                if low: self._activity("bat", "Телефон разряжается", f"Осталось {d.get('bat')}%", 4000, None, "bad")
                elif plug: self._activity("bat", "Телефон заряжается", f"{d.get('bat')}%", 2600)
            elif kind == "media":
                names = {"cam": ("Камера телефона включена", "Камера телефона выключена"), "mic": ("Микрофон телефона включён", "Микрофон телефона выключен"),
                         "mirror": ("Экран телефона показывается", "Показ экрана выключен")}
                for key, t in names.items():
                    if key in d and bool(d[key]) != P[key]:
                        P[key] = bool(d[key])
                        self._activity("phone" if key == "mirror" else key, t[0 if P[key] else 1], "", 2400, None, "" if P[key] else "bad")
            elif kind == "act":
                self._activity(d.get("icon", "ok"), d.get("title", ""), d.get("sub") or "", d.get("ms") or 3000, d.get("prog"), d.get("kind") or "")
            if self.state == "compact" and list(self._size("compact")) != self.tgt: self._go("compact")   # «капля» подстраивается под содержимое
            self.dirty = True

    # ---------- состояние (под self.lock) ----------
    def _activity(self, icon, title, sub="", ms=3000, prog=None, kind=""):
        if self.state in ("expanded", "drop"): return
        self.act = {"icon": icon, "title": title, "sub": sub, "prog": prog, "kind": kind}
        if self.state != "activity": self._go("activity")
        self.back_at = time.time() + ms / 1000

    def _go(self, s):
        self.state = s; self.frm = list(self.cur); self.tgt = list(self._size(s)); self.t0 = time.time(); self.dirty = True
        if s != "activity": self.back_at = 0

    # ---------- окно ----------
    def _run(self):
        try:
            self.u, self.g, self.kk = u, g, _ = _api()
            hinst = self.kk.GetModuleHandleW(None)
            self._proc = WNDPROC(self._wndproc)
            wc = WNDCLASSEX(ctypes.sizeof(WNDCLASSEX), 0, self._proc, 0, 0, hinst, None, u.LoadCursorW(None, ctypes.c_void_p(32512)), None, None, "PhenixIsland", None)
            u.RegisterClassExW(ctypes.byref(wc))
            ex = 0x00080000 | 0x00000008 | 0x00000080 | 0x08000000   # LAYERED | TOPMOST | TOOLWINDOW | NOACTIVATE
            self.hwnd = u.CreateWindowExW(ex, "PhenixIsland", "Phenix Island", 0x80000000, 0, 0, WW, WH, None, None, hinst, None)
            if not self.hwnd: return
            self._place()
            u.SetTimer(self.hwnd, 1, 15, None)       # анимация и наведение
            u.SetTimer(self.hwnd, 2, 1500, None)     # игры на весь экран, «поверх всех»
            self.ready = True
            self._drop_init()
            try: self.app.ui_ready_island()
            except Exception: pass
            self._watch()
            msg = W.MSG()
            while u.GetMessageW(ctypes.byref(msg), None, 0, 0) > 0:
                u.TranslateMessage(ctypes.byref(msg)); u.DispatchMessageW(ctypes.byref(msg))
        except Exception as e:
            try: self.app.log(f"island: {e}")
            except Exception: pass

    def _place(self):
        u, k0 = self.u, self.k
        try: self.k = (u.GetDpiForWindow(self.hwnd) or 96) / 96
        except Exception: self.k = 1.0
        k = self.k
        if k != k0: self.fonts = {}
        mi = MONITORINFO(); mi.cbSize = ctypes.sizeof(MONITORINFO)
        u.GetMonitorInfoW(u.MonitorFromPoint(W.POINT(0, 0), 1), ctypes.byref(mi))      # основной монитор
        r, wa = mi.rcMonitor, mi.rcWork; w, h = int(WW * k), int(WH * k)
        if self.style == "clock":
            self.pos = self._clock_pos(r, wa, w, h)
        else:
            self.pos = (r.left + (r.right - r.left - w) // 2, r.top + (0 if self.style == "notch" else int(6 * k)))
        self.dirty = True

    def _clock_pos(self, r, wa, w, h):
        """Капсула — на панели задач слева от часов и значков; если панель не снизу, то над правым нижним углом."""
        u, k = self.u, self.k
        try:
            tb = u.FindWindowW("Shell_TrayWnd", None)
            tr, nr = W.RECT(), W.RECT()
            if tb and u.GetWindowRect(tb, ctypes.byref(tr)):
                bottom_bar = tr.top > (r.top + r.bottom) // 2 and (tr.right - tr.left) > (tr.bottom - tr.top) and tr.top < r.bottom - 8
                notify = u.FindWindowExW(tb, None, "TrayNotifyWnd", None)
                if bottom_bar and notify and u.GetWindowRect(notify, ctypes.byref(nr)) and nr.left > tr.left:
                    right = nr.left - int(8 * k)
                    bottom = (tr.top + tr.bottom) // 2 + int(self._size("compact")[1] / 2 * k)
                    return (right - w + int(M * k), bottom - h)
        except Exception:
            pass
        return (wa.right - int(12 * k) - w + int(M * k), wa.bottom - int(12 * k) - h)

    # ---------- перетаскивание файлов на остров ----------
    def _drop_init(self):
        try:
            ole = ctypes.WinDLL("ole32"); ole.OleInitialize(None)
            ole.RegisterDragDrop.argtypes = [W.HWND, ctypes.c_void_p]; ole.RegisterDragDrop.restype = HRESULT
            self.dt = DropTarget(self._drag_enter, self._drag_over, self._drag_leave, self._drag_drop)
            r = ole.RegisterDragDrop(self.hwnd, self.dt.ptr)
            if r != 0: self.app.log(f"island: RegisterDragDrop {r:#x}")
        except Exception as e:
            try: self.app.log(f"island drop: {e}")
            except Exception: pass

    def _drag_enter(self, ok):
        with self.lock:
            self.drag_at = time.time()
            if self.state == "drop": return
            on = self.P["online"]
            self.act = ({"icon": "up", "title": "Отпустите — отправлю на телефон", "sub": (self.P["model"] or "Телефон") if on else "Телефон не на связи — отправлю, когда появится", "prog": None, "kind": "" if on else "warn"}
                        if ok else {"icon": "off", "title": "Сюда можно перетащить только файлы", "sub": "", "prog": None, "kind": "bad"})
            self._go("drop")

    def _drag_over(self):
        self.drag_at = time.time()

    def _drag_leave(self):
        with self.lock:
            if self.state == "drop": self._go("compact")

    def _drag_drop(self, files):
        with self.lock:
            if self.state == "drop": self._go("compact")
        files = [f for f in files if os.path.isfile(f)]
        if not files:
            with self.lock: self.later.append((time.time() + 0.35, lambda: self._activity("off", "Папки не отправляются", "Перетащите сами файлы", 3000, None, "bad")))
            return
        def send():
            bad = 0
            for f in files:
                try: self.app.queue_file(f)
                except Exception: bad += 1
            n = len(files) - bad
            title = (f"Отправляю: {os.path.basename(files[0])}" if n == 1 else f"Отправляю {n} {_plural(n, 'файл', 'файла', 'файлов')}") if n else "Не получилось взять файл"
            sub = ("на " + (self.P["model"] or "телефон")) if self.P["online"] else "Уйдёт, когда телефон подключится"
            with self.lock: self._activity("up" if n else "off", title, sub if n else "", 3200, None, "" if n and self.P["online"] else "warn" if n else "bad")
        with self.lock: self.later.append((time.time() + 0.35, lambda: threading.Thread(target=send, daemon=True).start()))

    # ---------- клик мимо раскрытой карточки — сразу свернуть ----------
    def _mouse(self, n, wp, lp):
        try:
            if n >= 0 and wp in (0x0201, 0x0204, 0x0207):          # нажата левая, правая или средняя кнопка
                pt = MSLLHOOKSTRUCT.from_address(lp).pt; x1, y1, x2, y2 = self.scr
                if not (x1 <= pt.x <= x2 and y1 <= pt.y <= y2): self.away_click = True
        except Exception:
            pass
        return self.u.CallNextHookEx(self.hook, n, wp, lp)

    def _hook_set(self, on):
        """Слежка за мышью нужна только пока карточка раскрыта — в остальное время хука нет."""
        u = self.u
        if on and not self.hook:
            self.away_click = False; self._hp = HOOKPROC(self._mouse)
            self.hook = u.SetWindowsHookExW(14, self._hp, self.kk.GetModuleHandleW(None), 0)   # WH_MOUSE_LL
        elif not on and self.hook:
            u.UnhookWindowsHookEx(self.hook); self.hook = None

    def _wndproc(self, h, m, wp, lp):
        try:
            if m == 0x0113:                                  # WM_TIMER
                self._tick() if wp == 1 else self._watch(); return 0
            if m == 0x0021: return 3                         # WM_MOUSEACTIVATE → не забирать фокус
            if m == 0x0202:                                  # WM_LBUTTONUP
                x, y = ctypes.c_short(lp & 0xFFFF).value, ctypes.c_short((lp >> 16) & 0xFFFF).value
                self._click(x, y); return 0
            if m == 0x0020 and self.hover:                   # WM_SETCURSOR: «рука» над кнопками
                self.u.SetCursor(self.u.LoadCursorW(None, ctypes.c_void_p(32649))); return 1
            if m == 0x02E0:                                  # WM_DPICHANGED
                self._place(); return 0
        except Exception:
            pass
        return self.u.DefWindowProcW(h, m, wp, lp)

    def _watch(self):
        """Прячемся в играх и видео на весь экран и держимся поверх остальных окон."""
        u = self.u; full = False
        try:
            fg = u.GetForegroundWindow()
            if fg and fg != self.hwnd:
                cls = ctypes.create_unicode_buffer(64); u.GetClassNameW(fg, cls, 64)
                if cls.value not in ("Progman", "WorkerW", "Shell_TrayWnd"):
                    r = W.RECT(); u.GetWindowRect(fg, ctypes.byref(r))
                    mi = MONITORINFO(); mi.cbSize = ctypes.sizeof(MONITORINFO); u.GetMonitorInfoW(u.MonitorFromWindow(fg, 2), ctypes.byref(mi))
                    m = mi.rcMonitor
                    full = (r.left, r.top, r.right, r.bottom) == (m.left, m.top, m.right, m.bottom)
        except Exception:
            pass
        if self.style == "clock" and not self.hidden:       # значки в трее добавились или пропали — часы сдвинулись
            old = self.pos; self._place()
            if self.pos != old: self.dirty = True
        hide = full or not self.enabled
        if hide != self.hidden:
            self.hidden = hide
            if not hide:
                with self.lock: self._pop(); self.dirty = True
            u.ShowWindow(self.hwnd, 0 if hide else 4)
        elif not hide:
            u.SetWindowPos(self.hwnd, W.HWND(-1), 0, 0, 0, 0, 0x0001 | 0x0002 | 0x0010)

    def _tick(self):
        now = time.time()
        if self.restyle:
            self.restyle = False; self._place()
            with self.lock: self._pop()
            if self.style == "clock": self.u.SetWindowPos(self.hwnd, W.HWND(-1), 0, 0, 0, 0, 0x0001 | 0x0002 | 0x0010)
        with self.lock:
            for item in [x for x in self.later if x[0] <= now]:
                self.later.remove(item); item[1]()
            if self.state == "activity" and self.back_at and now >= self.back_at: self._go("compact")
            if self.state == "drop" and now - getattr(self, "drag_at", now) > 8: self._go("compact")   # Windows не сообщил, что файл унесли
            # раскрытая карточка сворачивается, если мышь ушла с неё на 1,4 с
            pt = W.POINT(); self.u.GetCursorPos(ctypes.byref(pt))
            w, h = self.cur; x0 = self._x0(w)
            lx, ly = (pt.x - self.pos[0]) / self.k, (pt.y - self.pos[1]) / self.k - self._y0(h)
            inside = x0 <= lx <= x0 + w and 0 <= ly <= h
            k = self.k; fw, fh = max(w, self.tgt[0]), max(h, self.tgt[1]); fx = self._x0(fw)   # пока карточка растёт — её итоговый размер
            self.scr = (self.pos[0] + int(fx * k), self.pos[1] + int(self._y0(fh) * k), self.pos[0] + int((fx + fw) * k), self.pos[1] + int((self._y0(fh) + fh) * k))
            if self.state == "expanded" and self.away_click:
                self.away_click = False; self._go("compact")
            elif self.state == "expanded":
                if inside: self.out_since = None
                elif self.out_since is None: self.out_since = now
                elif now - self.out_since > 1.4: self._go("compact")
            hv = next((a for (x1, y1, x2, y2, a) in self.buttons if x1 <= lx <= x2 and y1 <= ly <= y2), None) if inside else None
            if hv != self.hover: self.hover = hv; self.dirty = True
            anim = self.frm is not None
            if anim:
                t = min(1.0, (now - self.t0) / 0.46); c1 = 1.25
                e = 1 + (c1 + 1) * (t - 1) ** 3 + c1 * (t - 1) ** 2      # «пружина» с лёгким перелётом
                self.cur = [self.frm[i] + (self.tgt[i] - self.frm[i]) * e for i in (0, 1)]
                self.fade = min(1.0, max(0.0, (now - self.t0 - 0.1) / 0.3))
                if t >= 1: self.frm = None; self.cur = list(self.tgt); self.fade = 1.0
            self._hook_set(self.state == "expanded" and not self.hidden)
            if not (anim or self.dirty) or self.hidden: return
            self.dirty = False
            img = self._render()
        self._blit(img)

    def _click(self, x, y):
        with self.lock:
            w, h = self.cur; x0 = self._x0(w)
            lx, ly = x / self.k, y / self.k - self._y0(h)
            if not (x0 <= lx <= x0 + w and 0 <= ly <= h) or self.state == "drop": return
            if self.state == "expanded":
                a = next((a for (x1, y1, x2, y2, a) in self.buttons if x1 <= lx <= x2 and y1 <= ly <= y2), None)
                if not a: return
                self._go("compact")
                soon = time.time() + 0.45
                off = lambda: self._activity("off", "Телефон не на связи", "Откройте Phenix на телефоне", 3500, None, "bad")
                if a == "ring":
                    ok = self._send({"t": "phone_cmd", "a": "ring"})
                    self.later.append((soon, (lambda: self._activity("ring", "Звоню на телефон", "Нажмите «Нашёл» на телефоне", 3500, None, "warn")) if ok else off))
                elif a == "silent":
                    if not self._send({"t": "phone_cmd", "a": "silent"}): self.later.append((soon, off))
                elif a == "clip":
                    def clip():
                        try: r = self.app.send_clip()
                        except Exception: r = "off"
                        show = {"ok": lambda: self._activity("clip", "Текст отправлен на телефон", "", 2400),
                                "empty": lambda: self._activity("off", "В буфере нет текста", "Сначала скопируйте его", 3000, None, "warn")}.get(r, off)
                        with self.lock: self.later.append((max(soon, time.time()), show))
                    threading.Thread(target=clip, daemon=True).start()
                elif a == "open": threading.Thread(target=self._safe, args=(self.app.ui.show,), daemon=True).start()
            else:
                self.out_since = None; self._go("expanded")

    def _send(self, obj):
        try: return bool(self.app.send_json(obj))
        except Exception: return False

    @staticmethod
    def _safe(f, *a):
        try: f(*a)
        except Exception: pass

    # ---------- рисование ----------
    def _f(self, kind, size):
        key = (kind, size)
        if key not in self.fonts:
            names = {"b": ["seguisb.ttf", "segoeuib.ttf", "arialbd.ttf"], "r": ["segoeui.ttf", "arial.ttf"]}[kind]
            self.fonts[key] = _font(names, max(6, round(size * self.k)))
        return self.fonts[key]

    def _render(self):
        k, S = self.k, 2                                  # фигуры рисуем в 2 раза крупнее и уменьшаем — края гладкие
        cw, ch = int(WW * k), int(WH * k)
        w, h = self.cur; x0 = self._x0(w)
        r = 30 if self.state == "expanded" else h / 2
        r = min(r, h / 2, w / 2)
        big = Image.new("L", (cw * S, ch * S), 0); bd = ImageDraw.Draw(big)
        box = [x0 * k * S, 0, (x0 + w) * k * S, h * k * S]
        if self.style == "notch":
            # верх — заодно с краем экрана, внизу скругления, по бокам вогнутые «ушки», как у выреза под камеру
            bd.rounded_rectangle(box, radius=r * k * S, fill=255, corners=(False, False, True, True))
            e = EAR * k * S
            for ex, cx in ((box[0] - e, box[0] - e), (box[2], box[2] + e)):
                bd.rectangle([ex, 0, ex + e, e], fill=255)
                bd.ellipse([cx - e, 0, cx + e, 2 * e], fill=0)
        else:
            bd.rounded_rectangle(box, radius=r * k * S, fill=255)
        mask = big.resize((cw, ch), Image.LANCZOS)
        base = Image.new("RGBA", (cw, ch), (0, 0, 0, 0)); base.putalpha(mask)

        hi = Image.new("RGBA", (cw * S, ch * S), (0, 0, 0, 0))      # значки, кольца, плашки
        lo = Image.new("RGBA", (cw, ch), (0, 0, 0, 0))             # текст — сразу в своём размере, так он чётче
        self.buttons = []
        getattr(self, "_draw_" + self.state)(ImageDraw.Draw(hi), ImageDraw.Draw(lo), x0, w, h, S)
        layer = hi.resize((cw, ch), Image.LANCZOS); layer.alpha_composite(lo)
        a = layer.getchannel("A")
        fade = getattr(self, "fade", 1.0)
        if fade < 1: a = a.point(lambda v: int(v * fade))
        layer.putalpha(ImageChops.multiply(a, mask))                # содержимое не вылезает за капсулу
        base.alpha_composite(layer)
        if fade < 1 and self.frm is not None:                       # при появлении проявляется и сама капсула
            base.putalpha(base.getchannel("A").point(lambda v: int(v * (0.35 + 0.65 * fade))))
        y0 = round(self._y0(h) * k)
        if y0 > 0:                                                  # вид «у часов» растёт вверх
            out = Image.new("RGBA", (cw, ch), (0, 0, 0, 0)); out.paste(base.crop((0, 0, cw, ch - y0)), (0, y0)); return out
        return base

    def _blit(self, img):
        u, g = self.u, self.g
        cw, ch = img.size
        r, gg, b, a = img.split()
        r, gg, b = (ImageChops.multiply(c, a) for c in (r, gg, b))   # Windows ждёт цвет, уже умноженный на прозрачность
        data = Image.merge("RGBA", (b, gg, r, a)).tobytes()
        bi = BITMAPINFOHEADER(ctypes.sizeof(BITMAPINFOHEADER), cw, -ch, 1, 32, 0, 0, 0, 0, 0, 0)
        screen = u.GetDC(None); mdc = g.CreateCompatibleDC(screen); bits = ctypes.c_void_p()
        bmp = g.CreateDIBSection(mdc, ctypes.byref(bi), 0, ctypes.byref(bits), None, 0)
        if bmp and bits:
            ctypes.memmove(bits, data, len(data))
            old = g.SelectObject(mdc, bmp)
            u.UpdateLayeredWindow(self.hwnd, screen, ctypes.byref(W.POINT(*self.pos)), ctypes.byref(W.SIZE(cw, ch)), mdc,
                                  ctypes.byref(W.POINT(0, 0)), 0, ctypes.byref(BLEND(0, 0, 255, 1)), 2)
            g.SelectObject(mdc, old); g.DeleteObject(bmp)
        g.DeleteDC(mdc); u.ReleaseDC(None, screen)

    # координаты ниже — в точках окна при 100%; k и S переводят их в пиксели
    def _xy(self, S, *v): return [c * self.k * S for c in v]

    def _text(self, d, x, y, s, size, kind="r", fill=TEXT, anchor="lm", maxw=None):
        f = self._f(kind, size)
        if maxw and d.textlength(s, font=f) > maxw * self.k:
            while s and d.textlength(s + "…", font=f) > maxw * self.k: s = s[:-1]
            s += "…"
        d.text((x * self.k, y * self.k), s, font=f, fill=fill, anchor=anchor)
        return d.textlength(s, font=f) / self.k

    def _icon(self, d, kind, cx, cy, size, col, S, wdt=2.0):
        k = self.k * S; s = size / 24
        def p(x, y): return ((cx + (x - 12) * s) * k, (cy + (y - 12) * s) * k)
        lw = max(1, round(wdt * s * k))
        L = lambda *pts: d.line([p(*q) for q in pts], fill=col, width=lw, joint="curve")
        box = lambda x1, y1, x2, y2: [*p(x1, y1), *p(x2, y2)]
        if kind == "ok": L((5, 12), (10, 17), (19, 7))
        elif kind == "off": L((6, 6), (18, 18)); L((18, 6), (6, 18))
        elif kind == "down": L((12, 4), (12, 18)); L((6, 12), (12, 18), (18, 12))
        elif kind == "up": L((12, 20), (12, 6)); L((6, 12), (12, 6), (18, 12))
        elif kind == "clip": d.rounded_rectangle(box(5, 5.5, 19, 21), radius=2 * s * k, outline=col, width=lw); d.rectangle(box(9, 3.5, 15, 7), fill=col)
        elif kind == "cam": d.rounded_rectangle(box(3, 6.5, 21, 20), radius=3 * s * k, outline=col, width=lw); d.ellipse(box(8.5, 9.5, 15.5, 16.5), outline=col, width=lw)
        elif kind == "mic": d.rounded_rectangle(box(9, 3, 15, 15), radius=3 * s * k, outline=col, width=lw); d.arc(box(5, 4, 19, 18), 0, 180, fill=col, width=lw); L((12, 18), (12, 21))
        elif kind == "phone": d.rounded_rectangle(box(7, 3, 17, 21), radius=2.5 * s * k, outline=col, width=lw); L((11, 18), (13, 18))
        elif kind == "ring": d.arc(box(6, 2, 18, 14), 180, 360, fill=col, width=lw); L((6, 8), (6, 14), (4, 17), (20, 17), (18, 14), (18, 8)); L((10.3, 20.5), (13.7, 20.5))
        elif kind == "link": d.ellipse(box(3, 3, 21, 21), outline=col, width=lw); L((3, 12), (21, 12)); d.arc(box(7.5, 3, 16.5, 21), 0, 360, fill=col, width=lw)
        elif kind == "bat": d.rounded_rectangle(box(2, 7, 18, 17), radius=2 * s * k, outline=col, width=lw); L((21, 10.5), (21, 13.5))
        else: d.ellipse(box(9, 9, 15, 15), fill=col)

    def _battery(self, hi, lo, right, cy, S):
        P = self.P; v, chg = P["bat"], P["charging"]
        if v is None: return
        col = RED if v < 20 and not chg else ACC if chg else TEXT
        x = right - 24
        hi.rounded_rectangle(self._xy(S, x + .75, cy - 5.25, x + 20.25, cy + 5.25), radius=3 * self.k * S, outline=(107, 107, 114), width=max(1, round(1.5 * self.k * S)))
        hi.rounded_rectangle(self._xy(S, x + 2.5, cy - 3.5, x + 2.5 + max(1, 16 * v / 100), cy + 3.5), radius=1.5 * self.k * S, fill=col)
        hi.rounded_rectangle(self._xy(S, x + 21.5, cy - 2, x + 23, cy + 2), radius=.75 * self.k * S, fill=(107, 107, 114))
        self._text(lo, x - 6, cy, f"{v}%", 13, "b", RED if v < 20 and not chg else ACC if chg else TEXT, "rm")

    def _draw_drop(self, hi, lo, x0, w, h, S):
        self._draw_activity(hi, lo, x0, w, h, S)

    def _draw_compact(self, hi, lo, x0, w, h, S):
        P, cy = self.P, h / 2
        if self.style == "clock":                     # «капля» у часов
            hi.ellipse(self._xy(S, x0 + 11, cy - 4, x0 + 19, cy + 4), fill=ACC if P["online"] else RED)
            x = x0 + 25
            for key, col in (("cam", ACC), ("mic", ORANGE), ("mirror", BLUE)):
                if P[key]: hi.ellipse(self._xy(S, x, cy - 3, x + 6, cy + 3), fill=col); x += 10
            v, chg = P["bat"], P["charging"]
            if not P["online"]: self._icon(hi, "phone", x0 + w - 18, cy, 15, SUB, S, 1.8)
            elif v is not None: self._text(lo, x0 + w - 11, cy, f"{v}%", 13, "b", RED if v < 20 and not chg else ACC if chg else TEXT, "rm")
            return
        hi.ellipse(self._xy(S, x0 + 14, cy - 4, x0 + 22, cy + 4), fill=ACC if P["online"] else RED)
        x = x0 + 30
        for key, col in (("cam", ACC), ("mic", ORANGE), ("mirror", BLUE)):
            if P[key]: hi.ellipse(self._xy(S, x, cy - 3, x + 6, cy + 3), fill=col); x += 11
        if P["online"]: self._battery(hi, lo, x0 + w - 14, cy, S)
        else: self._text(lo, x0 + w - 14, cy, "Нет связи", 13, "r", SUB, "rm")

    def _draw_activity(self, hi, lo, x0, w, h, S):
        A, cy = self.act, h / 2
        col = RED if A["kind"] == "bad" else ORANGE if A["kind"] == "warn" else ACC
        cx = x0 + 10 + 18
        hi.ellipse(self._xy(S, cx - 18, cy - 18, cx + 18, cy + 18), fill=col + (46,))
        self._icon(hi, A["icon"], cx, cy, 20, col, S)
        right = 14 + (42 if A["prog"] is not None else 0)
        tx, maxw = x0 + 58, w - 58 - right
        if A["sub"]:
            self._text(lo, tx, cy - 8, A["title"], 14, "b", TEXT, "lm", maxw)
            self._text(lo, tx, cy + 10, A["sub"], 12, "r", SUB, "lm", maxw)
        else:
            self._text(lo, tx, cy, A["title"], 14, "b", TEXT, "lm", maxw)
        if A["prog"] is not None:
            rx = x0 + w - 14 - 15; bb = self._xy(S, rx - 12, cy - 12, rx + 12, cy + 12); lw = round(3.5 * self.k * S)
            hi.ellipse(bb, outline=(47, 47, 52), width=lw)
            p = max(0.0, min(1.0, float(A["prog"])))
            if p > 0: hi.arc(bb, -90, -90 + 360 * p, fill=ACC, width=lw)

    def _draw_expanded(self, hi, lo, x0, w, h, S):
        P = self.P; pad = 18; y = 16 + 14
        hi.ellipse(self._xy(S, x0 + pad, y - 4, x0 + pad + 8, y + 4), fill=ACC if P["online"] else RED)
        on = P["online"]; bat = P["bat"] if on else None   # без связи старые цифры не показываем
        big = "—" if bat is None else f"{bat}%"
        bw = self._text(lo, x0 + w - pad, y + 1, big, 30, "b", TEXT, "rm")
        self._text(lo, x0 + pad + 18, y, P["model"] or "Телефон", 15, "b", TEXT, "lm", w - 2 * pad - 30 - bw)
        # плашки
        sy, sh, gap = 16 + 30 + 14, 46, 8
        sw = (w - 2 * pad - 2 * gap) / 3
        stats = [("Заряд", "—" if bat is None else "Заряжается" if P["charging"] else "От батареи"),
                 ("Память", "—" if not on or P["storage"] is None else f"{P['storage']}% занято"),
                 ("Wi‑Fi", "—" if not on else "Не в Wi‑Fi" if P["wifi"] is None else f"{P['wifi']}%")]
        for i, (name, val) in enumerate(stats):
            sx = x0 + pad + i * (sw + gap)
            hi.rounded_rectangle(self._xy(S, sx, sy, sx + sw, sy + sh), radius=14 * self.k * S, fill=(22, 22, 24))
            self._text(lo, sx + 10, sy + 14, name, 11, "r", SUB, "lm", sw - 20)
            self._text(lo, sx + 10, sy + 32, val, 15, "b", TEXT, "lm", sw - 20)
        # кнопки
        by, bh = sy + sh + 14, 36
        bwid = (w - 2 * pad - 3 * gap) / 4
        for i, (a, name) in enumerate((("ring", "Найти"), ("silent", "Без звука"), ("clip", "Буфер"), ("open", "Phenix"))):
            bx = x0 + pad + i * (bwid + gap)
            hi.rounded_rectangle(self._xy(S, bx, by, bx + bwid, by + bh), radius=bh / 2 * self.k * S, fill=(42, 42, 46) if self.hover == a else (30, 30, 33))
            self._text(lo, bx + bwid / 2, by + bh / 2, name, 12.5, "b", TEXT, "mm", bwid - 10)
            self.buttons.append((bx, by, bx + bwid, by + bh, a))
