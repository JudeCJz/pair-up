"""Pointer, clicks and keys over bad links: nothing lost, nothing twice, everything in order and in
place. Also the direct way over the internet, the bigger pointer and the answers' own thread.

    v/Scripts/python tests/input.py target/debug/PairUp.exe

Needs the packages of e2e.py; takes about half a minute. A test instance (PAIRUP_TEST_PORT) never
touches the real mouse and keyboard: it writes what it would do to the file PAIRUP_TEST_INPUT.
"""
import base64, hashlib, heapq, itertools, os, queue, random, secrets, shutil, socket, struct, subprocess, sys, tempfile, threading, time
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

EXE = os.path.abspath(sys.argv[1])
PORT, RPORT, SPORT = 47993, 47994, 47995
ID, KEY = secrets.randbits(63) | 1, secrets.token_bytes(32)
TMP = tempfile.mkdtemp(prefix="pairup-input-")
LOG = os.path.join(TMP, "input.log")
aes = AESGCM(KEY)
HDR = b"PR\x02\xe0" + struct.pack("<Q", ID)
rnd = random.Random(7)
clock = itertools.count(int(time.time() * 1000) & 0x3FFFFFFF)


def packet(ty, body=b""):
    seq = next(clock)
    n = secrets.token_bytes(12)
    return seq, HDR + n + aes.encrypt(n, struct.pack("<BI", ty, seq) + body, HDR)


def opened(d):
    if len(d) < 40 or d[3] != 0xE0:
        return None
    p = aes.decrypt(d[12:24], d[24:], d[:12])
    return p[0], struct.unpack("<I", p[1:5])[0], p[5:]


class Later:
    """Runs things at their time."""

    def __init__(self):
        self.h, self.c, self.n = [], threading.Condition(), itertools.count()
        threading.Thread(target=self.run, daemon=True).start()

    def put(self, delay, fn):
        with self.c:
            heapq.heappush(self.h, (time.perf_counter() + delay, next(self.n), fn))
            self.c.notify()

    def run(self):
        while True:
            with self.c:
                while not self.h or self.h[0][0] > time.perf_counter():
                    self.c.wait(max(0.0005, self.h[0][0] - time.perf_counter()) if self.h else None)
                fn = heapq.heappop(self.h)[2]
            try:
                fn()
            except OSError:
                pass


later = Later()


class Wifi:
    """UDP to the PC that loses, delays and mixes up packets, both ways."""

    def __init__(self, loss=0.0, delay=0, jitter=0):
        self.loss, self.delay, self.jitter = loss, delay, jitter
        self.got = lambda d: None
        self.s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.s.bind(("127.0.0.1", 0))
        threading.Thread(target=self.read, daemon=True).start()

    def shaped(self, fn):
        if rnd.random() >= self.loss:
            later.put((self.delay + rnd.random() * self.jitter) / 1000, fn)
            if rnd.random() < self.loss / 3:
                later.put((self.delay + 30) / 1000, fn)

    def send(self, d):
        self.shaped(lambda: self.s.sendto(d, ("127.0.0.1", PORT)))

    def read(self):
        while True:
            try:
                d = self.s.recv(4096)
            except ConnectionError:
                continue
            except OSError:
                return
            self.shaped(lambda d=d: self.got(d))


class Relay:
    """Stand-in for the internet relay: in order, but late."""

    def __init__(self, delay=80):
        self.delay, self.got, self.sock = delay, lambda d: None, None
        self.lock = threading.Lock()
        self.l = socket.socket()
        self.l.bind(("127.0.0.1", RPORT))
        self.l.listen(1)
        threading.Thread(target=self.run, daemon=True).start()

    def run(self):
        while True:
            try:
                s, _ = self.l.accept()
                h = b""
                while b"\r\n\r\n" not in h:
                    h += s.recv(4096)
                key = [x.split(b": ")[1] for x in h.split(b"\r\n") if x.lower().startswith(b"sec-websocket-key")][0]
                a = base64.b64encode(hashlib.sha1(key + b"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").digest())
                s.sendall(b"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + a + b"\r\n\r\n")
                self.sock = s
                f = s.makefile("rb")
                while True:
                    a, b = f.read(2)
                    n = b & 127
                    n = struct.unpack(">H", f.read(2))[0] if n == 126 else struct.unpack(">Q", f.read(8))[0] if n == 127 else n
                    m = f.read(4) if b & 128 else b"\0\0\0\0"
                    d = bytes(x ^ m[i & 3] for i, x in enumerate(f.read(n)))
                    if a & 15 == 2 and d[2:3] == b"\0":  # phone number u16, then as on the phone's side
                        later.put(self.delay / 1000, lambda d=d: self.got(d[3:]))
                    elif a & 15 == 9:
                        self.raw(0x8A, d)
            except (OSError, ValueError):
                self.sock = None

    def raw(self, op, d):
        n = len(d)
        with self.lock:
            self.sock.sendall(bytes([op]) + (bytes([n]) if n < 126 else b"\x7e" + struct.pack(">H", n)) + d)

    def send(self, d):
        later.put(self.delay / 1000, lambda: self.sock and self.raw(0x82, b"\1\0\0" + d))


class Phone:
    """The sending side of android/.../net/InputQueue.kt, as simple as it can be."""

    def __init__(self, *ways):
        self.ways, self.epoch, self.fresh = ways, next(clock), 1
        self.x = self.y = self.v = 0
        self.open, self.newest, self.ack, self.sent = [], 0, -1, None
        self.lock = threading.Lock()
        for w in ways:
            w.got = self.answer

    def totals(self):
        return struct.pack("<iiiiIHH", self.x, self.y, self.v, 0, 0, 0, 0)

    def key(self, vk):
        with self.lock:
            self.open.append((next(clock), self.totals(), struct.pack("<BHHB", 0x20, 3, vk, 2)))

    def flush(self):
        with self.lock:
            ev = self.open[:20]
            now = self.totals() if len(ev) == len(self.open) else ev[-1][1]
            b = struct.pack("<IB", self.epoch, self.fresh | 2) + now + bytes([len(ev)])
            b += b"".join(struct.pack("<I", n) + t + d for n, t, d in ev)
            seq, d = packet(0x16, b)
            if len(ev) == len(self.open) and now != self.sent:
                self.newest, self.sent = seq, now  # any later answer covers it
        for w in self.ways:
            w.send(d)

    def answer(self, d):
        a = opened(d)
        if a and a[0] == 0x17:
            epoch, last = struct.unpack("<II", a[2])
            with self.lock:
                if epoch == self.epoch:
                    self.fresh = 0
                    self.ack = max(self.ack, a[1])
                    self.open = [e for e in self.open if e[0] > last]

    def settled(self):
        return not self.open and self.ack >= self.newest


def log():
    try:
        return open(LOG).read().split("\n")[:-1]
    except FileNotFoundError:
        return []


def drive(phone, secs, at=lambda t: None):
    skip, want, i = len(log()), [], 0
    t0 = time.perf_counter()
    while (t := time.perf_counter() - t0) < secs:
        at(t)
        phone.x += rnd.randint(-9, 12)
        phone.y += rnd.randint(-5, 5)
        phone.v += 1
        if i % 7 == 3:
            vk = 0x41 + i // 7 % 26
            phone.key(vk)
            want.append((vk, phone.x, phone.y))
        phone.flush()
        i += 1
        time.sleep(0.008)
    end = time.time() + 6
    while not phone.settled() and time.time() < end:
        phone.flush()
        time.sleep(0.03)
    assert phone.settled(), "not everything was confirmed"
    x = y = v = 0
    got = []
    for l in log()[skip:]:
        k, *a = l.split()
        if k == "move":
            x, y = x + int(a[0]), y + int(a[1])
        elif k == "scroll":
            v += int(a[0])
        elif k == "tap":
            got.append((int(a[0]), x, y))
        else:
            raise AssertionError(l)
    assert got == want, f"{len(got)} keys, {len(want)} sent; first difference " + str(next(((a, b) for a, b in zip(got, want) if a != b), None))
    assert (x, y, v) == (phone.x, phone.y, phone.v), ((x, y, v), (phone.x, phone.y, phone.v))
    return f"{len(want)} keys in order and in place, moved exactly {x}, {y}"


def wait_for(fn, secs=3):
    end = time.time() + secs
    while time.time() < end:
        if (r := fn()) is not None:
            return r
        time.sleep(0.02)
    raise AssertionError("nothing came")


relay = Relay()
stun = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
stun.bind(("127.0.0.1", SPORT))


def stun_loop():
    while True:
        d, a = stun.recvfrom(100)
        ip, port = bytes(x ^ c for x, c in zip((203, 0, 113, 9), d[4:8])), 5555 ^ 0x2112
        stun.sendto(b"\1\1\0\x0c" + d[4:20] + struct.pack(">HHBBH", 0x20, 8, 0, 1, port) + ip, a)


threading.Thread(target=stun_loop, daemon=True).start()


def outage():
    w = Wifi(0, 3, 3)

    def at(t):
        w.loss = 1.0 if 1 < t < 2 else 0.0
    return drive(Phone(w), 3, at)


def features():
    w = Wifi()
    q = queue.Queue()
    w.got = lambda d: q.put(opened(d))
    w.send(packet(0x05, struct.pack("<IB", 5, 1))[1])
    p = q.get(timeout=3)[2]
    n = p[12]
    m = p[13 + n]
    assert p[14 + n + m:] == b"\3", p
    w.send(packet(0x05, struct.pack("<I", 5))[1])
    assert len(q.get(timeout=3)[2]) == 14 + n + m, "an older phone gets the older answer"
    return "announced to a phone that asks, older phones see no difference"


def cursor():
    w, skip = Wifi(), len(log())
    lines = lambda: [int(l.split()[1]) for l in log()[skip:] if l.startswith("cursor")]
    w.send(packet(0x05, struct.pack("<IB", 5, 3))[1])
    big = wait_for(lambda: lines()[0] if lines() else None)
    w.send(packet(0x05, struct.pack("<IB", 5, 1))[1])
    back = wait_for(lambda: lines()[1] if len(lines()) > 1 else None)
    assert big > back, lines()
    w.send(packet(0x05, struct.pack("<IB", 5, 3))[1])
    wait_for(lambda: True if len(lines()) > 2 else None)
    w.send(packet(0x09)[1])  # the phone leaves without switching it off
    assert wait_for(lambda: lines()[3] if len(lines()) > 3 else None) == back
    assert not os.path.exists(os.path.join(TMP, "PairUp", "cursor-size.txt"))
    return f"{back} to {big} and back, also when the phone leaves"


def answers():
    """Slow questions must not hold up the pointer."""
    w, q = Wifi(), queue.Queue()
    w.got = lambda d: q.put((time.perf_counter(), opened(d)))
    asked, times = {}, []
    for i in range(60):
        w.send(packet(0x50 if i % 2 else 0x53)[1])
        n, d = packet(0x05, struct.pack("<I", 5))
        asked[n] = time.perf_counter()
        w.send(d)
        time.sleep(0.02)
    time.sleep(0.5)
    kinds = set()
    while not q.empty():
        t, a = q.get()
        kinds.add(a[0])
        if a[0] == 6:
            times.append((t - asked[a[1]]) * 1000)
    assert {0x51, 0x54} <= kinds, kinds
    times.sort()
    assert len(times) == 60 and times[56] < 40, times[-5:]
    return f"answers p50 {times[30]:.1f} ms, p95 {times[56]:.1f} ms while it is asked for songs and status"


def direct():
    w, straight, via = Wifi(), queue.Queue(), queue.Queue()
    w.got = lambda d: straight.put(opened(d))
    relay.got = lambda d: via.put(opened(d))
    ip, port = w.s.getsockname()
    mine = b"\1\4" + socket.inet_aton(ip) + struct.pack("<H", port)
    outside = b"\4" + bytes((203, 0, 113, 9)) + struct.pack("<H", 5555)
    seen = b""
    for _ in range(12):
        relay.send(packet(0x18, mine)[1])
        a = via.get(timeout=3)
        if a[0] == 0x19:
            seen = a[2]
        if outside in seen:
            break
        time.sleep(0.25)
    assert outside in seen, seen
    assert straight.get(timeout=3)[0] == 0x19, "nothing came straight"
    s = socket.socket(socket.AF_INET6, socket.SOCK_DGRAM)
    s.settimeout(1)
    s.sendto(b"PR\x02\x01", ("::1", PORT))
    s.sendto(packet(0x05, struct.pack("<I", 5))[1], ("::1", PORT))
    assert opened(s.recv(4096))[0] == 6
    try:
        s.recv(4096)
        raise AssertionError("a stranger got an answer over IPv6")
    except TimeoutError:
        pass
    for _ in range(3):
        relay.send(packet(0x18, bytes(rnd.randbytes(rnd.randint(0, 60))))[1])
    return "addresses swapped, reached straight, IPv6 only with the key"


CHECKS = {
    "features": features,
    "clean Wi-Fi": lambda: drive(Phone(Wifi(0, 1, 1)), 2),
    "30% lost, mixed up": lambda: drive(Phone(Wifi(0.3, 5, 60)), 3),
    "relay only": lambda: drive(Phone(relay), 3),
    "both ways at once": lambda: drive(Phone(Wifi(0.5, 5, 20), relay), 3),
    "1 s without Wi-Fi": outage,
    "bigger pointer": cursor,
    "answers' own thread": answers,
    "direct way": direct,
}

cfg = os.path.join(TMP, "PairUp")
os.makedirs(cfg)
with open(os.path.join(cfg, "config.txt"), "w") as f:
    f.write(f"pin=1234\npower=0\nfiles=0\ncamera=0\nautoupdate=0\nrelay=1\nrelay_id=testroom2\nrelay_url=ws://127.0.0.1:{RPORT}\ndevice={ID:016x}|{KEY.hex()}|Input\n")
proc = subprocess.Popen([EXE], env={**os.environ, "APPDATA": TMP, "PAIRUP_TEST_PORT": str(PORT), "PAIRUP_TEST_INPUT": LOG, "PAIRUP_TEST_STUN": f"127.0.0.1:{SPORT}"})
bad = 0
try:
    wait_for(lambda: relay.sock, 15)
    time.sleep(0.5)
    for name, fn in CHECKS.items():
        try:
            print(f"  ok   {name:<20} {fn()}", flush=True)
        except Exception as e:
            bad += 1
            print(f"  FAIL {name:<20} {type(e).__name__}: {e}", flush=True)
        relay.got = lambda d: None
finally:
    proc.kill()
    proc.wait()
    time.sleep(0.3)
    shutil.rmtree(TMP, ignore_errors=True)
print(f"{bad} of {len(CHECKS)} failed")
sys.exit(bool(bad))
