#!/usr/bin/env python3
"""冠军录像机 launcher icon generator (v2).

Single source of truth for the icon geometry. Produces:
  res/drawable/ic_launcher_background.xml   adaptive background layer
  res/drawable/ic_launcher_foreground.xml   adaptive foreground layer
  res/drawable/ic_launcher_monochrome.xml   themed icon (API 33+)
  res/mipmap-anydpi-v26/ic_launcher.xml / ic_launcher_round.xml
  res/mipmap-{mdpi..xxxhdpi}/ic_launcher.png / ic_launcher_round.png
  build/icon-preview/preview.png            review sheet

Design v2 (user request, 2026-11-28): "相机造型 + 压扁冠军小字"
  - deep blue diagonal gradient disc  (kept from v1 for brand continuity)
  - champagne-gold camera body: viewfinder hump, red shutter button,
    dark flash window, concentric lens with a golden ring
  - "冠军" below the camera, rendered as small horizontally-stretched /
    vertically-flattened glyphs, inside the 66dp adaptive-icon safe zone

Chinese glyph outlines are extracted at runtime from a local TrueType font
with a tiny built-in sfnt/cmap/glyf reader (stdlib only, no third-party font
library). Coordinates are transformed into the 108dp viewport at generation
time, so the shipped VectorDrawables are fully self-contained.
"""
from __future__ import annotations

import struct
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "app" / "src" / "main" / "res"
PREVIEW = ROOT / "build" / "icon-preview"

# ---------- viewport ----------
C = 54.0
S = 8                      # supersample factor for raster output
W = int(108 * S)
K = 0.5522847498307936    # cubic bezier circle approximation

# ---------- palette ----------
BG_TL = (0x1B, 0x31, 0x66)
BG_MID = (0x16, 0x26, 0x5A)
BG_BR = (0x0A, 0x14, 0x32)
GLOW = (0x33, 0x55, 0xB0)

GOLD_LIGHT = "#FFE7B0"
GOLD_MID = "#EFC46E"
GOLD_DARK = "#C88F38"
GOLD_RING = "#FFE7B0"
TEXT_COLOR = "#FFE9B8"
DEEP = "#0A1432"
NAVY = "#16265A"
LENS_CORE = "#1B3268"
REC = "#E32433"
LENS_IN = (0x2A, 0x47, 0x8C)
LENS_OUT = (0x0A, 0x13, 0x30)

# ---------- camera geometry (108dp viewport) ----------
BODY = (30.0, 35.0, 78.0, 67.0, 5.0)       # x0,y0,x1,y1,corner radius
HUMP = (38.0, 30.0, 52.0, 35.0, 2.0)       # viewfinder hump
SHUTTER = (67.0, 31.0, 73.0, 35.0, 1.5)    # red shutter button
FLASH = (34.0, 39.0, 40.0, 43.0, 1.0)      # dark flash window
LENS_CX, LENS_CY = 54.0, 51.0

# ---------- squashed caption "冠军" ----------
FONT_CANDIDATES = (
    "/Library/Fonts/Arial Unicode.ttf",          # simple (non-composite) Han glyphs
    "/System/Library/Fonts/Hiragino Sans GB.ttc",
    "/System/Library/Fonts/Supplemental/Songti.ttc",
)
CAPTION = "冠军"
CAP_EM = 16.0          # nominal em size in viewport units
CAP_STRETCH = 1.15      # horizontal stretch
CAP_FLATTEN = 0.62      # vertical flatten  -> "压扁"
CAP_GAP = 1.5           # extra tracking between the two glyphs
CAP_BASELINE = 78.5     # screen-space baseline
CAP_X0 = C - (len(CAPTION) * CAP_EM * CAP_STRETCH +
              (len(CAPTION) - 1) * CAP_GAP) / 2.0
CAP_STROKE = 0.45       # same-colour outline: thickens flattened strokes w/o merging them

VD_HEADER = (
    '<?xml version="1.0" encoding="utf-8"?>\n'
    '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
    '    xmlns:aapt="http://schemas.android.com/aapt"\n'
    '    android:width="108dp" android:height="108dp"\n'
    '    android:viewportWidth="108" android:viewportHeight="108">\n'
)
VD_FOOT = "</vector>\n"


# --------------------------------------------------------------------------
# path helpers
# --------------------------------------------------------------------------
def num(v: float) -> str:
    s = f"{v:.2f}".rstrip("0").rstrip(".")
    return "0" if s in ("", "-0") else s


def pt(p: tuple[float, float]) -> str:
    return f"{num(p[0])},{num(p[1])}"


def circle_path(cx: float, cy: float, r: float) -> str:
    kr = K * r
    return (
        f"M{cx:.2f},{cy - r:.2f} "
        f"C{cx + kr:.2f},{cy - r:.2f} {cx + r:.2f},{cy - kr:.2f} {cx + r:.2f},{cy:.2f} "
        f"C{cx + r:.2f},{cy + kr:.2f} {cx + kr:.2f},{cy + r:.2f} {cx:.2f},{cy + r:.2f} "
        f"C{cx - kr:.2f},{cy + r:.2f} {cx - r:.2f},{cy + kr:.2f} {cx - r:.2f},{cy:.2f} "
        f"C{cx - r:.2f},{cy - kr:.2f} {cx - kr:.2f},{cy - r:.2f} {cx:.2f},{cy - r:.2f} Z"
    )


def rounded_rect_path(box: tuple[float, float, float, float, float]) -> str:
    x0, y0, x1, y1, r = box
    return (
        f"M{num(x0 + r)},{num(y0)} L{num(x1 - r)},{num(y0)} "
        f"Q{num(x1)},{num(y0)} {num(x1)},{num(y0 + r)} L{num(x1)},{num(y1 - r)} "
        f"Q{num(x1)},{num(y1)} {num(x1 - r)},{num(y1)} L{num(x0 + r)},{num(y1)} "
        f"Q{num(x0)},{num(y1)} {num(x0)},{num(y1 - r)} L{num(x0)},{num(y0 + r)} "
        f"Q{num(x0)},{num(y0)} {num(x0 + r)},{num(y0)} Z"
    )


# --------------------------------------------------------------------------
# minimal TrueType reader: cmap(format 4) + simple glyf contours
# --------------------------------------------------------------------------
def _u16(d: bytes, p: int) -> int:
    return struct.unpack_from(">H", d, p)[0]


def _i16(d: bytes, p: int) -> int:
    return struct.unpack_from(">h", d, p)[0]


def _u32(d: bytes, p: int) -> int:
    return struct.unpack_from(">I", d, p)[0]


def _sfnt_tables(d: bytes) -> dict[str, tuple[int, int]]:
    n = _u16(d, 4)
    out: dict[str, tuple[int, int]] = {}
    for i in range(n):
        p = 12 + i * 16
        tag = d[p:p + 4].decode("latin1")
        out[tag] = (_u32(d, p + 8), _u32(d, p + 12))
    return out


def _cmap4_glyph(d: bytes, sub: int, cp: int) -> int | None:
    seg_x2 = _u16(d, sub + 6)
    end_p = sub + 14
    start_p = end_p + seg_x2 + 2          # +2 = reservedPad
    delta_p = start_p + seg_x2
    range_p = delta_p + seg_x2
    for i in range(seg_x2 // 2):
        if cp <= _u16(d, end_p + i * 2):
            s = _u16(d, start_p + i * 2)
            if cp < s:
                return None
            delta = _i16(d, delta_p + i * 2)
            ro = _u16(d, range_p + i * 2)
            if ro == 0:
                return (cp + delta) & 0xFFFF
            g = _u16(d, range_p + i * 2 + ro + 2 * (cp - s))
            return (g + delta) & 0xFFFF if g else None
    return None


def _glyph_contours(d: bytes, tbl, gid: int, loc_fmt: int
                    ) -> list[tuple[list[tuple[float, float]], list[bool]]]:
    loca, glyf = tbl["loca"][0], tbl["glyf"][0]
    if loc_fmt == 0:
        a, b = _u16(d, loca + gid * 2) * 2, _u16(d, loca + (gid + 1) * 2) * 2
    else:
        a, b = _u32(d, loca + gid * 4), _u32(d, loca + (gid + 1) * 4)
    if b <= a:
        return []
    p = glyf + a
    nc = _i16(d, p)
    if nc < 0:
        raise ValueError("composite glyph not supported by this generator")
    p += 2 + 8                                   # numberOfContours + bbox
    ends = [_u16(d, p + i * 2) for i in range(nc)]
    p += nc * 2
    instr = _u16(d, p)
    p += 2 + instr
    npts = ends[-1] + 1

    flags: list[int] = []
    while len(flags) < npts:
        f = d[p]
        p += 1
        flags.append(f)
        if f & 0x08:                              # REPEAT_FLAG
            cnt = d[p]
            p += 1
            flags.extend([f] * cnt)
    flags = flags[:npts]

    xs: list[int] = []
    x = 0
    for f in flags:
        if f & 0x02:
            v = d[p]
            p += 1
            x += v if (f & 0x10) else -v
        elif not (f & 0x10):
            x += _i16(d, p)
            p += 2
        xs.append(x)
    ys: list[int] = []
    y = 0
    for f in flags:
        if f & 0x04:
            v = d[p]
            p += 1
            y += v if (f & 0x20) else -v
        elif not (f & 0x20):
            y += _i16(d, p)
            p += 2
        ys.append(y)

    out = []
    lo = 0
    for e in ends:
        idxs = range(lo, e + 1)
        out.append(([(float(xs[i]), float(ys[i])) for i in idxs],
                    [bool(flags[i] & 0x01) for i in idxs]))
        lo = e + 1
    return out


def _mid(a, b):
    return ((a[0] + b[0]) / 2.0, (a[1] + b[1]) / 2.0)


def _contour_cmds(points, on, tf) -> list[str]:
    if not points:
        return []
    if not on[0]:
        if on[-1]:
            start = points[-1]
            seq = [(p, o) for p, o in zip(points[:-1], on[:-1])]
        else:
            start = _mid(points[-1], points[0])
            seq = [(p, o) for p, o in zip(points, on)]
    else:
        start = points[0]
        seq = [(p, o) for p, o in zip(points[1:], on[1:])]
    seq.append((start, True))                     # close back onto an on-curve point

    cmds = ["M" + pt(tf(start))]
    pending = None
    for p, is_on in seq:
        if is_on:
            if pending is None:
                cmds.append("L" + pt(tf(p)))
            else:
                cmds.append("Q" + pt(tf(pending)) + " " + pt(tf(p)))
                pending = None
        else:
            if pending is not None:
                m = _mid(pending, p)
                cmds.append("Q" + pt(tf(pending)) + " " + pt(tf(m)))
            pending = p
    if pending is not None:
        cmds.append("Q" + pt(tf(pending)) + " " + pt(tf(start)))
    cmds.append("Z")
    return cmds


def caption_pathdata() -> str:
    """Return the squashed 冠军 outline as Android VectorDrawable pathData."""
    path = next((p for p in FONT_CANDIDATES if Path(p).exists()), None)
    if path is None:
        raise FileNotFoundError("no CJK TrueType font found: " + ", ".join(FONT_CANDIDATES))
    d = Path(path).read_bytes()
    if d[:4] == b"ttcf":
        raise ValueError("TTC collections are not supported; use a plain .ttf")
    tbl = _sfnt_tables(d)
    upem = _u16(d, tbl["head"][0] + 18)
    loc_fmt = _i16(d, tbl["head"][0] + 50)

    cmap = tbl["cmap"][0]
    nsub = _u16(d, cmap + 2)
    sub = None
    for i in range(nsub):
        pid, eid, off = struct.unpack_from(">HHI", d, cmap + 4 + i * 8)
        if pid == 3 and eid == 1 and _u16(d, cmap + off) == 4:
            sub = cmap + off
            break
    if sub is None:
        raise ValueError("no cmap format 4 (3,1) subtable")

    sx = CAP_EM / upem * CAP_STRETCH
    sy = CAP_EM / upem * CAP_FLATTEN
    cmds: list[str] = []
    for i, ch in enumerate(CAPTION):
        gid = _cmap4_glyph(d, sub, ord(ch))
        if gid is None:
            raise ValueError(f"font has no glyph for {ch!r}")
        dx = CAP_X0 + i * (CAP_EM * CAP_STRETCH + CAP_GAP)

        def tf(p, _dx=dx):
            return (_dx + p[0] * sx, CAP_BASELINE - p[1] * sy)

        for points, on in _glyph_contours(d, tbl, gid, loc_fmt):
            cmds.extend(_contour_cmds(points, on, tf))
    return " ".join(cmds)


# --------------------------------------------------------------------------
# VectorDrawable layers
# --------------------------------------------------------------------------
def write_background() -> None:
    lines = [VD_HEADER]
    lines.append('    <path android:pathData="M0,0h108v108h-108z">')
    lines.append('        <aapt:attr name="android:fillColor">')
    lines.append('            <gradient android:type="linear"')
    lines.append('                android:startX="0" android:startY="0"')
    lines.append('                android:endX="108" android:endY="108"')
    lines.append('                android:startColor="#1B3166" android:centerColor="#16265A"')
    lines.append('                android:endColor="#0A1432"/>')
    lines.append('        </aapt:attr>')
    lines.append('    </path>')
    lines.append('    <path android:pathData="M0,0h108v108h-108z">')
    lines.append('        <aapt:attr name="android:fillColor">')
    lines.append('            <gradient android:type="radial"')
    lines.append('                android:centerX="54" android:centerY="50"')
    lines.append('                android:gradientRadius="62"')
    lines.append('                android:startColor="#4A3355B0" android:endColor="#003355B0"/>')
    lines.append('        </aapt:attr>')
    lines.append('    </path>')
    lines.append(VD_FOOT)
    (RES / "drawable" / "ic_launcher_background.xml").write_text("\n".join(lines), encoding="utf-8")


def write_foreground(glyphs: str) -> None:
    body = rounded_rect_path(BODY)
    hump = rounded_rect_path(HUMP)
    shutter = rounded_rect_path(SHUTTER)
    flash = rounded_rect_path(FLASH)
    lines = [VD_HEADER]
    # camera body: champagne gradient + dark outline
    lines.append(f'    <path android:pathData="{body}">')
    lines.append('        <aapt:attr name="android:fillColor">')
    lines.append('            <gradient android:type="linear"')
    lines.append('                android:startX="30" android:startY="35"')
    lines.append('                android:endX="78" android:endY="67"')
    lines.append(f'                android:startColor="{GOLD_LIGHT}" android:centerColor="{GOLD_MID}"')
    lines.append(f'                android:endColor="{GOLD_DARK}"/>')
    lines.append('        </aapt:attr>')
    lines.append('    </path>')
    lines.append(f'    <path android:pathData="{body}" android:fillColor="#00000000" '
                 f'android:strokeColor="{DEEP}" android:strokeWidth="1"/>')
    # viewfinder hump
    lines.append(f'    <path android:pathData="{hump}" android:fillColor="{GOLD_MID}" '
                 f'android:strokeColor="{DEEP}" android:strokeWidth="0.8"/>')
    # shutter button (red = REC cue)
    lines.append(f'    <path android:pathData="{shutter}" android:fillColor="{REC}" '
                 f'android:strokeColor="{DEEP}" android:strokeWidth="0.6"/>')
    # flash window
    lines.append(f'    <path android:pathData="{flash}" android:fillColor="{NAVY}"/>')
    # lens: gold outer ring, navy barrel, glass, core, highlight
    lines.append(f'    <path android:pathData="{circle_path(LENS_CX, LENS_CY, 12.5)}" '
                 f'android:fillColor="{GOLD_DARK}"/>')
    lines.append(f'    <path android:pathData="{circle_path(LENS_CX, LENS_CY, 10.5)}" '
                 f'android:fillColor="#101C46"/>')
    lines.append(f'    <path android:pathData="{circle_path(LENS_CX, LENS_CY, 8.5)}">')
    lines.append('        <aapt:attr name="android:fillColor">')
    lines.append('            <gradient android:type="radial"')
    lines.append('                android:centerX="51" android:centerY="48"')
    lines.append('                android:gradientRadius="12"')
    lines.append('                android:startColor="#2A478C" android:endColor="#0A1330"/>')
    lines.append('        </aapt:attr>')
    lines.append('    </path>')
    lines.append(f'    <path android:pathData="{circle_path(LENS_CX, LENS_CY, 8.5)}" '
                 f'android:fillColor="#00000000" android:strokeColor="{GOLD_RING}" '
                 f'android:strokeWidth="0.9"/>')
    lines.append(f'    <path android:pathData="{circle_path(LENS_CX, LENS_CY, 4.5)}" '
                 f'android:fillColor="{LENS_CORE}"/>')
    lines.append(f'    <path android:pathData="{circle_path(51, 48, 1.8)}" '
                 f'android:fillColor="#4DFFFFFF"/>')
    # squashed caption (same-colour stroke thickens the flattened strokes)
    lines.append(
        f'    <path android:pathData="{glyphs}" android:fillColor="{TEXT_COLOR}" '
        f'android:strokeColor="{TEXT_COLOR}" android:strokeWidth="{CAP_STROKE}" '
        'android:strokeLineJoin="round" android:strokeLineCap="round"/>'
    )
    lines.append(VD_FOOT)
    (RES / "drawable" / "ic_launcher_foreground.xml").write_text("\n".join(lines), encoding="utf-8")


def write_monochrome(glyphs: str) -> None:
    lines = [VD_HEADER.replace('    xmlns:aapt="http://schemas.android.com/aapt"\n', "")]
    lines.append(f'    <path android:pathData="{rounded_rect_path(BODY)}" '
                 'android:fillColor="#00000000" android:strokeColor="#FFFFFFFF" '
                 'android:strokeWidth="2"/>')
    lines.append(f'    <path android:pathData="{rounded_rect_path(HUMP)}" '
                 'android:fillColor="#FFFFFFFF"/>')
    lines.append(f'    <path android:pathData="{rounded_rect_path(SHUTTER)}" '
                 'android:fillColor="#FFFFFFFF"/>')
    lines.append(f'    <path android:pathData="{rounded_rect_path(FLASH)}" '
                 'android:fillColor="#66FFFFFF"/>')
    lines.append(f'    <path android:pathData="{circle_path(LENS_CX, LENS_CY, 12.5)}" '
                 'android:fillColor="#00000000" android:strokeColor="#FFFFFFFF" '
                 'android:strokeWidth="2"/>')
    lines.append(f'    <path android:pathData="{circle_path(LENS_CX, LENS_CY, 7)}" '
                 'android:fillColor="#FFFFFFFF"/>')
    lines.append(
        f'    <path android:pathData="{glyphs}" android:fillColor="#FFFFFFFF" '
        f'android:strokeColor="#FFFFFFFF" android:strokeWidth="{CAP_STROKE}" '
        'android:strokeLineJoin="round" android:strokeLineCap="round"/>'
    )
    lines.append(VD_FOOT)
    (RES / "drawable" / "ic_launcher_monochrome.xml").write_text("\n".join(lines), encoding="utf-8")


ADAPTIVE = (
    '<?xml version="1.0" encoding="utf-8"?>\n'
    '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
    '    <background android:drawable="@drawable/ic_launcher_background"/>\n'
    '    <foreground android:drawable="@drawable/ic_launcher_foreground"/>\n'
    '    <monochrome android:drawable="@drawable/ic_launcher_monochrome"/>\n'
    "</adaptive-icon>\n"
)


# --------------------------------------------------------------------------
# raster layers (Pillow + numpy)
# --------------------------------------------------------------------------
def bbox(cx: float, cy: float, r: float) -> list[float]:
    return [(cx - r) * S, (cy - r) * S, (cx + r) * S, (cy + r) * S]


def background_image() -> Image.Image:
    yy, xx = np.mgrid[0:W, 0:W]
    t = (xx + yy) / (2.0 * (W - 1))
    a, b, c = np.array(BG_TL, float), np.array(BG_MID, float), np.array(BG_BR, float)
    t3 = t[..., None]
    col = np.where(t3 <= 0.5, a + (b - a) * (t3 * 2.0), b + (c - b) * ((t3 - 0.5) * 2.0))
    d = np.sqrt((xx - C * S) ** 2 + (yy - 50 * S) ** 2)
    g = np.clip(1.0 - d / (70.0 * S), 0.0, 1.0) ** 2 * 0.40
    col = col + (np.array(GLOW, float) - col) * g[..., None]
    rgba = np.zeros((W, W, 4), np.uint8)
    rgba[..., :3] = np.clip(col, 0, 255).astype(np.uint8)
    rgba[..., 3] = 255
    return Image.fromarray(rgba, "RGBA")


def radial_disc(cx, cy, r, c0, c1, gcx=None, gcy=None, gr=None) -> Image.Image:
    yy, xx = np.mgrid[0:W, 0:W]
    gx = (gcx if gcx is not None else cx) * S
    gy = (gcy if gcy is not None else cy) * S
    grad_r = (gr if gr is not None else r) * S
    dist_g = np.sqrt((xx - gx) ** 2 + (yy - gy) ** 2)
    t = np.clip(dist_g / grad_r, 0.0, 1.0)
    col = np.array(c0, float) + (np.array(c1, float) - np.array(c0, float)) * t[..., None]
    dist_c = np.sqrt((xx - cx * S) ** 2 + (yy - cy * S) ** 2)
    alpha = np.clip((r * S - dist_c) / S + 0.5, 0.0, 1.0) * 255
    arr = np.zeros((W, W, 4), np.uint8)
    arr[..., :3] = np.clip(col, 0, 255).astype(np.uint8)
    arr[..., 3] = alpha.astype(np.uint8)
    return Image.fromarray(arr, "RGBA")


def rounded_mask(box) -> Image.Image:
    x0, y0, x1, y1, r = box
    m = Image.new("L", (W, W), 0)
    ImageDraw.Draw(m).rounded_rectangle(
        [x0 * S, y0 * S, x1 * S, y1 * S], radius=r * S, fill=255)
    return m


def gold_body(box) -> Image.Image:
    x0, y0, x1, y1, _r = box
    yy, xx = np.mgrid[0:W, 0:W]
    t = np.clip(((xx - x0 * S) + (yy - y0 * S)) /
                ((x1 - x0) * S + (y1 - y0) * S), 0.0, 1.0)
    a = np.array((0xFF, 0xE7, 0xB0), float)
    b = np.array((0xEF, 0xC4, 0x6E), float)
    c = np.array((0xC8, 0x8F, 0x38), float)
    t3 = t[..., None]
    col = np.where(t3 <= 0.5, a + (b - a) * (t3 * 2.0), b + (c - b) * ((t3 - 0.5) * 2.0))
    arr = np.zeros((W, W, 4), np.uint8)
    arr[..., :3] = np.clip(col, 0, 255).astype(np.uint8)
    arr[..., 3] = np.array(rounded_mask(box))
    return Image.fromarray(arr, "RGBA")


def hexrgb(h: str) -> tuple[int, int, int]:
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))  # type: ignore[return-value]


def caption_mask() -> Image.Image:
    """Rasterise 冠军 with the same stretch/flatten as the vector outlines."""
    font_path = next((p for p in FONT_CANDIDATES if p.endswith(".ttf") and Path(p).exists()),
                     FONT_CANDIDATES[0])
    fs = int(round(CAP_EM * S))
    font = ImageFont.truetype(font_path, fs)
    tmp = Image.new("L", (int(W * 0.8), int(W * 0.4)), 0)
    pad, base_px = 40, int(W * 0.4) - 60
    ImageDraw.Draw(tmp).text((pad, base_px), CAPTION, font=font, anchor="ls", fill=255)
    bb = tmp.getbbox()
    if bb is None:
        raise ValueError("caption rasterisation failed")
    crop = tmp.crop(bb)
    sq = crop.resize((max(1, round(crop.width * CAP_STRETCH)),
                      max(1, round(crop.height * CAP_FLATTEN))), Image.LANCZOS)
    # match the vector layer's same-colour stroke (CAP_STROKE viewport units)
    sq = sq.filter(ImageFilter.MaxFilter(max(3, int(round(CAP_STROKE * S)) | 1)))
    base_in_sq = (base_px - bb[1]) * CAP_FLATTEN
    out = Image.new("L", (W, W), 0)
    out.paste(sq, (round(CAP_X0 * S), round(CAP_BASELINE * S - base_in_sq)))
    return out


def foreground_image() -> Image.Image:
    fg = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    # body + outline
    fg = Image.alpha_composite(fg, gold_body(BODY))
    dr = ImageDraw.Draw(fg)
    x0, y0, x1, y1, r = BODY
    dr.rounded_rectangle([x0 * S, y0 * S, x1 * S, y1 * S], radius=r * S,
                         outline=hexrgb(DEEP), width=max(1, S))
    for box, fill, stroke in ((HUMP, GOLD_MID, DEEP),
                              (SHUTTER, REC, DEEP),
                              (FLASH, NAVY, None)):
        bx0, by0, bx1, by1, br = box
        dr.rounded_rectangle([bx0 * S, by0 * S, bx1 * S, by1 * S], radius=br * S,
                             fill=hexrgb(fill),
                             outline=hexrgb(stroke) if stroke else None,
                             width=max(1, round(0.8 * S)) if stroke else 1)
    # lens
    dr.ellipse(bbox(LENS_CX, LENS_CY, 12.5), fill=hexrgb(GOLD_DARK))
    dr.ellipse(bbox(LENS_CX, LENS_CY, 10.5), fill=(0x10, 0x1C, 0x46, 255))
    fg = Image.alpha_composite(fg, radial_disc(LENS_CX, LENS_CY, 8.5,
                                               LENS_IN, LENS_OUT, 51, 48, 12))
    dr = ImageDraw.Draw(fg)
    dr.ellipse(bbox(LENS_CX, LENS_CY, 8.5), outline=hexrgb(GOLD_RING),
               width=max(1, round(0.9 * S)))
    dr.ellipse(bbox(LENS_CX, LENS_CY, 4.5), fill=hexrgb(LENS_CORE))
    dr.ellipse(bbox(51, 48, 1.8), fill=(255, 255, 255, 77))
    # squashed caption
    mask = caption_mask()
    cap = Image.new("RGBA", (W, W), hexrgb(TEXT_COLOR) + (0,))
    cap.putalpha(mask)
    fg = Image.alpha_composite(fg, cap)
    return fg


def write_pngs(composite: Image.Image, round_icon: Image.Image) -> None:
    for name, size in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96),
                       ("xxhdpi", 144), ("xxxhdpi", 192)):
        out = RES / f"mipmap-{name}"
        out.mkdir(parents=True, exist_ok=True)
        composite.resize((size, size), Image.LANCZOS).save(out / "ic_launcher.png")
        round_icon.resize((size, size), Image.LANCZOS).save(out / "ic_launcher_round.png")


def write_preview(square: Image.Image, round_icon: Image.Image) -> Path:
    sheet = Image.new("RGB", (1100, 400), "#EFF1F4")
    dr = ImageDraw.Draw(sheet)
    a = square.resize((300, 300), Image.LANCZOS)
    b = round_icon.resize((300, 300), Image.LANCZOS)
    sheet.paste(a, (30, 50), a)
    sheet.paste(b, (360, 50), b)

    def load_font(size: int) -> ImageFont.ImageFont:
        for path in ("/System/Library/Fonts/Hiragino Sans GB.ttc",
                     "/System/Library/Fonts/Supplemental/Songti.ttc",
                     "/Library/Fonts/Arial Unicode.ttf"):
            try:
                return ImageFont.truetype(path, size)
            except OSError:
                continue
        return ImageFont.load_default()

    font_big = load_font(40)
    font_small = load_font(18)
    dr.text((690, 140), "冠军录像机", fill="#16203A", font=font_big)
    dr.text((692, 200), "深蓝底 · 香槟金相机 · 红色快门", fill="#5A6478", font=font_small)
    dr.text((692, 230), "下方压扁小字「冠军」· 方形 / 圆形预览", fill="#5A6478", font=font_small)
    path = PREVIEW / "preview.png"
    sheet.save(path)
    return path


def main() -> None:
    for sub in ("values", "drawable", "mipmap-anydpi-v26"):
        (RES / sub).mkdir(parents=True, exist_ok=True)
    PREVIEW.mkdir(parents=True, exist_ok=True)

    glyphs = caption_pathdata()
    write_background()
    write_foreground(glyphs)
    write_monochrome(glyphs)
    for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
        (RES / "mipmap-anydpi-v26" / name).write_text(ADAPTIVE, encoding="utf-8")

    bg = background_image()
    fg = foreground_image()
    composite = Image.alpha_composite(bg, fg)
    mask = Image.new("L", (W, W), 0)
    ImageDraw.Draw(mask).ellipse([0, 0, W - 1, W - 1], fill=255)
    round_icon = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    round_icon.paste(composite, (0, 0), mask)

    write_pngs(composite, round_icon)
    preview = write_preview(composite, round_icon)
    print("caption pathData chars:", len(glyphs))
    print("generated icon assets under", RES)
    print("preview:", preview)


if __name__ == "__main__":
    main()
