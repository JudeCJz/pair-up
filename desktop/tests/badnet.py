"""How the screen view behaves on bad internet: a local stand-in for the relay with a speed limit,
delay, jitter and stalls, and a phone that measures what arrives.

    v/Scripts/python tests/badnet.py target/debug/PCRemote.exe [case ...]

Needs the packages of e2e.py. The PC app sends made-up moving pictures
(PCREMOTE_TEST_PATTERN), nothing is drawn on the screen.
"""
import base64, ctypes, hashlib, os, queue, random, secrets, shutil, socket, struct, subprocess, sys, tempfile, threading, time
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

EXE = os.path.abspath(sys.argv[1])
PORT, RPORT = 47991, 47992
ID, KEY = secrets.randbits(63) | 1, secrets.token_bytes(32)
TMP = tempfile.mkdtemp(prefix="pcremote-bad-")
aes = AESGCM(KEY)
HDR = b"PR\x02\xe0" + struct.pack("<Q", ID)

# name: kbit/s to the phone, one-way delay ms, jitter ms, (stall every s, for s)
CASES = {
    "good 4G": (12000, 45, 15, None),
    "jittery 5G": (8000, 60, 110, None),
    "slow 1.5M": (1500, 80, 40, None),
    "bad 600k": (600, 120, 80, None),
    "awful 250k": (250, 150, 100, None),
    "stalls": (4000, 70, 40, (8, 5)),
    "drop": (None, 60, 30, None),  # 8 Mbit/s, then 700 kbit/s, then 8 again
}


def seal(aad, d):
    n = secrets.token_bytes(12)
    return n + aes.encrypt(n, d, aad)


def unseal(aad, d):
    return aes.decrypt(d[:12], d[12:], aad)


class Link:
    """The PC's connection to the relay, shaped on the way to the phone."""

    def __init__(self, case):
        self.kbps, self.delay, self.jit, self.stall = case
        self.t0 = time.perf_counter()
        self.line = queue.Queue()
        self.arrived = queue.Queue()
        self.sock = None
        self.lock = threading.Lock()
        self.next_out = 0.0
        self.l = socket.socket()
        self.l.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        # A small window, so what doesn't fit through the line waits in the PC, as on the real path.
        self.l.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 32768)
        self.l.bind(("127.0.0.1", RPORT))
        self.l.listen(1)

    def speed(self):
        t = time.perf_counter() - self.t0
        if self.kbps is None:
            return 8000 if t < 12 or t > 27 else 700
        return self.kbps

    def accept(self):
        s, _ = self.l.accept()
        s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        h = b""
        while b"\r\n\r\n" not in h:
            h += s.recv(4096)
        key = [x.split(b": ")[1] for x in h.split(b"\r\n") if x.lower().startswith(b"sec-websocket-key")][0]
        a = base64.b64encode(hashlib.sha1(key + b"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").digest())
        s.sendall(b"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + a + b"\r\n\r\n")
        self.sock = s
        self.t0 = time.perf_counter()
        threading.Thread(target=self.read, daemon=True).start()
        threading.Thread(target=self.deliver, daemon=True).start()

    def _n(self, n):
        """Reads at the line's speed: the rest stays in the PC's buffers."""
        b = bytearray()
        while len(b) < n:
            c = self.sock.recv(min(4096, n - len(b)))
            if not c:
                raise ConnectionError
            b += c
            now = time.perf_counter()
            self.next_out = max(self.next_out, now) + len(c) * 8 / (self.speed() * 1000)
            if self.stall:
                every, dur = self.stall
                t = (now - self.t0) % (every + dur)
                if t > every:
                    self.next_out = now + every + dur - t
            if self.next_out > now:
                time.sleep(self.next_out - now)
        return bytes(b)

    def read(self):
        last = 0.0
        try:
            while True:
                a, b = self._n(2)
                n = b & 127
                if n == 126:
                    n = struct.unpack(">H", self._n(2))[0]
                elif n == 127:
                    n = struct.unpack(">Q", self._n(8))[0]
                m = self._n(4) if b & 128 else b"\0\0\0\0"
                d = self._n(n)
                k = int.from_bytes(d, "little") ^ int.from_bytes((m * (n // 4 + 1))[:n], "little")
                d = k.to_bytes(n, "little")
                if a & 15 == 2:
                    # In order, like TCP: a late packet delays all behind it.
                    last = max(last, time.perf_counter() + (self.delay + random.random() * self.jit) / 1000)
                    self.line.put((last, d))
                elif a & 15 == 9:
                    self.raw(0x8A, d)
        except (ConnectionError, OSError):
            self.line.put((0, None))

    def deliver(self):
        while True:
            at, d = self.line.get()
            time.sleep(max(0, at - time.perf_counter()))
            self.arrived.put(d)
            if d is None:
                return

    def raw(self, op, d):
        n = len(d)
        h = bytes([op]) + (bytes([n]) if n < 126 else b"\x7e" + struct.pack(">H", n))
        with self.lock:
            self.sock.sendall(h + d)

    def to_pc(self, d):
        def later():
            time.sleep((self.delay + random.random() * self.jit * 0.3) / 1000)
            try:
                self.raw(0x82, b"\1\0" + d)
            except OSError:
                pass
        if not hasattr(self, "up"):
            self.up = queue.Queue()

            def run():
                while True:
                    at, x = self.up.get()
                    time.sleep(max(0, at - time.perf_counter()))
                    try:
                        self.raw(0x82, b"\1\0" + x)
                    except OSError:
                        return
            threading.Thread(target=run, daemon=True).start()
            self.up_last = 0.0
        self.up_last = max(self.up_last, time.perf_counter() + (self.delay + random.random() * self.jit * 0.3) / 1000)
        self.up.put((self.up_last, d))


def run(name, case, secs):
    link = Link(case)
    cfg = os.path.join(TMP, "PCRemote")
    os.makedirs(cfg, exist_ok=True)
    with open(os.path.join(cfg, "config.txt"), "w") as f:
        f.write(f"pin=1234\npower=0\nfiles=1\ncamera=0\nautoupdate=0\nrelay=1\nrelay_id=testroom1\nrelay_url=ws://127.0.0.1:{RPORT}\ndevice={ID:016x}|{KEY.hex()}|Bad\n")
    p = subprocess.Popen([EXE], env={**os.environ, "APPDATA": TMP, "PCREMOTE_TEST_PORT": str(PORT), "PCREMOTE_TEST_PATTERN": "1"})
    stop = threading.Event()
    seq = [int(time.time() * 1000) & 0x7FFFFFFF]

    def pkt(ty, body):
        seq[0] += 1
        return seq[0], HDR + seal(HDR, struct.pack("<BI", ty, seq[0]) + body)

    try:
        link.accept()
        time.sleep(1)
        kind = 1
        h = b"PR\x02" + bytes([kind]) + struct.pack("<Q", ID)
        chan = struct.pack("<I", 1)

        def send(d):
            link.to_pc(b"\1" + chan + seal(bytes([0, kind]), d))

        link.to_pc(b"\1" + chan + h + seal(h, b"hello"))
        send(bytes([0, 60, 0, 1]))
        t0 = time.perf_counter()
        first = None
        frames, sizes, pings, asked = [], [], [], {}
        got = 0
        next_ping = t0
        while time.perf_counter() - t0 < secs:
            now = time.perf_counter()
            if now >= next_ping:
                next_ping = now + 0.5
                n, d = pkt(5, b"\0\0\0\0")
                asked[n] = now
                link.to_pc(b"\0" + d)
            try:
                d = link.arrived.get(timeout=0.1)
            except queue.Empty:
                continue
            if d is None:
                print("   link closed by the PC!")
                break
            if d[2] == 0:  # answers to pings
                x = unseal(d[3:15], d[15:])
                n = struct.unpack("<I", x[1:5])[0]
                if x[0] == 6 and n in asked:
                    pings.append((time.perf_counter() - asked.pop(n)) * 1000)
            elif d[2] == 1:
                f = unseal(bytes([1, kind]), d[7:])
                if f[0] == 1:
                    sizes.append((time.perf_counter() - t0, struct.unpack("<HH", f[1:5])))
                elif f[0] == 2:
                    send(b"\2")
                    got += len(f)
                    first = first or time.perf_counter() - t0
                    frames.append(time.perf_counter() - t0)
            elif d[2] == 2:
                print("   stream ended by the PC!")
                break
        gaps = sorted(b - a for a, b in zip(frames, frames[1:])) or [99]
        pings.sort()
        ping = lambda q: pings[int((len(pings) - 1) * q)] if pings else 99999
        print(f"{name:<11} first {first or 99:4.1f} s | {len(frames) / secs:4.1f} fps, worst gap {gaps[-1]:4.1f} s, gap p95 {gaps[int(len(gaps) * .95)] * 1000:4.0f} ms | "
              f"{got * 8 / secs / 1000:5.0f} kbit/s | input answers p50 {ping(.5):5.0f} p95 {ping(.95):5.0f} ms, {len(asked)} open | "
              + " ".join(f"{t:.0f}s:{h}p" for t, (w, h) in sizes[:14]), flush=True)
    finally:
        stop.set()
        p.kill()
        p.wait()
        link.l.close()
        if link.sock:
            link.sock.close()


try:
    for n in sys.argv[2:] or CASES:
        run(n, CASES[n], 40 if n in ("drop", "stalls") else 20)
finally:
    time.sleep(0.5)
    shutil.rmtree(TMP, ignore_errors=True)
