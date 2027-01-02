# 飞贴 · Windows 自动同步 + Ctrl+Shift+V 云剪贴板
# 电脑 copy → 自动飞去云端；手机/iPad copy 的 → 自动进电脑剪贴板，直接 Ctrl+V。
# 图片也会飞：电脑截图/copy 图片 → 手机；手机的图片 → 电脑剪贴板（也存在 图片\飞贴 文件夹）。
# 文件也会飞：手机/iPad 发来的文件自动存到 下载\飞贴，而且放进剪贴板，去文件夹或 WhatsApp 按 Ctrl+V 就贴上。
#   电脑要发文件：在文件夹 Ctrl+C 文件 → Ctrl+Shift+V → Ctrl+Enter（或 Ctrl+O 自己选文件）。最多 20MB。
# Ctrl+Shift+V → 跳出最近 40 条云剪贴板（打字就搜、Tab 换分类），点一条（或按 1-9 / ↑↓ Enter）直接贴进正在打字的地方。
# 只用 Python 自带的东西，不用 pip。用 pythonw 跑就没有黑窗口。
# 开机自动跑：Win+R → 输入 shell:startup → 把这个文件放进去。
# 纪录在 %APPDATA%\feitie\log.txt

VERSION = "3.6"            # log 里会写这个版本号
PAIR = "__PAIR__"          # 网页「设定」里下载的版本会自动填好
DEVICE = "__DEV__"         # 这台电脑在列表里显示的名字

import base64, hashlib, json, os, subprocess, sys, tempfile, time, threading, queue, traceback, urllib.request, urllib.error
from datetime import datetime, timezone

POLL_CLOUD = 2.0   # 几秒问一次云端
POLL_LOCAL = 0.5   # 几秒看一次本机剪贴板
MAX_LEN = 200000
RECENT_N = 40

LOG_DIR = os.path.join(os.environ.get("APPDATA") or os.path.expanduser("~"), "feitie")
os.makedirs(LOG_DIR, exist_ok=True)
LOG = os.path.join(LOG_DIR, "log.txt")
PIC_DIR = os.path.join(os.path.expanduser("~"), "Pictures", "飞贴")
DL_DIR = os.path.join(os.path.expanduser("~"), "Downloads", "飞贴")
FILE_MAX = 20 * 1048576
CHUNK = 1572864


def log(*a):
    line = time.strftime("%Y-%m-%d %H:%M:%S ") + " ".join(str(x) for x in a)
    try:
        if os.path.exists(LOG) and os.path.getsize(LOG) > 300_000:
            os.replace(LOG, LOG + ".old")
        with open(LOG, "a", encoding="utf-8") as f:
            f.write(line + "\n")
    except Exception:
        pass
    if sys.stdout:
        try:
            print(line)
        except Exception:
            pass


def parse_pair(code):
    s = "".join(code.split())
    i = s.find("FEITIE1:")
    if i < 0:
        raise ValueError("配对码要以 FEITIE1: 开头")
    s = s[i + 8:]
    s += "=" * (-len(s) % 4)
    j = json.loads(base64.urlsafe_b64decode(s).decode("utf-8"))
    return j["u"].rstrip("/"), j["k"], j["r"]


# ---------- Windows（ctypes） ----------
class Win:
    CF_UNICODETEXT = 13
    GMEM_MOVEABLE = 0x0002

    def __init__(self):
        import ctypes
        from ctypes import wintypes as w
        self.ct, self.w = ctypes, w
        u = ctypes.WinDLL("user32", use_last_error=True)
        k = ctypes.WinDLL("kernel32", use_last_error=True)
        u.OpenClipboard.argtypes = [w.HWND]; u.OpenClipboard.restype = w.BOOL
        u.CloseClipboard.restype = w.BOOL
        u.EmptyClipboard.restype = w.BOOL
        u.IsClipboardFormatAvailable.argtypes = [w.UINT]; u.IsClipboardFormatAvailable.restype = w.BOOL
        u.GetClipboardData.argtypes = [w.UINT]; u.GetClipboardData.restype = w.HANDLE
        u.SetClipboardData.argtypes = [w.UINT, w.HANDLE]; u.SetClipboardData.restype = w.HANDLE
        u.GetClipboardSequenceNumber.restype = w.DWORD
        u.GetForegroundWindow.restype = w.HWND
        u.SetForegroundWindow.argtypes = [w.HWND]; u.SetForegroundWindow.restype = w.BOOL
        u.GetAncestor.argtypes = [w.HWND, w.UINT]; u.GetAncestor.restype = w.HWND
        u.IsWindow.argtypes = [w.HWND]; u.IsWindow.restype = w.BOOL
        u.RegisterHotKey.argtypes = [w.HWND, ctypes.c_int, w.UINT, w.UINT]; u.RegisterHotKey.restype = w.BOOL
        u.GetMessageW.argtypes = [ctypes.POINTER(w.MSG), w.HWND, w.UINT, w.UINT]; u.GetMessageW.restype = w.BOOL
        u.GetCursorPos.argtypes = [ctypes.POINTER(w.POINT)]; u.GetCursorPos.restype = w.BOOL
        u.keybd_event.argtypes = [w.BYTE, w.BYTE, w.DWORD, ctypes.c_size_t]
        k.GlobalAlloc.argtypes = [w.UINT, ctypes.c_size_t]; k.GlobalAlloc.restype = w.HGLOBAL
        k.GlobalLock.argtypes = [w.HGLOBAL]; k.GlobalLock.restype = w.LPVOID
        k.GlobalUnlock.argtypes = [w.HGLOBAL]; k.GlobalUnlock.restype = w.BOOL
        k.GlobalFree.argtypes = [w.HGLOBAL]; k.GlobalFree.restype = w.HGLOBAL
        k.GlobalSize.argtypes = [w.HGLOBAL]; k.GlobalSize.restype = ctypes.c_size_t
        k.CreateMutexW.argtypes = [w.LPVOID, w.BOOL, w.LPCWSTR]; k.CreateMutexW.restype = w.HANDLE
        self.u, self.k = u, k
        try:  # 高解析度屏幕不要糊
            ctypes.WinDLL("shcore").SetProcessDpiAwareness(1)
        except Exception:
            pass

    def single_instance(self):
        self._mutex = self.k.CreateMutexW(None, False, "Global\\FeitieClipSync")
        return self.ct.get_last_error() != 183  # ERROR_ALREADY_EXISTS

    # --- 剪贴板 ---
    def seq(self):
        return self.u.GetClipboardSequenceNumber()

    def _open(self):
        for _ in range(20):           # 别的程序正在用剪贴板就等一下
            if self.u.OpenClipboard(None):
                return True
            time.sleep(0.05)
        return False

    def get(self):
        if not self._open():
            return None
        try:
            if not self.u.IsClipboardFormatAvailable(self.CF_UNICODETEXT):
                return None
            h = self.u.GetClipboardData(self.CF_UNICODETEXT)
            if not h:
                return None
            p = self.k.GlobalLock(h)
            if not p:
                return None
            try:
                return self.ct.wstring_at(p)
            finally:
                self.k.GlobalUnlock(h)
        finally:
            self.u.CloseClipboard()

    def set(self, text):
        data = text.encode("utf-16-le") + b"\x00\x00"
        if not self._open():
            return False
        try:
            self.u.EmptyClipboard()
            h = self.k.GlobalAlloc(self.GMEM_MOVEABLE, len(data))
            p = self.k.GlobalLock(h)
            self.ct.memmove(p, data, len(data))
            self.k.GlobalUnlock(h)
            if not self.u.SetClipboardData(self.CF_UNICODETEXT, h):
                self.k.GlobalFree(h)
                return False
            return True
        finally:
            self.u.CloseClipboard()

    # --- 剪贴板文件（文件夹里 Ctrl+C 的那种） ---
    CF_HDROP = 15

    def get_files(self):
        """剪贴板里 copy 的文件 → 路径列表（没有就空的）"""
        if not self.u.IsClipboardFormatAvailable(self.CF_HDROP) or not self._open():
            return []
        try:
            h = self.u.GetClipboardData(self.CF_HDROP)
            if not h:
                return []
            sh32 = self.ct.WinDLL("shell32")
            sh32.DragQueryFileW.argtypes = [self.w.HANDLE, self.w.UINT, self.w.LPWSTR, self.w.UINT]
            sh32.DragQueryFileW.restype = self.w.UINT
            n = sh32.DragQueryFileW(h, 0xFFFFFFFF, None, 0)
            out = []
            for i in range(min(n, 50)):
                ln = sh32.DragQueryFileW(h, i, None, 0)
                buf = self.ct.create_unicode_buffer(ln + 1)
                sh32.DragQueryFileW(h, i, buf, ln + 1)
                out.append(buf.value)
            return out
        finally:
            self.u.CloseClipboard()

    def set_files(self, paths):
        """把文件放进剪贴板，去文件夹 / 聊天软件 Ctrl+V 就贴上文件"""
        data = hdrop_bytes(paths)
        if not self._open():
            return False
        try:
            self.u.EmptyClipboard()
            h = self.k.GlobalAlloc(self.GMEM_MOVEABLE, len(data))
            p = self.k.GlobalLock(h)
            self.ct.memmove(p, data, len(data))
            self.k.GlobalUnlock(h)
            if not self.u.SetClipboardData(self.CF_HDROP, h):
                self.k.GlobalFree(h)
                return False
            return True
        finally:
            self.u.CloseClipboard()

    # --- 剪贴板图片（用 Windows 自带的 PowerShell） ---
    CF_DIB = 8

    def has_image(self):
        return bool(self.u.IsClipboardFormatAvailable(self.CF_DIB)) and not self.u.IsClipboardFormatAvailable(self.CF_UNICODETEXT)

    def image_hash(self):
        if not self._open():
            return None
        try:
            h = self.u.GetClipboardData(self.CF_DIB)
            if not h:
                return None
            n = self.k.GlobalSize(h)
            p = self.k.GlobalLock(h)
            if not p:
                return None
            try:
                return hashlib.md5(self.ct.string_at(p, n)).hexdigest()
            finally:
                self.k.GlobalUnlock(h)
        finally:
            self.u.CloseClipboard()

    @staticmethod
    def _ps(script, timeout=40):
        enc = base64.b64encode(script.encode("utf-16-le")).decode()
        r = subprocess.run(["powershell", "-NoProfile", "-STA", "-ExecutionPolicy", "Bypass", "-EncodedCommand", enc],
                           capture_output=True, timeout=timeout, creationflags=0x08000000)
        out = r.stdout.decode("utf-8", "replace").strip()
        if r.returncode != 0 and not out:
            raise RuntimeError("PowerShell 失败：" + r.stderr.decode("utf-8", "replace").strip()[:300])
        return out

    def export_image(self):
        """剪贴板图片 → (bytes, mime, meta)；太大会缩到 2048、转 JPEG"""
        d = tempfile.gettempdir()
        png, jpg = os.path.join(d, "feitie_up.png"), os.path.join(d, "feitie_up.jpg")
        q = lambda x: x.replace("'", "''")
        out = self._ps(PS_EXPORT.replace("PNGPATH", q(png)).replace("JPGPATH", q(jpg)))
        parts = out.split()
        if len(parts) < 3:
            raise RuntimeError("剪贴板没有图片（" + out[:80] + "）")
        path, mime = (jpg, "image/jpeg") if parts[-3] == "jpg" else (png, "image/png")
        with open(path, "rb") as f:
            data = f.read()
        return data, mime, f"{parts[-2]}×{parts[-1]} · {kb(len(data))}"

    def set_image(self, path):
        self._ps(PS_SET.replace("IMGPATH", path.replace("'", "''")))

    # --- 快捷键 / 视窗 ---
    def hotkey_loop(self, q):
        try:
            self._hotkey_loop(q)
        except Exception:
            log("✗ 快捷键线程出错：\n" + traceback.format_exc())

    def _hotkey_loop(self, q):
        MOD_CONTROL, MOD_SHIFT, MOD_NOREPEAT, WM_HOTKEY = 0x2, 0x4, 0x4000, 0x0312
        if not self.u.RegisterHotKey(None, 1, MOD_CONTROL | MOD_SHIFT | MOD_NOREPEAT, 0x56):
            log("✗ Ctrl+Shift+V 被别的程序占了，弹窗用不了（同步照常）。错误码", self.ct.get_last_error())
            return
        log("Ctrl+Shift+V 已登记")
        msg = self.w.MSG()
        while self.u.GetMessageW(self.ct.byref(msg), None, 0, 0) > 0:
            if msg.message == WM_HOTKEY:
                q.put(("show", self.u.GetForegroundWindow()))

    def cursor(self):
        pt = self.w.POINT()
        self.u.GetCursorPos(self.ct.byref(pt))
        return pt.x, pt.y

    def focus(self, hwnd):
        if not hwnd or not self.u.IsWindow(hwnd):
            return
        if not self.u.SetForegroundWindow(hwnd):
            self.u.keybd_event(0x12, 0, 0, 0)   # 按一下 Alt，Windows 才肯换前景
            self.u.keybd_event(0x12, 0, 2, 0)
            self.u.SetForegroundWindow(hwnd)

    def root_of(self, child_hwnd):
        return self.u.GetAncestor(child_hwnd, 2)  # GA_ROOT

    def paste(self):
        ke = self.u.keybd_event
        for vk in (0x10, 0x11, 0x12):  # 先放开 Shift / Ctrl / Alt
            ke(vk, 0, 2, 0)
        ke(0x11, 0, 0, 0); ke(0x56, 0, 0, 0); ke(0x56, 0, 2, 0); ke(0x11, 0, 2, 0)

    def dark_mode(self):
        try:
            import winreg
            k = winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize")
            return winreg.QueryValueEx(k, "AppsUseLightTheme")[0] == 0
        except Exception:
            return False


# ---------- 敏感的东西不自动上传（跟手机键盘同一套规则） ----------
import re
_OTP = re.compile(r"\s*\d{4,8}\s*")
_IC = re.compile(r"\s*\d{6}-?\d{2}-?\d{4}\s*")
_ACCT = re.compile(r"\s*\d[\d -]{8,22}\d\s*")


def sensitive(s):
    t = (s or "").strip()
    if not t or len(t) > 80:
        return None
    if _OTP.fullmatch(t) and not re.fullmatch(r"(19|20)\d\d", t):
        return "验证码"
    if _IC.fullmatch(t):
        return "IC 号码"
    if _ACCT.fullmatch(t):
        d = sum(c.isdigit() for c in t)
        phone = re.fullmatch(r"(\+?60|0)1\d{8,9}", re.sub(r"[ -]", "", t))
        if 10 <= d <= 19 and not phone:
            return "户口 / 卡号"
    if 8 <= len(t) <= 64 and not any(c.isspace() or ord(c) > 0x7e for c in t):
        low = t.lower()
        if "://" in low or low.startswith("www.") or re.fullmatch(r".*\.(com|net|org|my|io|gov|edu)(/.*)?", low):
            return None
        if re.fullmatch(r"[^@]+@[^@]+\.[a-z]{2,}", t) or re.fullmatch(r"[a-z]+", t):
            return None
        lo = sum(c.islower() for c in t); up = sum(c.isupper() for c in t); dg = sum(c.isdigit() for c in t)
        strong = sum(1 for c in t if not c.isalnum() and c not in "-_./:")
        kinds = (lo > 0) + (up > 0) + (dg > 0) + (strong > 0)
        if strong > 0 and kinds >= 3:
            return "密码"
        if len(t) >= 12 and lo >= 2 and up >= 2 and dg >= 2 and strong == 0 and not re.search(r"[a-z]{4,}", t):
            return "密码"
    return None


def hdrop_bytes(paths):
    """DROPFILES 结构：pFiles=20, pt=(0,0), fNC=0, fWide=1，后面接 UTF-16 路径，两个 \\0 结尾"""
    import struct
    head = struct.pack("<IiiII", 20, 0, 0, 0, 1)
    body = "".join(os.path.abspath(x) + "\0" for x in paths) + "\0"
    return head + body.encode("utf-16-le")


def kb(n):
    return f"{n / 1048576:.1f}MB" if n >= 1048576 else f"{n // 1024}KB"


PS_EXPORT = r'''
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
$img = [System.Windows.Forms.Clipboard]::GetImage()
if ($img -eq $null) { Write-Output "none"; exit 0 }
$w = $img.Width; $h = $img.Height
$s = [Math]::Min(1.0, 2048.0 / [Math]::Max($w, $h))
if ($s -lt 1) {
  $nw = [int]($w * $s); $nh = [int]($h * $s)
  $b = New-Object System.Drawing.Bitmap($nw, $nh)
  $g = [System.Drawing.Graphics]::FromImage($b)
  $g.InterpolationMode = 'HighQualityBicubic'
  $g.DrawImage($img, 0, 0, $nw, $nh); $g.Dispose(); $img = $b
}
$png = 'PNGPATH'; $jpg = 'JPGPATH'
$img.Save($png, [System.Drawing.Imaging.ImageFormat]::Png)
if ((Get-Item $png).Length -gt 1500000) {
  $codec = [System.Drawing.Imaging.ImageCodecInfo]::GetImageEncoders() | Where-Object { $_.MimeType -eq 'image/jpeg' }
  $ep = New-Object System.Drawing.Imaging.EncoderParameters(1)
  $ep.Param[0] = New-Object System.Drawing.Imaging.EncoderParameter([System.Drawing.Imaging.Encoder]::Quality, [long]85)
  $img.Save($jpg, $codec, $ep)
  Write-Output ("jpg " + $img.Width + " " + $img.Height)
} else {
  Write-Output ("png " + $img.Width + " " + $img.Height)
}
'''

# 一次把好几张图缩成 PNG 小图（Tk 读不了 JPEG）；清单每行「原图|输出」
PS_THUMB = r'''
Add-Type -AssemblyName System.Drawing
foreach ($line in [System.IO.File]::ReadAllLines('LISTPATH', [System.Text.Encoding]::UTF8)) {
  $p = $line.Split('|')
  if ($p.Length -lt 2) { continue }
  try {
    $img = [System.Drawing.Image]::FromFile($p[0])
    try {
      $o = $img.GetPropertyItem(0x0112).Value[0]
      if ($o -eq 3) { $img.RotateFlip('Rotate180FlipNone') }
      elseif ($o -eq 6) { $img.RotateFlip('Rotate90FlipNone') }
      elseif ($o -eq 8) { $img.RotateFlip('Rotate270FlipNone') }
    } catch {}
    $s = [Math]::Min(1.0, [Math]::Min(MAXW / $img.Width, MAXH / $img.Height))
    $nw = [Math]::Max(1, [int]($img.Width * $s)); $nh = [Math]::Max(1, [int]($img.Height * $s))
    $b = New-Object System.Drawing.Bitmap($nw, $nh)
    $g = [System.Drawing.Graphics]::FromImage($b)
    $g.InterpolationMode = 'HighQualityBicubic'
    $g.DrawImage($img, 0, 0, $nw, $nh); $g.Dispose()
    $b.Save($p[1], [System.Drawing.Imaging.ImageFormat]::Png)
    $b.Dispose(); $img.Dispose()
    Write-Output ("ok " + $p[1])
  } catch { Write-Output ("bad " + $p[0]) }
}
'''

PS_SET = r'''
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
$img = [System.Drawing.Image]::FromFile('IMGPATH')
[System.Windows.Forms.Clipboard]::SetImage($img)
$img.Dispose()
'''


# ---------- 云端 ----------
class Cloud:
    def __init__(self, url, key, room, device):
        self.url, self.key, self.room, self.device = url, key, room, device

    def rpc(self, fn, body, timeout=10):
        req = urllib.request.Request(self.url + "/rest/v1/rpc/" + fn,
                                     data=json.dumps(body).encode("utf-8"), method="POST")
        req.add_header("Content-Type", "application/json")
        req.add_header("apikey", self.key)
        if self.key.startswith("eyJ"):
            req.add_header("Authorization", "Bearer " + self.key)
        try:
            with urllib.request.urlopen(req, timeout=timeout) as r:
                t = r.read().decode("utf-8")
        except urllib.error.HTTPError as e:
            t = e.read().decode("utf-8", "replace")
            try:
                t = json.loads(t).get("message", t)
            except Exception:
                pass
            raise RuntimeError(f"{e.code} {t}")
        return json.loads(t) if t else None

    def push(self, text):
        return self.rpc("clip_push", {"p_key": self.room, "p_content": text, "p_device": self.device})

    def pull(self, since, limit=20):
        return self.rpc("clip_pull", {"p_key": self.room, "p_since": since, "p_limit": limit})

    def push_image(self, data, mime, meta):
        return self.rpc("clip_push_image", {"p_key": self.room, "p_data": base64.b64encode(data).decode(),
                                            "p_mime": mime, "p_meta": meta, "p_device": self.device})

    def blob(self, item_id):
        rows = self.rpc("clip_blob", {"p_key": self.room, "p_id": item_id}) or []
        if not rows:
            raise RuntimeError("图片已经被删掉了")
        return rows[0]["mime"], base64.b64decode(rows[0]["data"])


    def push_file(self, path, progress=None):
        """上传一个文件（≤ 20MB），切成 1.5MB 一块"""
        size = os.path.getsize(path)
        name = os.path.basename(path)
        if size <= 0:
            raise RuntimeError(name + " 是空的")
        if size > FILE_MAX:
            raise RuntimeError(f"{name} 太大了（{kb(size)}），最多 20MB")
        up = os.urandom(12).hex()
        n = (size + CHUNK - 1) // CHUNK
        with open(path, "rb") as f:
            for i in range(n):
                if progress:
                    progress(i, n)
                b64 = base64.b64encode(f.read(CHUNK)).decode()
                for tries in range(3):
                    try:
                        self.rpc("clip_put_chunk", {"p_key": self.room, "p_up": up, "p_seq": i, "p_data": b64}, timeout=90)
                        break
                    except Exception:
                        if tries == 2:
                            raise
                        time.sleep(2 * (tries + 1))
        import mimetypes
        mime = mimetypes.guess_type(name)[0] or ""
        return self.rpc("clip_push_file", {"p_key": self.room, "p_up": up, "p_name": name, "p_mime": mime,
                                           "p_size": size, "p_n": n, "p_device": self.device})

    def get_file(self, item_id):
        """下载文件 → (名字, bytes)"""
        rows = self.rpc("clip_file", {"p_key": self.room, "p_id": item_id}) or []
        if not rows:
            raise RuntimeError("文件已经被删掉了")
        r = rows[0]
        parts = [base64.b64decode(self.rpc("clip_chunk", {"p_key": self.room, "p_id": item_id, "p_seq": i}, timeout=90))
                 for i in range(int(r["n"]))]
        return r["name"], b"".join(parts)


THUMB_DIR = os.path.join(tempfile.gettempdir(), "feitie_thumbs")
THUMB_W, THUMB_H = 360, 190


class Thumbs:
    """云端图片 → 小 PNG（存在 %TEMP%\\feitie_thumbs），弹窗直接显示"""

    def __init__(self, cloud, ps):
        self.cloud, self.ps = cloud, ps
        self.bad = set()
        self.lock = threading.Lock()

    @staticmethod
    def path(item_id):
        return os.path.join(THUMB_DIR, f"{item_id}.png")

    def ready(self, item_id):
        return os.path.isfile(self.path(item_id))

    def make(self, items):
        """把还没有小图的那几张做好（背景跑）。回传做好几张"""
        with self.lock:
            todo = [it for it in items if it.get("kind") == "image" and it["id"] not in self.bad
                    and not self.ready(it["id"])][:12]
            if not todo:
                return 0
            os.makedirs(THUMB_DIR, exist_ok=True)
            lines, srcs = [], []
            for it in todo:
                try:
                    mime, data = self.cloud.blob(it["id"])
                except Exception:
                    self.bad.add(it["id"])
                    continue
                src = os.path.join(THUMB_DIR, f"{it['id']}.src")
                with open(src, "wb") as f:
                    f.write(data)
                srcs.append((it["id"], src))
                lines.append(src + "|" + self.path(it["id"]) + ".tmp")
            if not lines:
                return 0
            lst = os.path.join(THUMB_DIR, "list.txt")
            with open(lst, "w", encoding="utf-8") as f:
                f.write("\n".join(lines))
            try:
                self.ps(PS_THUMB.replace("LISTPATH", lst.replace("'", "''"))
                        .replace("MAXW", f"{THUMB_W}.0").replace("MAXH", f"{THUMB_H}.0"), timeout=90)
            except Exception as e:
                log("✗ 小图：", e)
            n = 0
            for item_id, src in srcs:
                tmp = self.path(item_id) + ".tmp"
                if os.path.isfile(tmp):
                    os.replace(tmp, self.path(item_id))
                    n += 1
                else:
                    self.bad.add(item_id)
                try:
                    os.remove(src)
                except OSError:
                    pass
            self._trim()
            return n

    @staticmethod
    def _trim():
        try:
            fs = sorted((os.path.join(THUMB_DIR, x) for x in os.listdir(THUMB_DIR) if x.endswith(".png")),
                        key=os.path.getmtime)
            for x in fs[:-80]:
                os.remove(x)
        except OSError:
            pass


def file_label(it):
    name = (it.get("content") or "").replace("[文件]", "", 1).strip() or "file"
    return name


def save_file(cloud, it):
    """下载云端文件 → 存到 下载\\飞贴（同名不同内容就加 (2)）。回传路径"""
    name, data = cloud.get_file(it["id"])
    name = "".join("_" if ch in '\\/:*?"<>|' else ch for ch in name).strip(" .") or "file"
    os.makedirs(DL_DIR, exist_ok=True)
    base, ext = os.path.splitext(name)
    path = os.path.join(DL_DIR, name)
    k = 2
    while os.path.exists(path):
        try:
            with open(path, "rb") as f:
                if f.read() == data:
                    return path
        except OSError:
            pass
        path = os.path.join(DL_DIR, f"{base} ({k}){ext}")
        k += 1
    with open(path, "wb") as f:
        f.write(data)
    return path


def save_image_file(cloud, it):
    """下载云端图片 → 存到 图片\\飞贴。回传路径"""
    mime, data = cloud.blob(it["id"])
    ext = {"image/png": "png", "image/gif": "gif", "image/webp": "webp"}.get(mime, "jpg")
    os.makedirs(PIC_DIR, exist_ok=True)
    path = os.path.join(PIC_DIR, f"feitie_{it['id']}.{ext}")
    with open(path, "wb") as f:
        f.write(data)
    return path


def save_and_set_image(cloud, clip, it):
    """下载云端图片 → 存到 图片\\飞贴 → 放进电脑剪贴板。回传存的路径"""
    path = save_image_file(cloud, it)
    clip.set_image(path)
    return path


class Shared:
    """同步线程和弹窗共用的状态"""
    def __init__(self):
        self.lock = threading.Lock()
        self.last_text = None
        self.last_seq = None
        self.last_img = None  # 剪贴板图片的 hash
        self.recent = []      # 最新在前

    def merge(self, got):
        with self.lock:
            ids = {x["id"] for x in got}
            self.recent = (list(got) + [x for x in self.recent if x["id"] not in ids])[:RECENT_N]
            self.recent.sort(key=lambda x: -x["id"])


def run(cloud, clip, sh, sleep=time.sleep, now=time.monotonic, loops=None):
    with sh.lock:
        sh.last_text = clip.get()          # 开着的时候剪贴板里的旧东西不上传
        sh.last_seq = clip.seq()
    top = cloud.pull(0, RECENT_N) or []
    sh.merge(top)
    last_id = top[0]["id"] if top else 0
    log("开始同步。设备名：", cloud.device, "最新 id：", last_id)
    next_cloud = 0.0
    fails = 0
    n = 0
    while loops is None or n < loops:
        n += 1
        try:
            # 1) 本机 copy 了新东西 → 上传
            s = clip.seq()
            t = None
            with sh.lock:
                changed = s != sh.last_seq
                if changed:
                    sh.last_seq = s
            if changed:
                t = clip.get()
                with sh.lock:
                    if t and t != sh.last_text and len(t) <= MAX_LEN:
                        sh.last_text = t
                    else:
                        t = None
            if t and sensitive(t):
                log("🔒 看起来是" + sensitive(t) + "，没有上传")
                t = None
            if t:
                cloud.push(t)
                log("↑ 上传", repr(t[:40]))
                next_cloud = 0.0   # 马上拉一次，让弹窗也看到
            elif changed and clip.has_image():
                h = clip.image_hash()
                with sh.lock:
                    new_img = h is not None and h != sh.last_img
                    if new_img:
                        sh.last_img = h
                if new_img:
                    data, mime, meta = clip.export_image()
                    cloud.push_image(data, mime, meta)
                    log("↑ 图片", meta)
                    next_cloud = 0.0
            # 2) 云端有别台设备的新东西 → 放进剪贴板
            if now() >= next_cloud:
                got = cloud.pull(last_id, 20) or []
                if got:
                    last_id = max(int(x["id"]) for x in got)
                    sh.merge(got)
                    it = got[0]  # 只看最新那条；最新是自己发的就不动剪贴板
                    if it.get("kind") == "file":
                        if it.get("device") != cloud.device:
                            path = save_file(cloud, it)
                            with sh.lock:
                                sh.last_text = None
                            clip.set_files([path])
                            with sh.lock:
                                sh.last_seq = clip.seq()
                            log("↓ 文件", it.get("device"), path)
                    elif it.get("kind") == "image":
                        if it.get("device") != cloud.device:
                            with sh.lock:
                                sh.last_text = None
                            path = save_and_set_image(cloud, clip, it)
                            with sh.lock:
                                sh.last_seq = clip.seq()
                                sh.last_img = clip.image_hash()
                            log("↓ 图片", it.get("device"), path)
                    else:
                        with sh.lock:
                            take = it.get("device") != cloud.device and it["content"] != sh.last_text
                            if take:
                                sh.last_text = it["content"]
                        if take and clip.set(it["content"]):
                            with sh.lock:
                                sh.last_seq = clip.seq()
                            log("↓ 收到", it.get("device"), repr(it["content"][:40]))
                next_cloud = now() + POLL_CLOUD
            fails = 0
        except Exception as e:
            fails += 1
            log("✗", e)
            if fails == 1:
                log(traceback.format_exc())
            next_cloud = now() + min(60, 3 * fails)
        sleep(POLL_LOCAL)


# ---------- Ctrl+Shift+V 弹窗 ----------
def ago(iso):
    try:
        t = datetime.fromisoformat(str(iso).replace("Z", "+00:00"))
        d = (datetime.now(timezone.utc) - t).total_seconds()
    except Exception:
        return ""
    if d < 45: return "刚刚"
    if d < 3600: return f"{round(d / 60)} 分钟前"
    if d < 86400: return f"{round(d / 3600)} 小时前"
    return t.astimezone().strftime("%m/%d")


def dev_icon(d):
    s = (d or "").lower()
    if any(k in s for k in ("手机", "phone", "android", "samsung", "galaxy", "sm-", "pixel", "xiaomi", "huawei", "oppo", "vivo")): return "📱"
    if "ipad" in s or "平板" in s or "tab" in s: return "📟"
    return "💻"


THEMES = {
    False: dict(bg="#F4F6FA", card="#FFFFFF", hi="#E6EFFD", hov="#F0F4FA", ink="#161A22", ink2="#6B7380",
                acc="#2F7DE1", acc2="#DCE9FB", line="#DDE3EC", tag="#EEF1F6"),
    True:  dict(bg="#121519", card="#1C2027", hi="#1E2D44", hov="#232831", ink="#EEF1F5", ink2="#97A1AE",
                acc="#6AA8FF", acc2="#1F3350", line="#2C323C", tag="#262B33"),
}

FONT = "Microsoft YaHei UI"


class Popup:
    """Ctrl+Shift+V 弹窗：卡片列表、打字就搜、Tab 换分类、滚轮 / ↑↓ 选、Enter 或 1-9 贴上"""
    W = 460
    MAX_H = 560
    TABS = (("all", "全部"), ("text", "文字"), ("image", "图片"), ("file", "文件"))

    def __init__(self, tk, root, sh, device, on_pick, dark=False, on_files=None, clip_files=None, thumbs=None, on_pick_many=None, on_save=None):
        self.tk, self.root, self.sh, self.device, self.on_pick = tk, root, sh, device, on_pick
        self.on_pick_many = on_pick_many
        self.on_save = on_save
        self.save_boxes = {}   # 第几张卡 → 「⬇ 存」按钮的位置
        self.marked = []       # 多选：勾了哪几条（照勾的顺序）
        self.thumbs = thumbs
        self.photos = {}       # id → PhotoImage（要留着，不然 Tk 会把图清掉）
        self.waiting = False
        self.on_files, self.clip_files = on_files, clip_files or (lambda: [])
        self.c = THEMES[bool(dark)]
        self.top = None
        self.all = []
        self.items = []
        self.sel = 0
        self.hover = -1
        self.query = ""
        self.tab = "all"
        self.copied = []
        self.boxes = []      # 每张卡在 canvas 上的 (y0, y1)

    # ---------- 小工具 ----------
    def _font(self, size, bold=False):
        import tkinter.font as tkf
        return tkf.Font(family=FONT, size=size, weight="bold" if bold else "normal")

    @staticmethod
    def _round(cv, x0, y0, x1, y1, r, **kw):
        pts = [x0 + r, y0, x1 - r, y0, x1, y0, x1, y0 + r, x1, y1 - r, x1, y1, x1 - r, y1,
               x0 + r, y1, x0, y1, x0, y1 - r, x0, y0 + r, x0, y0]
        return cv.create_polygon(pts, smooth=True, **kw)

    @staticmethod
    def _wrap(font, text, width, lines):
        """把字切成最多 lines 行，超过就 …"""
        out, cur = [], ""
        for para in text.split("\n"):
            para = para.strip()
            if not para:
                continue
            for ch in para:
                if font.measure(cur + ch) > width:
                    out.append(cur)
                    cur = ch
                    if len(out) >= lines:
                        break
                else:
                    cur += ch
            if len(out) >= lines:
                break
            out.append(cur)
            cur = ""
            if len(out) >= lines:
                break
        full = "".join(text.split())
        shown = "".join("".join(out).split())
        if len(out) > lines:
            out = out[:lines]
        if out and len(shown) < len(full):
            last = out[-1]
            while last and font.measure(last + "…") > width:
                last = last[:-1]
            out[-1] = last + "…"
        return out or [""]

    def _filtered(self):
        q = self.query.lower()
        res = []
        for it in self.all:
            k = it.get("kind") or "text"
            if self.tab != "all" and k != self.tab:
                continue
            if q and q not in (it.get("content") or "").lower() and q not in (it.get("device") or "").lower():
                continue
            res.append(it)
        return res

    # ---------- 打开 ----------
    def show(self, x, y):
        tk, c = self.tk, self.c
        self.hide()
        with self.sh.lock:
            self.all = list(self.sh.recent)
        self.query, self.tab, self.sel, self.hover = "", "all", 0, -1
        self.marked = []
        try:
            self.copied = [p for p in self.clip_files() if os.path.isfile(p)] if self.on_files else []
        except Exception:
            self.copied = []

        top = self.top = tk.Toplevel(self.root)
        top.overrideredirect(True)
        top.attributes("-topmost", True)
        top.configure(bg=c["line"])
        box = tk.Frame(top, bg=c["bg"])
        box.pack(fill="both", expand=True, padx=1, pady=1)
        self.f_title, self.f_body = self._font(12, True), self._font(10)
        self.f_meta, self.f_num, self.f_small = self._font(8), self._font(10, True), self._font(9)

        # 标题
        head = tk.Frame(box, bg=c["bg"])
        head.pack(fill="x", padx=16, pady=(14, 6))
        tk.Label(head, text="飞贴", bg=c["bg"], fg=c["acc"], font=self.f_title).pack(side="left")
        tk.Label(head, text=" 云剪贴板", bg=c["bg"], fg=c["ink"], font=self.f_title).pack(side="left")
        self.l_count = tk.Label(head, text="", bg=c["bg"], fg=c["ink2"], font=self.f_meta)
        self.l_count.pack(side="right")

        # 搜索框（打字就会进来；数字留给 1-9）
        sb = tk.Frame(box, bg=c["card"], highlightthickness=1, highlightbackground=c["line"])
        sb.pack(fill="x", padx=14, pady=(2, 8))
        self.l_search = tk.Label(sb, text="", bg=c["card"], fg=c["ink2"], font=self.f_small, anchor="w", padx=10, pady=6)
        self.l_search.pack(fill="x")

        # 分类
        tabs = tk.Frame(box, bg=c["bg"])
        tabs.pack(fill="x", padx=14, pady=(0, 6))
        self.tab_lbls = {}
        for key, name in self.TABS:
            lb = tk.Label(tabs, text=name, font=self.f_small, padx=12, pady=3, cursor="hand2")
            lb.pack(side="left", padx=(0, 6))
            lb.bind("<Button-1>", lambda e, k=key: self._set_tab(k))
            self.tab_lbls[key] = lb

        # 列表（canvas 画卡片，可以滚）
        self.cv = tk.Canvas(box, bg=c["bg"], highlightthickness=0, width=self.W - 2, height=100)
        self.cv.pack(fill="both", expand=True)
        self.cv.bind("<Motion>", self._motion)
        self.cv.bind("<Leave>", lambda e: self._set_hover(-1))
        self.cv.bind("<Button-1>", self._click)
        self.cv.bind("<Control-Button-1>", self._ctrl_click)
        self.cv.bind("<MouseWheel>", lambda e: self.cv.yview_scroll(-1 if e.delta > 0 else 1, "units"))
        self.cv.bind("<Button-4>", lambda e: self.cv.yview_scroll(-1, "units"))
        self.cv.bind("<Button-5>", lambda e: self.cv.yview_scroll(1, "units"))

        # 底下：文件按钮 + 提示
        foot = tk.Frame(box, bg=c["bg"])
        foot.pack(fill="x", padx=14, pady=(6, 12))
        if self.on_files:
            def pill(text, cmd, hot):
                b = tk.Label(foot, text=text, bg=c["acc"] if hot else c["acc2"], fg="#FFFFFF" if hot else c["acc"],
                             font=self.f_small, padx=12, pady=5, cursor="hand2")
                b.pack(side="left", padx=(0, 6))
                b.bind("<Button-1>", lambda e: cmd())
            if self.copied:
                nm = os.path.basename(self.copied[0]) if len(self.copied) == 1 else f"{len(self.copied)} 个文件"
                if len(nm) > 18:
                    nm = nm[:16] + "…"
                pill(f"📎 发送 {nm}", lambda: self._files(self.copied), True)
            pill("📂 选文件…", lambda: self._files(None), False)
        tk.Label(foot, text="Ctrl+点 / 空格 多选 · Ctrl+S 存图 · Enter 贴上", bg=c["bg"], fg=c["ink2"], font=self.f_meta).pack(side="right")
        if self.on_files:
            tk.Label(box, text=("Ctrl+Enter 发送 copy 的文件 · " if self.copied else "在文件夹 Ctrl+C 文件再打开这里就能发 · ") + "Ctrl+O 选文件",
                     bg=c["bg"], fg=c["ink2"], font=self.f_meta).pack(fill="x", padx=16, pady=(0, 10), anchor="w")

        # 键盘
        top.bind("<Escape>", lambda e: self.hide())
        top.bind("<Up>", lambda e: self._move(-1))
        top.bind("<Down>", lambda e: self._move(1))
        top.bind("<Return>", lambda e: self._enter())
        top.bind("<Tab>", lambda e: self._cycle_tab())
        top.bind("<BackSpace>", lambda e: self._set_query(self.query[:-1]))
        top.bind("<Key>", self._key)
        if self.on_save:
            top.bind("<Control-s>", lambda e: self._save())
        if self.on_files:
            top.bind("<Control-Return>", lambda e: self.copied and self._files(self.copied))
            top.bind("<Control-o>", lambda e: self._files(None))
        top.bind("<FocusOut>", lambda e: top.after(150, self._maybe_hide))

        self._paint_tabs()
        self._render()

        top.update_idletasks()
        h = top.winfo_reqheight()
        sw, shh = top.winfo_screenwidth(), top.winfo_screenheight()
        x = max(8, min(x - 30, sw - self.W - 8))
        y = max(8, min(y + 16, shh - h - 48))
        top.geometry(f"{self.W}x{h}+{x}+{y}")
        top.deiconify()
        self._round_corners(top)
        top.lift()
        top.focus_force()
        return top

    def _round_corners(self, top):
        """Windows 11：圆角 + 阴影（旧 Windows 没有就算了）"""
        try:
            import ctypes
            hwnd = ctypes.windll.user32.GetParent(top.winfo_id()) or top.winfo_id()
            pref = ctypes.c_int(2)   # DWMWCP_ROUND
            ctypes.windll.dwmapi.DwmSetWindowAttribute(hwnd, 33, ctypes.byref(pref), ctypes.sizeof(pref))
        except Exception:
            pass

    # ---------- 画 ----------
    def _paint_tabs(self):
        c = self.c
        for key, lb in self.tab_lbls.items():
            on = key == self.tab
            lb.configure(bg=c["acc"] if on else c["tag"], fg="#FFFFFF" if on else c["ink2"])
        if self.query:
            self.l_search.configure(text="🔍  " + self.query + "▏", fg=self.c["ink"])
        else:
            self.l_search.configure(text="🔍  打字就能搜 · Tab 换分类", fg=self.c["ink2"])

    def _render(self):
        c, cv, tk = self.c, self.cv, self.tk
        self.items = self._filtered()
        if self.sel >= len(self.items):
            self.sel = max(0, len(self.items) - 1)
        cv.delete("all")
        self.boxes = []
        self.save_boxes = {}
        W = self.W - 2
        y = 2
        if not self.items:
            msg = "没有符合的" if (self.query or self.tab != "all") else "云剪贴板是空的，去手机 copy 点东西"
            cv.create_text(W // 2, 40, text=msg, fill=c["ink2"], font=self.f_body)
            y = 80
        for i, it in enumerate(self.items):
            kind = it.get("kind") or "text"
            photo = self._photo(it) if kind == "image" else None
            if kind == "image":
                body = []
            elif kind == "file":
                body = self._wrap(self.f_body, "📄  " + file_label(it) + "   " + (it.get("meta") or ""), W - 92, 1)
            else:
                body = self._wrap(self.f_body, (it.get("content") or "").replace("\r", ""), W - 92, 2)
            lh = self.f_body.metrics("linespace")
            ih = (photo.height() if photo else 96) if kind == "image" else 0
            h = 14 + lh * len(body) + ih + 6 + self.f_meta.metrics("linespace") + 12
            x0, y0, x1, y1 = 12, y, W - 12, y + h
            on, hov = i == self.sel, i == self.hover
            mk = it["id"] in self.marked
            bg = c["hi"] if (on or mk) else c["hov"] if hov else c["card"]
            self._round(cv, x0, y0, x1, y1, 12, fill=bg, outline=c["acc"] if (on or mk) else c["line"], width=2 if mk else 1)
            # 号码（勾了的变 ✓ 和第几个）
            if mk:
                cx, cy = x0 + 22, y0 + 14 + lh // 2
                cv.create_oval(cx - 11, cy - 11, cx + 11, cy + 11, fill=c["acc"], outline="")
                cv.create_text(cx, cy, text="✓", fill="#FFFFFF", font=self.f_num)
            elif i < 9:
                cx, cy = x0 + 22, y0 + 14 + lh // 2
                cv.create_oval(cx - 11, cy - 11, cx + 11, cy + 11, fill=c["acc"] if on else c["acc2"], outline="")
                cv.create_text(cx, cy, text=str(i + 1), fill="#FFFFFF" if on else c["acc"], font=self.f_num)
            ty = y0 + 14
            for line in body:
                cv.create_text(x0 + 44, ty, text=line, anchor="nw", fill=c["ink"], font=self.f_body)
                ty += lh
            if kind == "image":
                if photo:
                    cv.create_image(x0 + 44, ty, image=photo, anchor="nw")
                else:
                    self._round(cv, x0 + 44, ty, x0 + 44 + 160, ty + ih, 8, fill=c["tag"], outline="")
                    bad = self.thumbs is not None and it["id"] in self.thumbs.bad
                    cv.create_text(x0 + 44 + 80, ty + ih // 2, text="🖼 看不到预览" if bad else "🖼 载入中…",
                                   fill=c["ink2"], font=self.f_meta)
                ty += ih
            mine = it.get("device") == self.device
            meta = f"{dev_icon(it.get('device'))} {it.get('device') or '?'}   ·   {ago(it.get('created_at'))}"
            if kind == "image" and it.get("meta"):
                meta = f"{it.get('meta')}   ·   " + meta
            cv.create_text(x0 + 44, ty + 6, text=meta, anchor="nw", fill=c["ink2"], font=self.f_meta)
            right = x1 - 12
            if kind == "image" and self.on_save:
                sw_ = self.f_small.measure("⬇ 存") + 20
                sy0, sy1 = ty + 1, ty + 6 + self.f_meta.metrics("linespace") + 6
                self._round(cv, right - sw_, sy0, right, sy1, 8, fill=c["acc2"], outline="")
                cv.create_text(right - sw_ // 2, (sy0 + sy1) // 2, text="⬇ 存", fill=c["acc"], font=self.f_small)
                self.save_boxes[i] = (right - sw_, sy0, right, sy1)
                right -= sw_ + 8
            if mine:
                tw = self.f_meta.measure("这台") + 14
                mx1, my0 = right, ty + 4
                self._round(cv, mx1 - tw, my0, mx1, my0 + self.f_meta.metrics("linespace") + 4, 6, fill=c["tag"], outline="")
                cv.create_text(mx1 - tw // 2, my0 + 2, text="这台", anchor="n", fill=c["ink2"], font=self.f_meta)
            self.boxes.append((y0, y1))
            y = y1 + 8
        total = y + 2
        cv.configure(scrollregion=(0, 0, W, total), height=min(total, self.MAX_H))
        if self.top is not None and self.top.winfo_ismapped():
            self.top.update_idletasks()
            self.top.geometry(f"{self.W}x{self.top.winfo_reqheight()}+{self.top.winfo_x()}+{self.top.winfo_y()}")
        n = len(self.all)
        if self.marked:
            self.l_count.configure(text=f"已选 {len(self.marked)} 个 · Enter 一起贴", fg=c["acc"])
        else:
            self.l_count.configure(text=f"{len(self.items)} / {n} 条" if len(self.items) != n else f"{n} 条", fg=c["ink2"])

    def _photo(self, it):
        """拿这张图的小图；还没好就叫背景去做，等一下自己重画"""
        i = it["id"]
        if i in self.photos:
            return self.photos[i]
        if self.thumbs is None:
            return None
        if self.thumbs.ready(i):
            try:
                self.photos[i] = self.tk.PhotoImage(file=self.thumbs.path(i))
                return self.photos[i]
            except Exception:
                return None
        if i in self.thumbs.bad:
            return None
        if not self.waiting and self.top is not None:
            self.waiting = True
            items = list(self.items)
            threading.Thread(target=lambda: self.thumbs.make(items), daemon=True).start()
            self.top.after(700, self._recheck)
        return None

    def _recheck(self):
        self.waiting = False
        if self.top is None:
            return
        missing = [it for it in self.items if (it.get("kind") == "image" and it["id"] not in self.photos
                                                and it["id"] not in self.thumbs.bad)]
        if any(self.thumbs.ready(it["id"]) for it in missing):
            self._render()
        elif missing:
            self.waiting = True
            self.top.after(700, self._recheck)

    def _see(self, i):
        if not self.boxes or i >= len(self.boxes):
            return
        y0, y1 = self.boxes[i]
        total = float(self.cv.cget("scrollregion").split()[3])
        vh = self.cv.winfo_height() or self.MAX_H
        top = self.cv.canvasy(0)
        if y0 < top:
            self.cv.yview_moveto(max(0, y0 - 6) / total)
        elif y1 > top + vh:
            self.cv.yview_moveto(max(0, y1 + 6 - vh) / total)

    # ---------- 动作 ----------
    def _at(self, e):
        y = self.cv.canvasy(e.y)
        for i, (y0, y1) in enumerate(self.boxes):
            if y0 <= y <= y1:
                return i
        return -1

    def _motion(self, e):
        self._set_hover(self._at(e))

    def _set_hover(self, i):
        if i != self.hover:
            self.hover = i
            self._render()

    def _click(self, e):
        if e.state & 0x4:
            return
        x, y = self.cv.canvasx(e.x), self.cv.canvasy(e.y)
        for k, (bx0, by0, bx1, by1) in self.save_boxes.items():
            if bx0 <= x <= bx1 and by0 <= y <= by1:
                self._save([self.items[k]])
                return
        i = self._at(e)
        if i >= 0:
            if self.marked:        # 多选中：一般点也是勾 / 取消
                self._toggle(i)
            else:
                self._pick(i)

    def _ctrl_click(self, e):
        i = self._at(e)
        if i >= 0:
            self._toggle(i)
        return "break"

    def _toggle(self, i):
        if not (0 <= i < len(self.items)) or self.on_pick_many is None:
            return
        it = self.items[i]
        if it["id"] in self.marked:
            self.marked.remove(it["id"])
        else:
            self.marked.append(it["id"])
        self.sel = i
        self._render()

    def _save(self, its=None):
        """⬇ 存：勾了的图片（没勾就现在选的那张）存到 图片\\飞贴"""
        if self.on_save is None:
            return "break"
        if its is None:
            byid = {x["id"]: x for x in self.all}
            its = [byid[i] for i in self.marked if i in byid] if self.marked else self.items[self.sel:self.sel + 1]
        its = [x for x in its if x.get("kind") == "image"]
        if not its:
            return "break"
        self.hide()
        self.on_save(its)
        return "break"

    def _enter(self):
        if self.marked:
            byid = {x["id"]: x for x in self.all}
            pick = [byid[i] for i in self.marked if i in byid]
            self.hide()
            self.on_pick_many(pick)
        else:
            self._pick(self.sel)

    def _move(self, d):
        if self.items:
            self.sel = (self.sel + d) % len(self.items)
            self._render()
            self._see(self.sel)

    def _key(self, e):
        ch = e.char
        if e.state & 0x4:      # Ctrl+… 交给下面那几个快捷键
            return
        if not ch or e.keysym in ("Return", "Escape", "Tab", "BackSpace", "Up", "Down"):
            return
        if ch.isdigit() and ch != "0":
            self._pick(int(ch) - 1)
            return "break"
        if ch == " " and not self.query and self.on_pick_many is not None:
            self._toggle(self.sel)
            return "break"
        if ch.isprintable():
            self._set_query(self.query + ch)
            return "break"

    def _set_query(self, q):
        self.query = q
        self.sel = 0
        self._paint_tabs()
        self._render()
        self.cv.yview_moveto(0)

    def _set_tab(self, k):
        self.tab = k
        self.sel = 0
        self._paint_tabs()
        self._render()
        self.cv.yview_moveto(0)

    def _cycle_tab(self):
        keys = [k for k, _ in self.TABS]
        self._set_tab(keys[(keys.index(self.tab) + 1) % len(keys)])
        return "break"

    def _pick(self, i):
        if 0 <= i < len(self.items):
            it = self.items[i]
            self.hide()
            self.on_pick(it)

    def _files(self, paths):
        self.hide()
        self.on_files(paths)

    def _maybe_hide(self):
        if self.top is not None and self.top.focus_get() is None:
            self.hide()

    def hide(self):
        if self.top is not None:
            try:
                self.top.destroy()
            except Exception:
                pass
            self.top = None


def popup_main(win, cloud, sh):
    """主线程：tkinter 弹窗。没 tkinter 就只做同步。"""
    try:
        import tkinter as tk
    except Exception:
        log(traceback.format_exc())
        log("✗ 这个 Python 没装 tkinter，Ctrl+Shift+V 弹窗用不了（同步照常）")
        while True:
            time.sleep(3600)
    q = queue.Queue()
    threading.Thread(target=win.hotkey_loop, args=(q,), daemon=True).start()
    root = tk.Tk()
    root.withdraw()
    state = {"target": None}

    def pick(it):
        if it.get("kind") == "file":
            target = state["target"]

            def work():
                try:
                    q.put(("note", "⬇ 下载 " + file_label(it) + " …"))
                    path = save_file(cloud, it)
                    with sh.lock:
                        sh.last_text = None
                    win.set_files([path])
                    with sh.lock:
                        sh.last_seq = win.seq()
                    q.put(("note", "✓ 存在 下载\\飞贴，可以 Ctrl+V 贴文件"))
                    q.put(("paste", target))
                    log("⇢ 贴上文件", it.get("device"), path)
                except Exception as e:
                    q.put(("note", "✗ 文件拿不到：" + str(e)))
                    log("✗ 文件拿不到：", e)
            threading.Thread(target=work, daemon=True).start()
            return
        if it.get("kind") == "image":
            target = state["target"]

            def work():
                try:
                    with sh.lock:
                        sh.last_text = None
                    save_and_set_image(cloud, win, it)
                    with sh.lock:
                        sh.last_seq = win.seq()
                        sh.last_img = win.image_hash()
                    q.put(("paste", target))
                    log("⇢ 贴上图片", it.get("device"), it.get("meta"))
                except Exception as e:
                    log("✗ 图片贴不到：", e)
            threading.Thread(target=work, daemon=True).start()
            return
        content = it["content"]
        with sh.lock:
            sh.last_text = content          # 不要被当成「电脑新 copy」再传上去
        ok = win.set(content)
        with sh.lock:
            sh.last_seq = win.seq()
        root.update()
        win.focus(state["target"])
        if ok:
            root.after(120, win.paste)
        log("⇢ 贴上", it.get("device"), repr(content[:40]))

    def pick_many(its):
        """多选一起贴：文字先（一行一条），图片 / 文件变成文件一起贴（WhatsApp、Telegram、文件夹都收）"""
        target = state["target"]
        texts = [x["content"] for x in its if (x.get("kind") or "text") == "text"]
        media = [x for x in its if x.get("kind") in ("image", "file")]

        def work():
            try:
                if texts:
                    t = "\n".join(texts)
                    with sh.lock:
                        sh.last_text = t
                    win.set(t)
                    with sh.lock:
                        sh.last_seq = win.seq()
                    q.put(("paste", target))
                    if media:
                        time.sleep(0.8)
                if not media:
                    log("⇢ 贴上", len(texts), "条文字")
                    return
                if len(media) == 1 and media[0].get("kind") == "image":
                    with sh.lock:
                        sh.last_text = None
                    save_and_set_image(cloud, win, media[0])
                    with sh.lock:
                        sh.last_seq = win.seq()
                        sh.last_img = win.image_hash()
                    q.put(("paste", target))
                    return
                paths = []
                for i, x in enumerate(media):
                    q.put(("note", f"⬇ 下载中 {i + 1}/{len(media)} …"))
                    paths.append(save_image_file(cloud, x) if x.get("kind") == "image" else save_file(cloud, x))
                with sh.lock:
                    sh.last_text = None
                win.set_files(paths)
                with sh.lock:
                    sh.last_seq = win.seq()
                q.put(("note", f"✓ {len(paths)} 个一起贴上（也可以去文件夹 Ctrl+V）"))
                q.put(("paste", target))
                log("⇢ 贴上", len(paths), "个图片/文件")
            except Exception as e:
                q.put(("note", "✗ 贴不到：" + str(e)))
                log("✗ 多选贴不到：", e)
        threading.Thread(target=work, daemon=True).start()

    def save_many(its):
        """图片存到 图片\\飞贴，存好打开文件夹"""
        def work():
            paths = []
            for i, x in enumerate(its):
                try:
                    q.put(("note", f"⬇ 存图中 {i + 1}/{len(its)} …"))
                    paths.append(save_image_file(cloud, x))
                except Exception as e:
                    log("✗ 图存不到：", e)
            if not paths:
                q.put(("note", "✗ 图存不到"))
                return
            q.put(("note", f"✓ {len(paths)} 张存在 图片\\飞贴"))
            log("⬇ 存图", len(paths), "张")
            try:
                import subprocess
                subprocess.Popen(["explorer", "/select,", paths[-1]])
            except Exception:
                pass
        threading.Thread(target=work, daemon=True).start()

    def send_files(paths):
        if paths is None:
            from tkinter import filedialog
            root.attributes("-topmost", True)
            paths = list(filedialog.askopenfilenames(parent=root, title="飞贴 · 选要发送的文件（每个最多 20MB）"))
        if not paths:
            return

        def work():
            ok = 0
            for path in paths[:10]:
                name = os.path.basename(path)
                try:
                    cloud.push_file(path, lambda i, n: q.put(("note", f"⬆ {name}  {i}/{n}")))
                    ok += 1
                    log("↑ 文件", path)
                except Exception as e:
                    q.put(("note", "✗ " + str(e)))
                    log("✗ 文件发不到：", path, e)
                    time.sleep(2.5)
            if ok:
                q.put(("note", f"✈ {ok} 个文件飞出去了" if ok > 1 else f"✈ {os.path.basename(paths[0]) if len(paths) == 1 else '文件'} 飞出去了"))
        threading.Thread(target=work, daemon=True).start()

    note = {"w": None, "h": None}

    def show_note(text):
        c = THEMES[win.dark_mode()]
        w = note["w"]
        if w is None or not w.winfo_exists():
            w = note["w"] = tk.Toplevel(root)
            w.overrideredirect(True)
            w.attributes("-topmost", True)
            w.configure(bg=c["line"])
            note["lab"] = tk.Label(w, bg=c["card"], fg=c["ink"], padx=16, pady=10, font=("Microsoft YaHei UI", 10))
            note["lab"].pack(padx=1, pady=1)
        note["lab"].configure(text=text)
        w.update_idletasks()
        x = w.winfo_screenwidth() - w.winfo_reqwidth() - 24
        y = w.winfo_screenheight() - w.winfo_reqheight() - 72
        w.geometry(f"+{x}+{y}")
        w.deiconify()
        if note["h"]:
            root.after_cancel(note["h"])
        done = text.startswith(("✈", "✓", "✗"))
        note["h"] = root.after(3500 if done else 60000, lambda: w.withdraw())

    thumbs = Thumbs(cloud, win._ps)

    def prefetch():
        # 背景先把最近几张图的小图做好，打开弹窗就马上有
        while True:
            try:
                with sh.lock:
                    items = list(sh.recent)
                thumbs.make(items)
            except Exception as e:
                log("✗ 小图：", e)
            time.sleep(8)
    threading.Thread(target=prefetch, daemon=True).start()

    pop = Popup(tk, root, sh, cloud.device, pick, win.dark_mode(), on_files=send_files, clip_files=win.get_files, thumbs=thumbs, on_pick_many=pick_many, on_save=save_many)

    def poll():
        try:
            while True:
                cmd, hwnd = q.get_nowait()
                if cmd == "note":
                    show_note(hwnd)
                    continue
                if cmd == "paste":
                    win.focus(hwnd)
                    root.after(150, win.paste)
                    continue
                if cmd == "show":
                    state["target"] = hwnd
                    pop.c = THEMES[win.dark_mode()]
                    x, y = win.cursor()
                    top = pop.show(x, y)
                    top.update()
                    win.focus(win.root_of(top.winfo_id()))
                    top.focus_force()
        except queue.Empty:
            pass
        except Exception:
            log("✗ 弹窗出错：\n" + traceback.format_exc())
        root.after(60, poll)

    root.after(60, poll)
    root.mainloop()


def main():
    pair = PAIR
    if "__PAIR" in pair and len(sys.argv) > 1:
        pair = sys.argv[1]
    if "FEITIE1:" not in pair:
        log("✗ 没有配对码。去飞贴网页「设定」下载已经填好的版本。")
        return
    log(f"飞贴电脑版 v{VERSION} 启动（Python {sys.version.split()[0]}）")
    threading.excepthook = lambda a: log("✗ 线程出错：\n" + "".join(traceback.format_exception(a.exc_type, a.exc_value, a.exc_traceback)))
    url, key, room = parse_pair(pair)
    device = DEVICE if "__DEV" not in DEVICE else "电脑"
    win = Win()
    if not win.single_instance():
        log("已经有一个在跑了，这个退出。")
        return
    cloud = Cloud(url, key, room, device)
    sh = Shared()

    def sync():
        while True:
            try:
                run(cloud, win, sh)
            except Exception as e:   # 开机时还没网络之类的，等一下再来
                log("✗ 启动失败，30 秒后再试：", e)
                time.sleep(30)

    threading.Thread(target=sync, daemon=True).start()
    try:
        popup_main(win, cloud, sh)
    except Exception:
        log("✗ 弹窗出错（同步照常）：\n" + traceback.format_exc())
        while True:
            time.sleep(3600)


if __name__ == "__main__":
    main()
