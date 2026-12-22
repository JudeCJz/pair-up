"""End-to-end check of the PC app, the way the phone talks to it: once over the local network and
once through the internet relay.

    python -m venv v && v/Scripts/pip install cryptography websocket-client
    cargo build && v/Scripts/python tests/e2e.py target/debug/PCRemote.exe wss://<your relay>

Starts its own instance (debug builds take PCREMOTE_TEST_PORT) with a throw-away config and a
random relay room, so an installed PC Remote keeps running untouched. Never sends keys, clicks or
pointer moves.
"""
import ctypes, json, os, queue, secrets, shutil, socket, statistics, struct, subprocess, sys, tempfile, threading, time, winreg
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
import websocket

EXE, RELAY = os.path.abspath(sys.argv[1]), sys.argv[2] if len(sys.argv) > 2 else None
PORT = 47990
ID, KEY = secrets.randbits(63) | 1, secrets.token_bytes(32)
ROOM = "test" + secrets.token_hex(10)
TMP = tempfile.mkdtemp(prefix="pcremote-e2e-")
SIZE = 24 << 20
aes = AESGCM(KEY)


def seal(aad, d):
    n = secrets.token_bytes(12)
    return n + aes.encrypt(n, d, aad)


def unseal(aad, d):
    return aes.decrypt(d[:12], d[12:], aad)


HDR = b"PR\x02\xe0" + struct.pack("<Q", ID)


class Closed(Exception):
    pass


class Udp:
    """Sealed packets with a queue of answers."""
    seq = int(time.time() * 1000) & 0x7FFFFFFF

    def packet(self, ty, body=b""):
        Udp.seq += 1
        return Udp.seq, HDR + seal(HDR, struct.pack("<BI", ty, Udp.seq) + body)

    def got(self, d):
        if len(d) > 40 and d[3] == 0xE0:
            p = unseal(d[:12], d[12:])
            self.answers.put((p[0], struct.unpack("<I", p[1:5])[0], p[5:]))

    def ask(self, ty, body, answer, timeout=5):
        seq, d = self.packet(ty, body)
        t = time.perf_counter()
        self.raw(d)
        while True:
            a = self.answers.get(timeout=max(0.01, timeout - (time.perf_counter() - t)))
            if a[0] == answer and a[1] == seq:
                return a[2], (time.perf_counter() - t) * 1000


class Lan(Udp):
    name = "LAN"

    def __init__(self):
        self.answers = queue.Queue()
        self.s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.s.connect(("127.0.0.1", PORT))
        threading.Thread(target=self.loop, daemon=True).start()

    def loop(self):
        while True:
            try:
                self.got(self.s.recv(4096))
            except OSError:
                time.sleep(0.05)

    def raw(self, d):
        self.s.send(d)

    def stream(self, kind):
        return LanStream(kind)


def hello(kind):
    h = b"PR\x02" + bytes([kind]) + struct.pack("<Q", ID)
    return h + seal(h, b"hello")


class Stream:
    def send(self, d):
        self.put(seal(bytes([0, self.kind]), d))

    def recv(self, timeout=15):
        return unseal(bytes([1, self.kind]), self.take(timeout))

    def ended(self, timeout=5):
        """True when the PC closes the stream (leftover frames are skipped)."""
        end = time.time() + timeout
        try:
            while time.time() < end:
                self.take(max(0.05, end - time.time()))
        except Closed:
            return True
        except (TimeoutError, queue.Empty):
            pass
        return False

    def __enter__(self):
        return self

    def __exit__(self, *a):
        self.close()


class LanStream(Stream):
    def __init__(self, kind):
        self.kind = kind
        self.s = socket.create_connection(("127.0.0.1", PORT), 5)
        self.s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self.s.sendall(hello(kind))

    def put(self, d):
        self.s.sendall(struct.pack("<I", len(d)) + d)

    def _n(self, n):
        b = bytearray()
        while len(b) < n:
            try:
                c = self.s.recv(n - len(b))
            except ConnectionError:
                raise Closed
            if not c:
                raise Closed
            b += c
        return bytes(b)

    def take(self, timeout):
        self.s.settimeout(timeout)
        return self._n(struct.unpack("<I", self._n(4))[0])

    def close(self):
        self.s.close()


class Net(Udp):
    name = "INTERNET"

    def __init__(self):
        self.answers, self.streams, self.n, self.lock = queue.Queue(), {}, 0, threading.Lock()
        for _ in range(20):
            self.ws = websocket.create_connection(
                f"{RELAY}/room/{ROOM}?role=phone", timeout=10, sockopt=((socket.IPPROTO_TCP, socket.TCP_NODELAY, 1),))
            self.ws.settimeout(None)
            self.dead = False
            threading.Thread(target=self.loop, daemon=True).start()
            time.sleep(1)
            if not self.dead:
                return
        raise SystemExit("the PC never joined the relay room")

    def loop(self):
        try:
            while True:
                m = self.ws.recv()
                if not isinstance(m, bytes) or not m:
                    break
                if m[0] == 0:
                    self.got(m[1:])
                elif m[0] == 1:
                    q = self.streams.get(struct.unpack("<I", m[1:5])[0])
                    if q:
                        q.put(m[5:])
                elif m[0] == 2:
                    q = self.streams.pop(struct.unpack("<I", m[1:5])[0], None)
                    if q:
                        q.put(None)
        except Exception:
            pass
        self.dead = True

    def out(self, d):
        with self.lock:
            self.ws.send_binary(d)

    def raw(self, d):
        self.out(b"\0" + d)

    def stream(self, kind):
        return NetStream(self, kind)


class NetStream(Stream):
    def __init__(self, net, kind):
        self.net, self.kind = net, kind
        net.n += 1
        self.n, self.id, self.q = net.n, struct.pack("<I", net.n), queue.Queue()
        net.streams[net.n] = self.q
        self.net.out(b"\1" + self.id + hello(kind))

    def put(self, d):
        self.net.out(b"\1" + self.id + d)

    def take(self, timeout):
        d = self.q.get(timeout=timeout)
        if d is None:
            self.q.put(None)
            raise Closed
        return d

    def close(self):
        if self.net.streams.pop(self.n, None) is not None:
            self.net.out(b"\2" + self.id)


with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Explorer\User Shell Folders") as k:
    DOWNLOADS = os.path.expandvars(winreg.QueryValueEx(k, "{374DE290-123F-4565-9164-39C4925E467B}")[0])

results = []


def check(t, name, fn):
    s = time.perf_counter()
    try:
        note, ok = fn(t), True
    except Exception as e:
        note, ok = f"{type(e).__name__}: {e}", False
    results.append(ok)
    print(f"  {'ok  ' if ok else 'FAIL'} {name:<20} {(time.perf_counter() - s) * 1000:7.0f} ms  {note or ''}", flush=True)


def ping(t):
    v = sorted(t.ask(0x05, struct.pack("<I", 1), 0x06)[1] for _ in range(25))
    return f"median {statistics.median(v):.1f} ms, worst {v[-1]:.1f}"


def answer(kind, req, test, ends=False):
    """One request, one answer; with `ends` the PC must close the stream afterwards."""
    def run(t):
        with t.stream(kind) as s:
            if req is not None:
                s.send(req)
            r = s.recv()
            assert test(r), r[:80]
            assert not ends or s.ended(), "the PC never closed the stream"
            return f"{len(r)} bytes"
    return run


def terminal(shell, cmd, expect):
    def run(t):
        with t.stream(29) as s:
            s.send(struct.pack("<BHH", shell, 100, 30))
            assert s.recv() == b"\0"
            out = b""

            def until(what, timeout=20):
                nonlocal out
                end = time.time() + timeout
                while what not in out:
                    f = s.recv(max(0.1, end - time.time()))
                    assert f[0] == 1, f
                    out += f[1:]

            until(b">")
            t0 = time.perf_counter()
            s.send(b"\1" + cmd + b"\r")
            until(expect)
            dt = (time.perf_counter() - t0) * 1000
            out = b""
            s.send(b"\1ping -t 127.0.0.1\r")
            until(b"TTL=")
            out = b""
            s.send(b"\1\x03")  # Ctrl+C brings the prompt back
            until(b">")
            s.send(b"\2" + struct.pack("<HH", 60, 20))  # the phone was turned
            s.send(b"\1exit\r")
            while s.recv()[0] != 2:
                pass
            assert s.ended()
            return f"answer in {dt:.0f} ms, Ctrl+C works"
    return run


def term_sessions(t):
    """Shells outlive the stream, can be opened again with their output, and end on request."""
    def ask(b):
        with t.stream(29) as s:
            s.send(b)
            return s.recv()

    def ids():
        r = ask(b"\x0a")
        assert r[0] == 0
        out, p = [], 2
        for _ in range(r[1]):
            i, sh, pc, age, n = struct.unpack("<IBBIH", r[p:p + 12])
            out.append((i, r[p + 12:p + 12 + n].decode()))
            p += 12 + n
        return dict(out)

    def until(s, what):
        out = b""
        end = time.time() + 20
        while what not in out:
            try:
                f = s.recv(max(0.1, end - time.time()))
            except (TimeoutError, queue.Empty):
                raise AssertionError(f"no {what} in {out[-300:]}")
            if f[0] == 1:
                out += f[1:]

    with t.stream(29) as s:
        s.send(struct.pack("<BBHH", 11, 1, 50, 20))
        r = s.recv()
        assert r[0] == 0 and len(r) == 5
        me = struct.unpack("<I", r[1:])[0]
        until(s, b">")
        s.send(b"\1echo kept-%OS%\r")
        until(s, b"kept-Windows_NT")
    time.sleep(0.5)
    with t.stream(29) as s:
        s.send(struct.pack("<BBHH", 11, 1, 50, 20))
        second = struct.unpack("<I", s.recv()[1:])[0]
    assert {me, second} <= ids().keys(), "gone after the phone left"
    with t.stream(29) as s:
        s.send(struct.pack("<BIHH", 12, me, 60, 25))
        assert s.recv()[0] == 0
        until(s, b"kept-Windows_NT")
        s.send(b"\1echo again-%OS%\r")
        until(s, b"again-Windows_NT")
    assert ask(struct.pack("<BI", 13, me)) == b"\0" and me not in ids()
    assert ask(struct.pack("<BI", 13, second)) == b"\0"
    with t.stream(29) as s:
        s.send(struct.pack("<BIHH", 12, me, 60, 25))
        assert s.recv()[0] == 1
    return "kept, reopened, two at once, ended"


def start_apps(t):
    with t.stream(30) as s:
        s.send(b"\0")
        r = s.recv()
        n = struct.unpack("<H", r[1:3])[0]
        p, ids = 3, []
        for _ in range(n):
            for k in range(2):
                m = struct.unpack("<H", r[p:p + 2])[0]
                x = r[p + 2:p + 2 + m]
                p += 2 + m
            ids.append(x)
        t0 = time.perf_counter()
        want = ids[:24]
        s.send(bytes([1, 96, len(want)]) + b"".join(struct.pack("<H", len(i)) + i for i in want))
        r = s.recv()
        dt = (time.perf_counter() - t0) * 1000
        p, icons = 2, 0
        for _ in range(r[1]):
            m = struct.unpack("<I", r[p:p + 4])[0]
            icons += r[p + 4:p + 8] == b"\x89PNG"
            p += 4 + m
        s.send(b"\2no.such.app")
        assert s.recv() == b"\1"
    assert n > 10 and icons > 15
    return f"{n} apps, {icons} of {len(want)} icons in {dt:.0f} ms ({len(r) // 1024} KB)"


def spot(t, show, x):
    t.raw(t.packet(0x15, struct.pack("<BHHHIB", show, x, 30000, 60, 0x50FF3030, 0))[1])


def laser(t):
    u = ctypes.windll.user32
    u.FindWindowW.restype = ctypes.c_void_p
    for i in range(30):
        spot(t, 1, 20000 + i * 300)
        time.sleep(0.02)
    time.sleep(0.25)
    h = ctypes.c_void_p(u.FindWindowW("PCRemoteLaser", None))
    assert h and u.IsWindowVisible(h), "no circle on screen"
    spot(t, 0, 0)
    time.sleep(0.6)
    assert not u.IsWindowVisible(h), "the circle stays"
    return "shown, moved, hidden"


def notify(t):
    parts = (b"PC Remote test", t.name.encode(), "Phone notification ✓".encode())
    t.ask(0x60, b"".join(struct.pack("<H", len(x)) + x for x in parts), 0x07)
    return "acknowledged"


def memory():
    out = subprocess.check_output(["tasklist", "/fi", f"PID eq {proc.pid}", "/fo", "csv", "/nh"], text=True)
    return int("".join(c for c in out.split('","')[4] if c.isdigit())) // 1024


def download(t):
    data = open(BIG, "rb").read()
    before, peak, pings = memory(), 0, []
    with t.stream(8) as s:
        s.send(BIG.encode())
        h = s.recv()
        assert h[0] == 0 and struct.unpack("<Q", h[1:9])[0] == SIZE
        t0, got = time.perf_counter(), bytearray()
        while len(got) < SIZE:
            got += s.recv(30)
            if len(pings) < 8 and len(got) > SIZE * (len(pings) + 1) // 10:
                peak = max(peak, memory())
                pings.append(t.ask(0x05, b"\1\0\0\0", 0x06, 20)[1])
        dt = time.perf_counter() - t0
    assert got == data, "damaged"
    assert peak - before < 40, f"memory grew {before} -> {peak} MB"
    return f"{SIZE / dt / 1e6:.1f} MB/s, input answers in {statistics.median(pings):.0f} ms meanwhile, memory {before} -> {peak} MB"


def upload(t):
    d, name = os.urandom(3 << 20), f"e2e {t.name}.bin"
    with t.stream(3) as s:
        n = name.encode()
        s.send(struct.pack("<H", len(n)) + n + struct.pack("<Q", len(d)))
        for i in range(0, len(d), 65536):
            s.send(d[i:i + 65536])
        assert s.recv(60) == b"\0"
    p = os.path.join(DOWNLOADS, "PC Remote", name)
    ok = open(p, "rb").read() == d
    os.remove(p)
    assert ok, "damaged"
    return "3 MB, identical"


def rename_delete(t):
    a = os.path.join(TMP, f"a{t.name}.txt")
    open(a, "w").write("x")
    o, n = a.encode(), b"b.txt"
    with t.stream(19) as s:
        s.send(struct.pack("<H", len(o)) + o + struct.pack("<H", len(n)) + n)
        assert s.recv() == b"\0"
    b = os.path.join(TMP, "b.txt")
    assert os.path.exists(b)
    with t.stream(20) as s:
        s.send(b.encode())
        assert s.recv() == b"\0"
    assert not os.path.exists(b)


def run_cmd(t):
    p = os.path.join(TMP, f"cmd{t.name}.txt")
    with t.stream(23) as s:
        s.send(f"echo hi> {p}".encode())
        assert s.recv() == b"\0"
    for _ in range(50):
        if os.path.exists(p):
            return
        time.sleep(0.1)
    raise AssertionError("the command didn't run")


def screenshot(t):
    with t.stream(9) as s:
        n = struct.unpack("<Q", s.recv(20))[0]
        got = b""
        while len(got) < n:
            got += s.recv()
    assert got[:4] == b"\x89PNG"
    return f"{n // 1024} KB"


def screenshot_live(t):
    """While the screen view runs, which holds Windows' only capture slot."""
    with t.stream(1) as s:
        s.send(bytes([1, 30, 0, 0]))
        assert s.recv()[0] == 1
        return screenshot(t)


def read_part(t):
    with t.stream(14) as s:
        s.send(BIG.encode())
        assert s.recv()[0] == 0
        s.send(struct.pack("<QI", 1000, 1 << 20))
        r = s.recv(40)
    assert r == open(BIG, "rb").read()[1000:1000 + (1 << 20)]
    return "1 MB piece"


def screen(t):
    """Something moves on the desktop (the laser circle) and the phone answers every frame."""
    stop = threading.Event()

    def move():
        i = 0
        while not stop.is_set():
            i += 1
            spot(t, 1, (i * 700) % 65535)
            time.sleep(0.02)

    with t.stream(1) as s:
        s.send(bytes([1, 60, 0, 1]))
        first = s.recv()
        assert first[0] == 1
        th = threading.Thread(target=move)
        th.start()
        try:
            n = size = 0
            key = False
            end = time.time() + 5
            while time.time() < end:
                f = s.recv()
                if f[0] == 2:
                    s.send(b"\2")
                    n += 1
                    size += len(f)
                    key |= bool(f[1] & 1)
            assert key and n > 40, f"{n} frames"
            # The phone stops answering (a stalled link): the PC must hold back.
            held = 0
            end = time.time() + 2
            while time.time() < end:
                try:
                    held += s.recv(0.3)[0] == 2
                except (TimeoutError, queue.Empty):
                    pass
            assert held < 45, f"{held} frames piled up"
        finally:
            stop.set()
            th.join()
    return f"{struct.unpack('<HH', first[1:5])}, {n / 5:.0f} fps, {size * 8 / 5e6:.1f} Mbit/s; stalled link: {held} frames, then waits"


def audio(t):
    with t.stream(2) as s:
        f = s.recv()
        assert f[0] == 1
        return f"{struct.unpack('<I', f[1:5])[0]} Hz"


def webcam(t):
    with t.stream(12) as s:
        s.send(b"\4Test phone")
        r = s.recv()
        if r[0] == 1:
            return "running"
        assert r[0] == 0 and len(r) > 10
        assert s.ended()
        return "refused with a reason: " + r[1:].decode()[:60] + "..."


def thumbs(t):
    with t.stream(15) as s:
        s.send(struct.pack("<H", 96) + os.path.join(TMP, "none.xyz").encode())
        assert s.recv() == b"\1"


def is_list(r):
    return isinstance(json.loads(r), list)


def suite(t):
    print(f"\n{t.name}")
    check(t, "ping", ping)
    check(t, "laser pointer", laser)
    check(t, "notification", notify)
    check(t, "PC status", lambda t: f"{len(t.ask(0x53, b'', 0x54)[0])} bytes")
    check(t, "now playing", lambda t: f"{len(t.ask(0x50, b'', 0x51)[0])} bytes")
    check(t, "terminal PowerShell", terminal(0, b"'a'+'b'+(40+2)", b"ab42"))
    check(t, "terminal cmd", terminal(1, b"set /a 40+2", b"42"))
    check(t, "terminal sessions", term_sessions)
    check(t, "start menu apps", start_apps)
    check(t, "screen view", screen)
    check(t, "phone as speaker", audio)
    check(t, "webcam", webcam)
    check(t, "draw overlay", answer(13, None, lambda r: r == b"\1"))
    check(t, "screenshot", screenshot)
    check(t, "screenshot in view", screenshot_live)
    check(t, "browse start page", answer(7, b"", lambda r: r[0] == 0 and len(r) > 40, ends=True))
    check(t, "download", download)
    check(t, "upload", upload)
    check(t, "play / view file", read_part)
    check(t, "thumbnails", thumbs)
    check(t, "rename, delete", rename_delete)
    check(t, "clipboard", answer(5, None, lambda r: True, ends=True))
    check(t, "clipboard history", answer(18, None, lambda r: len(r) >= 2, ends=True))
    check(t, "task manager", answer(11, b"\0", lambda r: r[0] == 0 and len(r) > 500))
    check(t, "windows", answer(27, b"\0", lambda r: r[0] == 0))
    check(t, "volume mixer", answer(28, b"\0", lambda r: r[0] == 0))
    check(t, "displays", answer(21, None, is_list, ends=True))
    check(t, "app list", answer(24, None, is_list, ends=True))
    check(t, "run command", run_cmd)


cfg = os.path.join(TMP, "PCRemote")
os.makedirs(cfg)
with open(os.path.join(cfg, "config.txt"), "w") as f:
    f.write(f"pin=1234\npower=0\nfiles=1\ncamera=0\nautoupdate=0\nrelay={int(bool(RELAY))}\nrelay_id={ROOM}\n"
            f"relay_url={RELAY or ''}\ndevice={ID:016x}|{KEY.hex()}|E2E test\n")
BIG = os.path.join(TMP, "big.bin")
with open(BIG, "wb") as f:
    f.write(os.urandom(SIZE))
proc = subprocess.Popen([EXE], env={**os.environ, "APPDATA": TMP, "PCREMOTE_TEST_PORT": str(PORT)})
try:
    time.sleep(3)
    print(f"memory at start: {memory()} MB")
    suite(Lan())
    if RELAY:
        suite(Net())
    time.sleep(6)
    print(f"\nmemory at the end: {memory()} MB; {results.count(False)} of {len(results)} failed")
finally:
    proc.kill()
    time.sleep(0.5)
    shutil.rmtree(TMP, ignore_errors=True)
sys.exit(not all(results))
