# 飞贴 · Windows 自动同步
# 电脑 copy → 自动飞去云端；手机/iPad copy 的 → 自动进电脑剪贴板，直接 Ctrl+V。
# 只用 Python 自带的东西，不用 pip。用 pythonw 跑就没有黑窗口。
# 开机自动跑：Win+R → 输入 shell:startup → 把这个文件放进去。
# 纪录在 %APPDATA%\feitie\log.txt

PAIR = "__PAIR__"          # 网页「设定」里下载的版本会自动填好
DEVICE = "__DEV__"         # 这台电脑在列表里显示的名字

import base64, json, os, sys, time, traceback, urllib.request, urllib.error

POLL_CLOUD = 2.0   # 几秒问一次云端
POLL_LOCAL = 0.5   # 几秒看一次本机剪贴板
MAX_LEN = 200000

LOG_DIR = os.path.join(os.environ.get("APPDATA") or os.path.expanduser("~"), "feitie")
os.makedirs(LOG_DIR, exist_ok=True)
LOG = os.path.join(LOG_DIR, "log.txt")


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


# ---------- Windows 剪贴板（ctypes） ----------
class WinClip:
    CF_UNICODETEXT = 13
    GMEM_MOVEABLE = 0x0002

    def __init__(self):
        import ctypes
        from ctypes import wintypes as w
        self.ct = ctypes
        u = ctypes.WinDLL("user32", use_last_error=True)
        k = ctypes.WinDLL("kernel32", use_last_error=True)
        u.OpenClipboard.argtypes = [w.HWND]; u.OpenClipboard.restype = w.BOOL
        u.CloseClipboard.restype = w.BOOL
        u.EmptyClipboard.restype = w.BOOL
        u.IsClipboardFormatAvailable.argtypes = [w.UINT]; u.IsClipboardFormatAvailable.restype = w.BOOL
        u.GetClipboardData.argtypes = [w.UINT]; u.GetClipboardData.restype = w.HANDLE
        u.SetClipboardData.argtypes = [w.UINT, w.HANDLE]; u.SetClipboardData.restype = w.HANDLE
        u.GetClipboardSequenceNumber.restype = w.DWORD
        k.GlobalAlloc.argtypes = [w.UINT, ctypes.c_size_t]; k.GlobalAlloc.restype = w.HGLOBAL
        k.GlobalLock.argtypes = [w.HGLOBAL]; k.GlobalLock.restype = w.LPVOID
        k.GlobalUnlock.argtypes = [w.HGLOBAL]; k.GlobalUnlock.restype = w.BOOL
        k.GlobalFree.argtypes = [w.HGLOBAL]; k.GlobalFree.restype = w.HGLOBAL
        k.CreateMutexW.argtypes = [w.LPVOID, w.BOOL, w.LPCWSTR]; k.CreateMutexW.restype = w.HANDLE
        self.u, self.k = u, k

    def single_instance(self):
        self._mutex = self.k.CreateMutexW(None, False, "Global\\FeitieClipSync")
        return self.ct.get_last_error() != 183  # ERROR_ALREADY_EXISTS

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


# ---------- 云端 ----------
class Cloud:
    def __init__(self, url, key, room, device):
        self.url, self.key, self.room, self.device = url, key, room, device

    def rpc(self, fn, body):
        req = urllib.request.Request(self.url + "/rest/v1/rpc/" + fn,
                                     data=json.dumps(body).encode("utf-8"), method="POST")
        req.add_header("Content-Type", "application/json")
        req.add_header("apikey", self.key)
        if self.key.startswith("eyJ"):
            req.add_header("Authorization", "Bearer " + self.key)
        try:
            with urllib.request.urlopen(req, timeout=10) as r:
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


def run(cloud, clip, sleep=time.sleep, now=time.monotonic, loops=None):
    last_text = clip.get()          # 开着的时候剪贴板里的旧东西不上传
    last_seq = clip.seq()
    top = cloud.pull(0, 1)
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
            if s != last_seq:
                last_seq = s
                t = clip.get()
                if t and t != last_text and len(t) <= MAX_LEN:
                    last_text = t
                    nid = cloud.push(t)
                    last_id = max(last_id, int(nid or 0))
                    log("↑ 上传", repr(t[:40]))
            # 2) 云端有别台设备的新东西 → 放进剪贴板
            if now() >= next_cloud:
                got = cloud.pull(last_id, 20) or []
                if got:
                    last_id = max(int(x["id"]) for x in got)
                    it = got[0]  # 只看最新那条；最新是自己发的就不动剪贴板
                    if it.get("device") != cloud.device and it["content"] != last_text:
                        if clip.set(it["content"]):
                            last_text = it["content"]
                            last_seq = clip.seq()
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


def main():
    pair = PAIR
    if "__PAIR" in pair and len(sys.argv) > 1:
        pair = sys.argv[1]
    if "FEITIE1:" not in pair:
        log("✗ 没有配对码。去飞贴网页「设定」下载已经填好的版本。")
        return
    url, key, room = parse_pair(pair)
    device = DEVICE if "__DEV" not in DEVICE else "电脑"
    clip = WinClip()
    if not clip.single_instance():
        log("已经有一个在跑了，这个退出。")
        return
    cloud = Cloud(url, key, room, device)
    while True:
        try:
            run(cloud, clip)
        except Exception as e:   # 开机时还没网络之类的，等一下再来
            log("✗ 启动失败，30 秒后再试：", e)
            time.sleep(30)


if __name__ == "__main__":
    main()
