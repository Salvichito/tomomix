#!/usr/bin/env python3
"""Turns the app's drawings (the .svg files in the iOS asset catalog) into the
one file of ready-to-draw pictures each board uses, firmware/<board>/art.bin, and the header
that names them, core/art_ids.h.

Everything is drawn once here, at the size the board's screen shows it, with
the paper-cut edge and shadow already on it (the app does that while it runs;
see TomoArt.kt). Needs: pip install resvg-py pillow numpy scipy

    python3 tools/make_art.py            (from the ESP32 folder; a few minutes)
"""
import io, json, math, os, struct, sys, zlib
import numpy as np
from PIL import Image, ImageDraw, ImageFont
from scipy.ndimage import gaussian_filter
import resvg_py

HERE = os.path.dirname(os.path.abspath(__file__))
ESP = os.path.dirname(HERE)
REPO = os.path.dirname(ESP)
if len(sys.argv) > 1:
    REPO = sys.argv[1]
CATALOG = os.path.join(REPO, "TamaEmu/Resources/Assets.xcassets")
ART = os.path.join(CATALOG, "Tomomix")
FONT = os.path.join(REPO, "Android/app/src/main/res/font/nunito.ttf")

BOARDS = ["lcd154", "amoled216"]  # by the scale of their screens: 240 pixels, 480 pixels
SCALE = int(sys.argv[2]) if len(sys.argv) > 2 else 0
if not SCALE:                    # one after the other, then the header
    import re, subprocess
    out = [subprocess.run([sys.executable, __file__, REPO, str(n + 1)], check=True, capture_output=True, text=True).stdout for n in range(len(BOARDS))]
    crcs = [re.search(r"crc (\w+)", o)[1] for o in out]
    path = os.path.join(ESP, "core/art_ids.h")
    text = open(path).read()
    open(path, "w").write(text.replace("ART_CRCS_GO_HERE", ", ".join(f"0x{c}u" for c in crcs)))
    print("".join(out), end="")
    sys.exit()
SIDE = 240 * SCALE               # the screen
SS = 4 // SCALE                  # drawn this much bigger, then shrunk
STAGE_H = SIDE * 0.64
SIZE = STAGE_H * 0.86            # a character's square
POOP = STAGE_H * 0.52
FROG = SIZE * 1.35 * 0.8
K = SIDE / 300
SHADOW = (0x5A, 0x3B, 0x8C)

CHARS = ["baby", "child-good", "child-bad", "teen-excellent", "teen-good", "teen-bad",
         "1a", "1b", "1c", "1d", "2a", "2b", "2c", "2d", "3a", "3b", "3c", "3d"]
POSES = ["idle-1", "blink", "eat-1", "eat-2", "refuse", "happy", "sick", "look", "look-right"]


def svg_path(name):
    if name == "t7-icon-memory":
        return os.path.join(CATALOG, "T7IconMemory.imageset/memory.svg")
    return os.path.join(ART, name + ".imageset", name + ".svg")


_svg = {}


def raster(name, w, h, fill=False):
    """The drawing in a w x h box (fitted, keeping its shape), premultiplied float RGBA."""
    if name not in _svg:
        _svg[name] = open(svg_path(name), encoding="utf8").read()
    s = _svg[name]
    probe = Image.open(io.BytesIO(bytes(resvg_py.svg_to_bytes(svg_string=s))))
    a = probe.width / probe.height
    dw, dh = w, h
    if not fill:
        if dw / dh > a:
            dw = dh * a
        else:
            dh = dw / a
    big = Image.open(io.BytesIO(bytes(resvg_py.svg_to_bytes(svg_string=s, width=max(1, round(dw)))))).convert("RGBA")
    px = np.asarray(big).astype(np.float32) / 255
    px[..., :3] *= px[..., 3:]
    if big.size != (max(1, round(dw)), max(1, round(dh))):
        px = resize(px, max(1, round(dw)), max(1, round(dh)))
    out = np.zeros((round(h), round(w), 4), np.float32)
    x = (out.shape[1] - px.shape[1]) // 2
    y = (out.shape[0] - px.shape[0]) // 2
    ph, pw = min(px.shape[0], out.shape[0]), min(px.shape[1], out.shape[1])
    x = max(0, x); y = max(0, y)
    out[y:y + ph, x:x + pw] = px[:ph, :pw]
    return out


def resize(px, w, h):
    return np.dstack([np.asarray(Image.fromarray(px[..., i], "F").resize((w, h), Image.BOX if w <= px.shape[1] else Image.BILINEAR)) for i in range(4)])


def over(dst, src):
    return src + dst * (1 - src[..., 3:])


def shift(a, dx, dy):
    """The picture moved by whole pixels, empty where nothing comes in."""
    out = np.zeros_like(a)
    h, w = a.shape[:2]
    x0, x1 = max(0, dx), min(w, w + dx)
    y0, y1 = max(0, dy), min(h, h + dy)
    if x0 < x1 and y0 < y1:
        out[y0:y1, x0:x1] = a[y0 - dy:y1 - dy, x0 - dx:x1 - dx]
    return out


def tinted(alpha, rgb):
    out = np.zeros(alpha.shape + (4,), np.float32)
    for i in range(3):
        out[..., i] = alpha * rgb[i] / 255
    out[..., 3] = alpha
    return out


def paper(px, edge):
    """A white rim and two soft shadows, as TomoArt.sprite. px has room around it already."""
    rim = np.zeros_like(px)
    for i in range(8):
        a = i * math.pi / 4
        s = shift(px[..., 3], round(math.cos(a) * edge), round(math.sin(a) * edge))
        rim = over(rim, tinted(s, (255, 255, 255)))
    rim = over(rim, px)
    plum = gaussian_filter(rim[..., 3], 0.57735 * edge * 3) * (0x73 / 255)
    dark = gaussian_filter(rim[..., 3], 0.57735 * max(edge * 0.5, 1)) * (0x24 / 255)
    out = tinted(shift(plum, round(edge * 1.2), round(edge * 2.4)), SHADOW)
    out = over(out, tinted(shift(dark, 0, round(edge * 0.6)), (0, 0, 0)))
    return over(out, rim)


def runs(v, a8):
    """The picture row by row as runs of alike pixels (gfx.cpp, blitRuns): art this flat gets several
    times smaller, and most of it is drawn without looking at what is behind. A table of where each
    row starts, then for each run its kind << 13 | length and what the kind needs."""
    GAP, FLAT, COLORS, BLEND, TINT = range(5)
    h, w = a8.shape
    table, body = [], bytearray()
    for y in range(h):
        table.append(h * 4 + len(body))
        c, m = v[y], a8[y]
        # Stretches where the same thing goes on: see-through, one solid colour, solid, one colour, neither.
        x, pieces = 0, []
        kind = np.where(m == 0, GAP, np.where(m == 255, FLAT, TINT))
        cuts = np.flatnonzero((kind[1:] != kind[:-1]) | ((c[1:] != c[:-1]) & (kind[1:] != GAP))) + 1
        for x0, x1 in zip([0, *cuts], [*cuts, w]):
            k = int(kind[x0])
            if k != GAP and x1 - x0 < 4:       # too short to be worth a run of its own
                k = COLORS if k == FLAT else BLEND
                if pieces and pieces[-1][0] == k:
                    pieces[-1][2] = x1
                    continue
            pieces.append([k, x0, x1])
        for k, x0, x1 in pieces:
            body += struct.pack("<H", k << 13 | (x1 - x0))
            if k in (FLAT, TINT):
                body += struct.pack("<H", int(c[x0]))
            elif k != GAP:
                body += c[x0:x1].astype("<u2").tobytes()
            if k in (BLEND, TINT):
                body += m[x0:x1].tobytes() + bytes((x1 - x0) % 2)
    return struct.pack(f"<{h}I", *table) + bytes(body)


class Book:
    def __init__(self):
        self.names, self.rows, self.data = [], [], bytearray()

    def add(self, ident, px, box, off, alpha_only=False):
        """px: premultiplied, at screen size. box: the size it's placed by. off: where px starts in the box."""
        a = np.clip(px[..., 3] if px.ndim == 3 else px, 0, 1)
        a8 = np.rint(a * 255).astype(np.uint8)
        a8[a8 < 3] = 0
        ys, xs = np.nonzero(a8)
        if len(xs) == 0:
            raise SystemExit(ident + " is empty")
        x0, x1, y0, y1 = xs.min(), xs.max() + 1, ys.min(), ys.max() + 1
        a8 = a8[y0:y1, x0:x1]
        while len(self.data) % 4:
            self.data.append(0)
        start = len(self.data)
        if not alpha_only:
            c = px[y0:y1, x0:x1, :3] / np.maximum(px[y0:y1, x0:x1, 3:], 1e-4)
            c = np.clip(c, 0, 1)
            v = (np.rint(c[..., 0] * 31).astype(np.uint16) << 11) | (np.rint(c[..., 1] * 63).astype(np.uint16) << 5) | np.rint(c[..., 2] * 31).astype(np.uint16)
            v[a8 == 0] = 0
            self.data += runs(v, a8) if SCALE > 1 else v.astype("<u2").tobytes()
        if alpha_only or SCALE == 1:
            self.data += a8.tobytes()
        self.names.append(ident)
        self.rows.append((start, int(off[0] + x0), int(off[1] + y0), a8.shape[1], a8.shape[0], box[0], box[1], 1 if alpha_only else 2 if SCALE > 1 else 0))


def ident(name):
    return "A_" + name.upper().replace("-", "_").replace("TOMO_", "")


book = Book()


def sprite(name, w, h, edge=0.0, fill=False, as_name=None, alpha_only=False):
    pad = math.ceil(edge * 7) + 1 if edge else 1
    iw, ih = round(w), round(h)
    art = raster(name, iw * SS, ih * SS, fill)
    big = np.zeros(((ih + 2 * pad) * SS, (iw + 2 * pad) * SS, 4), np.float32)
    big[pad * SS:pad * SS + art.shape[0], pad * SS:pad * SS + art.shape[1]] = art
    if edge:
        big = paper(big, edge * SS)
    small = resize(big, iw + 2 * pad, ih + 2 * pad)
    book.add(ident(as_name or name), small, (iw, ih), (-pad, -pad), alpha_only)


def ink(name):
    a = raster(name, 64, 64)[..., 3]
    ys, xs = np.nonzero(a > 40 / 255)
    return (xs.min() / 64, ys.min() / 64, (xs.max() - xs.min() + 1) / 64, (ys.max() - ys.min() + 1) / 64)


# ---- characters, in order: CHARS x POSES first, so a picture is found by number ----
for c in CHARS:
    for p in POSES:
        sprite(f"tomo-{c}-{p}", SIZE, SIZE, SIZE * 0.012)
GHOST = 160 * SCALE
for c in CHARS:
    sprite(f"tomo-{c}-idle-1", GHOST, GHOST, as_name=f"tomo-ghost-{c}")
for c in CHARS:
    sprite(f"tomo-{c}-idle-1", 50 * SCALE, 50 * SCALE, as_name=f"tomo-small-{c}")
inks = [ink(f"tomo-{c}-idle-1") for c in CHARS]

# ---- things ----
E = SIZE * 0.012
sprite("tomo-blanket", SIZE * 1.163, SIZE * 1.163, E)
for n in ["needy-1", "needy-2", "needy-3", "sick-1", "sick-2", "sick-3", "confused-1", "confused-2", "confused-2-1"]:
    sprite("tomo-" + n, SIZE * 0.4, SIZE * 0.4, SIZE * 0.008)
for i in (1, 2, 3):
    sprite(f"tomo-zzz-{i}", SIZE * 0.5, SIZE * 0.5, SIZE * 0.008)
sprite("tomo-thought", SIZE * 0.52, SIZE * 0.52)
for f in ("meal", "snack"):
    for i in (1, 2, 3):
        sprite(f"tomo-{f}-{i}", SIZE * 0.44, SIZE * 0.44, E)
    sprite(f"tomo-{f}-1", SIZE * 0.221, SIZE * 0.221, as_name=f"tomo-{f}-thought")
    sprite(f"tomo-{f}-1", 62 * K, 62 * K, as_name=f"tomo-{f}-menu")
sprite("tomo-light-on", 62 * K, 62 * K)
sprite("tomo-light-off", 62 * K, 62 * K)
sprite("tomo-selection", 100 * K, 100 * K)
sprite("tomo-heart", SIZE * 0.24, SIZE * 0.24)
sprite("tomo-star-fallen", 18 * SCALE, 22 * SCALE, as_name="tomo-sparkle")
sprite("tomo-star-fallen", 60 * K, 60 * K, 2 * K, as_name="tomo-star-big")
sprite("tomo-star-fallen", 30 * K * 1.5, 30 * K * 1.9, 2 * 30 * K / 26, as_name="tomo-star-paper")
sprite("tomo-star-fallen", 22 * K * 1.5, 22 * K * 1.9, as_name="tomo-star-flying")
sprite("tomo-star-fallen", SIDE * 0.16, SIDE * 0.2, as_name="tomo-star-fixed")
sprite("tomo-star-fallen", 13 * SCALE, 13 * SCALE, as_name="tomo-star-badge")
SH = SIDE * 1.08
SW = SH * 481 / 1075
sprite("tomo-swoosh", SW, SH, fill=True)
for i in range(1, 9):
    sprite(f"tomo-swoosh-sparkle-{i}", SW, SH, fill=True)
for s in ("small", "big"):
    sprite(f"tomo-poop-{s}", POOP, POOP, POOP * 0.02)
    for w in (1, 2, 3):
        sprite(f"tomo-poop-{s}-wave-{w}", POOP, POOP)
        sprite(f"tomo-poop-{s}-wave-{w}-flip", POOP, POOP)
sprite("tomo-healing-frog", FROG, FROG, E)
sprite("tomo-healing-cloud", FROG, FROG)
sprite("tomo-evolution", 180 * SCALE, 180 * SCALE)
sprite("tomo-arrow", SIDE * 0.17, SIDE * 0.17)
for i in ["food", "light", "game", "medicine", "star", "clean", "status", "discipline", "attention"]:
    sprite("tomo-icon-" + i, SIDE * 0.108, SIDE * 0.108, alpha_only=True)
sprite("t7-icon-memory", SIDE * 0.108, SIDE * 0.108, as_name="tomo-icon-album", alpha_only=True)
for i in ["hunger", "happy", "discipline"]:
    sprite("tomo-meter-" + i, SIDE * 0.1, SIDE * 0.1, alpha_only=True)


# ---- the room and the meadow: paper layers, each with its soft shadow ----
def layer(name, soft, drop, full=True):
    big = raster(name, SIDE * SS, SIDE * SS)
    out = np.zeros_like(big)
    if soft:
        a = gaussian_filter(big[..., 3], 0.57735 * SIDE * SS * soft) * (0x59 / 255)
        out = tinted(shift(a, round(SIDE * SS * drop * 0.4), round(SIDE * SS * drop)), SHADOW)
    return out, big


LAYERS = [("base", 0, 0), ("hill", 0.05, 0.012), ("bush-right", 0.04, 0.015), ("bush-left", 0.04, 0.015)]


def scenery(name):
    out = np.zeros((SIDE * SS, SIDE * SS, 4), np.float32)
    for part, soft, drop in LAYERS:
        n = f"{name}-{part}"
        if not os.path.exists(svg_path(n)):
            continue
        sh, px = layer(n, soft, drop)
        out = over(over(out, sh), px)
    book.add(ident(name), resize(out, SIDE, SIDE), (SIDE, SIDE), (0, 0))


for s in ("tomo-room", "tomo-outdoors", "tomo-outdoors-birth"):
    scenery(s)
for name, versions in (("tomo-outdoors", 6), ("tomo-outdoors-birth", 0)):
    for part in ("flowers-right", "flowers-left"):
        for v in range(versions + 1):
            n = f"{name}-{part}" + (f"-{v}" if v else "")
            sh, px = layer(n, 0.02, 0.01)
            book.add(ident(n) + ("_0" if versions and v == 0 else ""), resize(over(sh, px), SIDE, SIDE), (SIDE, SIDE), (0, 0))

# The plant can tip over: on its own, its shadow apart, and once more with the leaf that runs
# off the drawing's edge rounded off (TomoScene.kt, leafTip).
big = raster("tomo-room-plant", SIDE * SS, SIDE * SS)


def plant(px, tag):
    a = gaussian_filter(px[..., 3], 0.57735 * SIDE * SS * 0.045) * (0x59 / 255)
    book.add("A_PLANT" + tag, resize(px, SIDE, SIDE), (SIDE, SIDE), (0, 0))
    book.add("A_PLANT_SHADOW" + tag, resize(tinted(a, SHADOW), SIDE, SIDE), (SIDE, SIDE), (0, 0))


plant(big, "")
s = SIDE * SS / 596
m = Image.new("L", (SIDE * SS, SIDE * SS), 255)
d = ImageDraw.Draw(m)
d.rectangle((576 * s, 200 * s, SIDE * SS, 290 * s), fill=0)
d.ellipse((556 * s, 216 * s, 596 * s, 275 * s), fill=255)
d.rectangle((556 * s, 200 * s, 576 * s - 1, 290 * s), fill=255)
plant(big * (np.asarray(m).astype(np.float32) / 255)[..., None], "_TIP")

# ---- letters: Nunito ExtraBold ----
FONTS = [11, 13, 16, 20, 30]
CHARSET = [chr(i) for i in range(32, 127)] + list("…–—’·♥♡★°←→")
HEART = "M50 88 C20 64 8 48 8 32 C8 18 18 9 30 9 C39 9 46 14 50 22 C54 14 61 9 70 9 C82 9 92 18 92 32 C92 48 80 64 50 88Z"
STAR = "M50 6 L62 38 L96 40 L69 61 L79 94 L50 75 L21 94 L31 61 L4 40 L38 38Z"
ARROW = {"→": "M10 40H58V18L94 50L58 82V60H10Z", "←": "M90 40H42V18L6 50L42 82V60H90Z"}


def shape(ch, n):
    if ch == "♡":
        body = f'<path d="{HEART}" transform="translate(6 6) scale(.88)" fill="none" stroke="#fff" stroke-width="11"/>'
    else:
        body = f'<path d="{HEART if ch == "♥" else STAR if ch == "★" else ARROW[ch]}" fill="#fff"/>'
    s = f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100" width="{n}" height="{n}">{body}</svg>'
    return np.asarray(Image.open(io.BytesIO(bytes(resvg_py.svg_to_bytes(svg_string=s)))).convert("RGBA"))[..., 3]


font_rows, glyph_rows = [], []
for points in FONTS:
    px = points * SCALE
    f = ImageFont.truetype(FONT, px * SS)
    f.set_variation_by_axes([800])
    first = len(glyph_rows)
    for ch in CHARSET:
        if ch in "♥♡★←→":
            n = round(px * 0.92)
            a = shape(ch, n)
            adv, left, top = n + 1, 0, -round(px * 0.80)
        else:
            adv = f.getlength(ch) / SS
            W, H = (px * 2) * SS, (px * 2) * SS
            im = Image.new("L", (W, H), 0)
            ImageDraw.Draw(im).text((px // 2 * SS, px * 1.5 * SS), ch, font=f, fill=255, anchor="ls")
            a = np.asarray(im.resize((px * 2, px * 2), Image.BOX))
            left, top = -(px // 2), -(px * 3 // 2) if px % 2 == 0 else -(px * 3 / 2)
            if px % 2:                    # baseline on a whole pixel
                im = Image.new("L", (W, H), 0)
                ImageDraw.Draw(im).text((px // 2 * SS, (px * 3 // 2) * SS), ch, font=f, fill=255, anchor="ls")
                a = np.asarray(im.resize((px * 2, px * 2), Image.BOX))
                top = -(px * 3 // 2)
        ys, xs = np.nonzero(a > 2)
        if len(xs):
            x0, x1, y0, y1 = xs.min(), xs.max() + 1, ys.min(), ys.max() + 1
            a = a[y0:y1, x0:x1]
            off = len(book.data)
            book.data += a.tobytes()
            glyph_rows.append((off, ord(ch), round(adv * 64), left + x0, top + y0, x1 - x0, y1 - y0))
        else:
            glyph_rows.append((0, ord(ch), round(adv * 64), 0, 0, 0, 0))
    font_rows.append((points, first, len(CHARSET)))

# ---- write ----
night = json.load(open(os.path.join(ART, "tomo-starrynight.dataset/tomo-starrynight.json")))
HEAD = 32
table = HEAD + len(book.rows) * 24
blob_at = table + len(glyph_rows) * 16
rows = b"".join(struct.pack("<IhhHHHHHHI", blob_at + r[0], *r[1:7], r[7], 0, 0) for r in book.rows)
gl = b"".join(struct.pack("<IIHhhBB", blob_at + g[0], *g[1:]) for g in glyph_rows)
body = rows + gl + bytes(book.data)
crc = zlib.crc32(body)
head = struct.pack("<4sIIIIIII", b"TART", 1, len(book.rows), len(glyph_rows), HEAD + len(body), crc, table, 0)
folder = os.path.join(ESP, "firmware", BOARDS[SCALE - 1])
os.makedirs(folder, exist_ok=True)
open(os.path.join(folder, "art.bin"), "wb").write(head + body)
with open(os.path.join(ESP, "core/art_ids.h"), "w") as f:
    f.write("// Written by tools/make_art.py. Don't edit.\n#pragma once\n#include <stdint.h>\n\n")
    f.write("enum ArtId : uint16_t {\n" + "".join(f"  {n},\n" for n in book.names) + "  A_COUNT\n};\n\n")
    f.write("constexpr uint32_t ART_CRC[] = {ART_CRCS_GO_HERE};  // by scale\n"
            f"constexpr int POSES_PER_CHARACTER = {len(POSES)};\n\n")
    f.write("struct InkBox { float x, y, w, h; };\ninline constexpr InkBox INK_BOXES[] = {\n")
    f.write("".join("  {%.6ff, %.6ff, %.6ff, %.6ff},\n" % i for i in inks) + "};\n\n")
    f.write("struct FontRow { uint8_t px; uint16_t first, count; };\ninline constexpr FontRow FONT_ROWS[] = {\n")
    f.write("".join("  {%d, %d, %d},\n" % r for r in font_rows) + "};\n\n")
    f.write("struct NightStar { float x, y, r; };  // on a %d-point square\ninline constexpr NightStar NIGHT_STARS[] = {\n" % night["size"])
    f.write("".join("  {%.2ff, %.2ff, %.2ff},\n" % (s["x"], s["y"], s["r"]) for s in night["stars"]) + "};\n")
print(BOARDS[SCALE - 1] + ":", len(book.rows), "pictures,", len(glyph_rows), "letters,", round((HEAD + len(body)) / 1e6, 2), "MB, crc", f"{crc:08x}")
