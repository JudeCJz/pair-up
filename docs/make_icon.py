"""PC Remote pixel-art launcher icon -> preview PNGs + Android adaptive-icon vector XMLs."""
import math, sys, pathlib
sys.path.insert(0, str(pathlib.Path(__file__).parent.parent / "pylib"))
from PIL import Image

OUT = pathlib.Path(sys.argv[1])          # where previews go
RES = pathlib.Path(sys.argv[2]) if len(sys.argv) > 2 else None   # android res dir

N = 24
P = {
    "K": "#0B1120",  # outline
    "B": "#2563EB",  # phone body (brand blue)
    "L": "#60A5FA",  # highlight
    "D": "#1D4ED8",  # shade
    "S": "#0F172A",  # screen
    "G": "#1E3A8A",  # screen glow
    "C": "#22D3EE",  # mini monitor (cyan)
    "c": "#0E7490",  # monitor shade
    "W": "#FFFFFF",  # cursor / sparkle
    "Y": "#FBBF24",  # wifi
    "O": "#F59E0B",  # wifi outer
    "s": "#00000055",  # drop shadow (alpha)
}
g = [[None] * N for _ in range(N)]

def put(x, y, c):
    if 0 <= x < N and 0 <= y < N:
        g[y][x] = c

# --- phone: outline x 3..14, y 3..21, rounded corners ---
X0, X1, Y0, Y1 = 3, 14, 3, 21
corner = {(X0, Y0), (X1, Y0), (X0, Y1), (X1, Y1)}
for y in range(Y0 + 1, Y1 + 2):           # drop shadow, 1px down-right
    for x in range(X0 + 1, X1 + 2):
        put(x, y, "s")
for y in range(Y0, Y1 + 1):
    for x in range(X0, X1 + 1):
        if (x, y) in corner:
            g[y][x] = None
            continue
        edge = x in (X0, X1) or y in (Y0, Y1)
        put(x, y, "K" if edge else "B")
for y in range(Y0 + 1, Y1):               # bevel: light left, dark right
    put(X0 + 1, y, "L")
    put(X1 - 1, y, "D")
for x in range(X0 + 1, X1):
    put(x, Y1 - 1, "D")
put(X0 + 1, Y1 - 1, "B")
# speaker slot + home button
for x in range(7, 11):
    put(x, 4, "D")
put(8, 19, "L"); put(9, 19, "L")

# --- screen (design 1, chosen by the user) ---
for y in range(6, 18):
    for x in range(5, 13):
        put(x, y, "S")
for x in range(5, 13):
    put(x, 6, "G")
put(5, 7, "G")

# --- mini PC monitor on the screen ---
for y in range(8, 13):
    for x in range(6, 12):
        edge = x in (6, 11) or y in (8, 12)
        put(x, y, "C" if edge else "c")
put(8, 13, "C"); put(9, 13, "C")
for x in range(7, 11):
    put(x, 14, "C")

def stamp(art, ox, oy):
    """Hand-placed pixels; '.' = leave as is."""
    for j, row in enumerate(art):
        for i, ch in enumerate(row):
            if ch != ".":
                put(ox + i, oy + j, ch)

# --- classic outlined mouse arrow, pointing into the monitor ---
# (design 1) white arrow with a dark rim on its right/bottom edges
arrow = ["W....",
         "WW...",
         "WWW..",
         "WWWW.",
         "WW...",
         "..W.."]
ax, ay = 9, 10
for j, row in enumerate(arrow):
    for i, ch in enumerate(row):
        if ch == "W":
            put(ax + i, ay + j, "W")
for j, row in enumerate(arrow):
    for i, ch in enumerate(row):
        if ch == "W":
            for dx, dy in ((1, 0), (0, 1)):
                x, y = ax + i + dx, ay + j + dy
                if g[y][x] != "W":
                    put(x, y, "K")

# --- (design 1) Wi-Fi waves from the phone's top-right corner ---
cx, cy = 14.5, 6.5
for r, col in ((3.5, "Y"), (5.6, "Y"), (7.7, "O")):
    for y in range(N):
        for x in range(15, N):
            d = math.hypot(x - cx, y - cy)
            ang = math.degrees(math.atan2(cy - y, x - cx))
            if abs(d - r) < 0.55 and 5 <= ang <= 80:
                put(x, y, col)

# --- sparkles ---
for (sx, sy) in ((20, 15), (1, 1)):
    put(sx, sy, "W")
    for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
        put(sx + dx, sy + dy, "L")

# ---------------- outputs ----------------
def hex_rgba(h):
    h = h.lstrip("#")
    r, gg, b = int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16)
    a = int(h[6:8], 16) if len(h) == 8 else 255
    return (r, gg, b, a)

BG = "#0F172A"
BG_RING = "#172554"

def background_grid(n=36):
    """36x36 background: navy with a pixelated glow disc."""
    bg = [[BG] * n for _ in range(n)]
    for y in range(n):
        for x in range(n):
            d = math.hypot(x - 17.5, y - 17.5)
            if d < 13.5:
                bg[y][x] = BG_RING
            if d < 11 and (x + y) % 2 == 0:
                bg[y][x] = "#1E3A8A"
    return bg

# Foreground pixel size and offset in the 108-unit adaptive-icon canvas: 24 px x 2.4 = 57.6,
# centred, so every part of the art stays inside the 72-unit circle launchers always show.
FP, FO = 2.4, (108 - 24 * 2.4) / 2

def render(path, k=5, circle=False):
    """Exactly what the vector draws, rasterised at k px per unit (for previews)."""
    from PIL import ImageDraw
    img = Image.new("RGBA", (108 * k, 108 * k), (0, 0, 0, 0))
    d = ImageDraw.Draw(img, "RGBA")
    bg = background_grid()
    for y in range(36):
        for x in range(36):
            d.rectangle([x * 3 * k, y * 3 * k, (x + 1) * 3 * k - 1, (y + 1) * 3 * k - 1], fill=hex_rgba(bg[y][x]))
    for y in range(N):
        for x in range(N):
            c = g[y][x]
            if c:
                x0, y0 = (FO + x * FP) * k, (FO + y * FP) * k
                d.rectangle([round(x0), round(y0), round(x0 + FP * k) - 1, round(y0 + FP * k) - 1], fill=hex_rgba(P[c]))
    if circle:
        mask = Image.new("L", img.size, 0)
        ImageDraw.Draw(mask).ellipse([18 * k, 18 * k, 90 * k, 90 * k], fill=255)
        img.putalpha(mask)
        img = img.crop((18 * k, 18 * k, 90 * k, 90 * k))
    img.save(path)

def preview(path, scale=16, with_bg=True, circle=False):
    size = 36 * scale // 1
    img = Image.new("RGBA", (36 * scale, 36 * scale), (0, 0, 0, 0))
    px = img.load()
    bg = background_grid()
    for y in range(36):
        for x in range(36):
            if with_bg:
                for yy in range(scale):
                    for xx in range(scale):
                        px[x * scale + xx, y * scale + yy] = hex_rgba(bg[y][x])
    # foreground: 24x24 art centred in the 36 grid (6 px margin = adaptive safe zone)
    for y in range(N):
        for x in range(N):
            c = g[y][x]
            if c:
                col = hex_rgba(P[c])
                for yy in range(scale):
                    for xx in range(scale):
                        X, Y = (x + 6) * scale + xx, (y + 6) * scale + yy
                        if col[3] == 255:
                            px[X, Y] = col
                        else:
                            r, gg, b, a = px[X, Y]
                            k = col[3] / 255
                            px[X, Y] = (int(r * (1 - k)), int(gg * (1 - k)), int(b * (1 - k)), 255)
    if circle:
        mask = Image.new("L", img.size, 0)
        mp = mask.load()
        R = img.size[0] / 2 * (66 / 108) * 1.36
        for y in range(img.size[1]):
            for x in range(img.size[0]):
                if math.hypot(x - img.size[0] / 2, y - img.size[1] / 2) < R:
                    mp[x, y] = 255
        img.putalpha(mask)
    img.save(path)

OUT.mkdir(parents=True, exist_ok=True)
preview(OUT / "icon_preview.png", 16)
render(OUT / "icon_round.png", k=4, circle=True)
render(OUT / "icon_full.png", k=5)

def runs(grid, n, key):
    """Horizontal runs of one colour -> SVG path data (each pixel = 3 viewport units)."""
    d = []
    for y in range(n):
        x = 0
        while x < n:
            if grid[y][x] == key:
                s = x
                while x < n and grid[y][x] == key:
                    x += 1
                d.append(f"M{s*3},{y*3}h{(x-s)*3}v3h{-(x-s)*3}z")
            else:
                x += 1
    return "".join(d)

def vector(paths):
    body = "\n".join(
        f'    <path android:fillColor="{col}" android:pathData="{data}" />' for col, data in paths if data)
    return ('<?xml version="1.0" encoding="utf-8"?>\n'
            '<!-- Generated pixel art (make_icon.py): every square is one pixel. -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="108dp" android:height="108dp"\n'
            '    android:viewportWidth="108" android:viewportHeight="108">\n'
            f'{body}\n</vector>\n')

def fg_runs(grid, key):
    """Foreground pixels of one colour at FP units each, offset FO."""
    d = []
    for y in range(N):
        x = 0
        while x < N:
            if grid[y][x] == key:
                s = x
                while x < N and grid[y][x] == key:
                    x += 1
                d.append(f"M{FO + s*FP:g},{FO + y*FP:g}h{(x-s)*FP:g}v{FP:g}h{-(x-s)*FP:g}z")
            else:
                x += 1
    return "".join(d)

if RES:
    def argb(h):  # Android wants #AARRGGBB
        h = h.lstrip("#")
        return "#" + (h[6:8] + h[0:6] if len(h) == 8 else h).upper()
    fg = [(argb(P[k]), fg_runs(g, k)) for k in P]
    (RES / "drawable" / "ic_launcher_foreground.xml").write_text(vector(fg), encoding="utf-8")
    bgg = background_grid()
    bgp = [(argb(c), runs(bgg, 36, c)) for c in (BG, BG_RING, "#1E3A8A")]
    (RES / "drawable" / "ic_launcher_background.xml").write_text(vector(bgp), encoding="utf-8")
    mono = [[("M" if (c and c not in ("s", "S", "G", "c")) else None) for c in row] for row in g]
    (RES / "drawable" / "ic_launcher_monochrome.xml").write_text(vector([("#FF000000", fg_runs(mono, "M"))]), encoding="utf-8")
    print("wrote vectors to", RES)
print("ok")
