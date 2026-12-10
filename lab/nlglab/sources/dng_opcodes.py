"""DNG opcodes of the raw stage (04 §3, DNG 1.4 §6) – reference for `engine/src/develop/opcodes.*`.

Supported are the opcodes that Android (DngCreator) and common converters write:

- **OpcodeList1** (on the stored raw image, before ActiveArea and linearization):
  FixBadPixelsConstant (4) and FixBadPixelsList (5). A defective pixel gets the mean of its non-defective
  neighbors of the same color at distance 2 (left, right, up, down); without such neighbors it stays.
- **OpcodeList2/3** GainMap (9): map with MapPointsV × MapPointsH points in relative coordinates of the image
  (row / height, column / width of the ActiveArea; origin and spacing from the opcode), bilinear, clamped outside.
  The gains are applied after demosaicing per color: per Bayer position the product of the maps that cover this
  position (Top/Left/RowPitch/ColPitch), per color the mean of its positions. This way blown-out
  highlights are detected on the unamplified raw value; for smooth maps (lens shading) this is equivalent.
- **OpcodeList3** WarpRectilinear (1): distortion and lateral chromatic aberration per DNG 1.4. For each output pixel
  (center x + ½, y + ½) with Δ = (pixel − center) / m, m = largest distance from the center to the image corners:
  r² = Δx² + Δy², f = kr0 + kr1 r² + kr2 r⁴ + kr3 r⁶,
  source = center + m · (f Δx + 2 kt0 Δx Δy + kt1 (r² + 2 Δx²), f Δy + kt0 (r² + 2 Δy²) + 2 kt1 Δx Δy),
  read with a 4 × 4 Catmull-Rom kernel, edge clamped. One coefficient plane applies to all colors, otherwise one per
  color.

Unknown opcodes are skipped and noted as a hint. All numbers in the opcode are big endian.
"""

from __future__ import annotations

import struct
from dataclasses import dataclass, field

import numpy as np

FIX_BAD_PIXELS_CONSTANT = 4
FIX_BAD_PIXELS_LIST = 5
GAIN_MAP = 9
WARP_RECTILINEAR = 1
NAMES = {1: "WarpRectilinear", 2: "WarpFisheye", 3: "FixVignetteRadial", 4: "FixBadPixelsConstant",
         5: "FixBadPixelsList", 6: "TrimBounds", 7: "MapTable", 8: "MapPolynomial", 9: "GainMap",
         10: "DeltaPerRow", 11: "DeltaPerColumn", 12: "ScalePerRow", 13: "ScalePerColumn"}


@dataclass
class Opcode:
    id: int
    flags: int
    params: bytes


@dataclass
class GainMap:
    top: int
    left: int
    bottom: int
    right: int
    plane: int
    planes: int
    row_pitch: int
    col_pitch: int
    origin: tuple[float, float]  # v, h (relative)
    spacing: tuple[float, float]
    gains: np.ndarray  # (V, H, map_planes)


@dataclass
class Warp:
    coeffs: np.ndarray  # (planes, 6): kr0 … kr3, kt0, kt1
    center: tuple[float, float]  # x, y relative


@dataclass
class Opcodes:
    lists: dict[int, list[Opcode]] = field(default_factory=dict)  # 1, 2, 3
    notes: list[str] = field(default_factory=list)


def parse_list(data: bytes) -> list[Opcode]:
    if len(data) < 4:
        return []
    (count,) = struct.unpack_from(">I", data, 0)
    pos, out = 4, []
    for _ in range(count):
        if pos + 16 > len(data):
            raise ValueError("Opcode list corrupt.")
        oid, _version, flags, n = struct.unpack_from(">IIII", data, pos)
        pos += 16
        if pos + n > len(data):
            raise ValueError("Opcode list corrupt.")
        out.append(Opcode(oid, flags, bytes(data[pos : pos + n])))
        pos += n
    return out


def gain_map(op: Opcode) -> GainMap:
    p = op.params
    top, left, bottom, right, plane, planes, rp, cp, nv, nh = struct.unpack_from(">10I", p, 0)
    sv, sh, ov, oh = struct.unpack_from(">4d", p, 40)
    (mp,) = struct.unpack_from(">I", p, 72)
    gains = np.frombuffer(p, dtype=">f4", count=nv * nh * mp, offset=76).astype(np.float64).reshape(nv, nh, mp)
    return GainMap(top, left, bottom, right, plane, planes, max(1, rp), max(1, cp), (ov, oh), (sv, sh), gains)


def warp(op: Opcode) -> Warp:
    (n,) = struct.unpack_from(">I", op.params, 0)
    vals = struct.unpack_from(">" + "d" * (6 * n + 2), op.params, 4)
    return Warp(np.asarray(vals[: 6 * n]).reshape(n, 6), (vals[6 * n], vals[6 * n + 1]))


# --- Applying ------------------------------------------------------------------------------------------------------


def fix_bad_pixels(img: np.ndarray, ops: list[Opcode], notes: list[str]) -> np.ndarray:
    """OpcodeList1 on the stored raw image (raw values)."""
    bad = np.zeros(img.shape, dtype=bool)
    for op in ops:
        if op.id == FIX_BAD_PIXELS_CONSTANT:
            const, _phase = struct.unpack_from(">II", op.params, 0)
            bad |= img == const
        elif op.id == FIX_BAD_PIXELS_LIST:
            _phase, npts, nrects = struct.unpack_from(">III", op.params, 0)
            vals = struct.unpack_from(">" + "I" * (2 * npts + 4 * nrects), op.params, 12)
            for k in range(npts):
                r, c = vals[2 * k], vals[2 * k + 1]
                if r < img.shape[0] and c < img.shape[1]:
                    bad[r, c] = True
            for k in range(nrects):
                t, l, b, r = vals[2 * npts + 4 * k : 2 * npts + 4 * k + 4]
                bad[t:b, l:r] = True
        else:
            notes.append(f"Opcode {NAMES.get(op.id, op.id)} in list 1 skipped.")
    if not bad.any():
        return img
    h, w = img.shape
    out = img.copy()
    for r, c in zip(*np.nonzero(bad)):
        s, n = 0.0, 0
        for dr, dc in ((-2, 0), (2, 0), (0, -2), (0, 2)):
            rr, cc = r + dr, c + dc
            if 0 <= rr < h and 0 <= cc < w and not bad[rr, cc]:
                s += img[rr, cc]
                n += 1
        if n:
            out[r, c] = s / n
    return out


def _map_value(gm: GainMap, rel_v: np.ndarray, rel_h: np.ndarray, plane: int) -> np.ndarray:
    nv, nh, mp = gm.gains.shape
    g = gm.gains[..., min(plane, mp - 1)]
    fv = np.clip((rel_v - gm.origin[0]) / gm.spacing[0] if gm.spacing[0] else 0.0 * rel_v, 0.0, nv - 1)
    fh = np.clip((rel_h - gm.origin[1]) / gm.spacing[1] if gm.spacing[1] else 0.0 * rel_h, 0.0, nh - 1)
    v0 = np.minimum(np.floor(fv).astype(int), max(nv - 2, 0))
    h0 = np.minimum(np.floor(fh).astype(int), max(nh - 2, 0))
    v1, h1 = np.minimum(v0 + 1, nv - 1), np.minimum(h0 + 1, nh - 1)
    tv, th = fv - v0, fh - h0
    return ((g[v0, h0] * (1 - th) + g[v0, h1] * th) * (1 - tv) +
            (g[v1, h0] * (1 - th) + g[v1, h1] * th) * tv)


def _covers(pitch: int, start: int, pos: int) -> bool:
    return pitch == 1 or (pitch % 2 == 0 and (pos - start) % 2 == 0) or (pitch % 2 == 1)


def apply_gain_maps_cfa(rgb: np.ndarray, pattern: np.ndarray, ops: list[Opcode], notes: list[str]) -> None:
    """GainMaps of list 2 (raw image, one plane) after demosaicing per color (in place)."""
    maps = [gain_map(op) for op in ops if op.id == GAIN_MAP]
    for op in ops:
        if op.id != GAIN_MAP:
            notes.append(f"Opcode {NAMES.get(op.id, op.id)} in list 2 skipped.")
    if not maps:
        return
    h, w, _ = rgb.shape
    yy, xx = np.mgrid[0:h, 0:w]
    rel_v, rel_h = yy / h, xx / w
    pos_gain = {}
    for py in range(2):
        for px in range(2):
            g = np.ones((h, w))
            for gm in maps:
                if _covers(gm.row_pitch, gm.top, py) and _covers(gm.col_pitch, gm.left, px):
                    # Check the region at the Bayer site of this position in the 2×2 block, not at the pixel itself
                    ys, xs = (yy & ~1) + py, (xx & ~1) + px
                    inside = (ys >= gm.top) & (ys < gm.bottom) & (xs >= gm.left) & (xs < gm.right)
                    g = np.where(inside, g * _map_value(gm, rel_v, rel_h, 0), g)
            pos_gain[(py, px)] = g
    for c in range(3):
        sites = [k for k in pos_gain if pattern[k] == c]
        rgb[..., c] *= sum(pos_gain[k] for k in sites) / len(sites)


def apply_list3(rgb: np.ndarray, ops: list[Opcode], notes: list[str]) -> np.ndarray:
    """List 3 on the demosaicked image (ActiveArea): GainMap per plane, WarpRectilinear."""
    h, w, _ = rgb.shape
    for op in ops:
        if op.id == GAIN_MAP:
            gm = gain_map(op)
            yy, xx = np.mgrid[0:h, 0:w]
            inside = ((yy >= gm.top) & (yy < gm.bottom) & (xx >= gm.left) & (xx < gm.right) &
                      ((yy - gm.top) % gm.row_pitch == 0) & ((xx - gm.left) % gm.col_pitch == 0))
            for i in range(gm.planes):
                c = gm.plane + i
                if c < 3:
                    rgb[..., c] = np.where(inside, rgb[..., c] * _map_value(gm, yy / h, xx / w, i), rgb[..., c])
        elif op.id == WARP_RECTILINEAR:
            rgb = apply_warp(rgb, warp(op))
        else:
            notes.append(f"Opcode {NAMES.get(op.id, op.id)} in list 3 skipped.")
    return rgb


def apply_warp(rgb: np.ndarray, wp: Warp) -> np.ndarray:
    h, w, _ = rgb.shape
    cx, cy = wp.center[0] * w, wp.center[1] * h
    m = max(np.hypot(cx - x, cy - y) for x, y in ((0, 0), (w, 0), (0, h), (w, h)))
    yy, xx = np.mgrid[0:h, 0:w]
    dx, dy = (xx + 0.5 - cx) / m, (yy + 0.5 - cy) / m
    r2 = dx * dx + dy * dy
    out = np.empty_like(rgb)
    for c in range(3):
        kr0, kr1, kr2, kr3, kt0, kt1 = wp.coeffs[min(c, len(wp.coeffs) - 1)]
        f = kr0 + r2 * (kr1 + r2 * (kr2 + r2 * kr3))
        sx = cx + m * (f * dx + 2 * kt0 * dx * dy + kt1 * (r2 + 2 * dx * dx)) - 0.5
        sy = cy + m * (f * dy + kt0 * (r2 + 2 * dy * dy) + 2 * kt1 * dx * dy) - 0.5
        out[..., c] = catmull_rom(rgb[..., c], sx, sy)
    return out


def _cr_weights(t: np.ndarray) -> list[np.ndarray]:
    t2, t3 = t * t, t * t * t
    return [0.5 * (-t3 + 2.0 * t2 - t), 0.5 * (3.0 * t3 - 5.0 * t2 + 2.0), 0.5 * (-3.0 * t3 + 4.0 * t2 + t),
            0.5 * (t3 - t2)]


def catmull_rom(img: np.ndarray, sx: np.ndarray, sy: np.ndarray) -> np.ndarray:
    """4 × 4 Catmull-Rom at (sx, sy) like apply_warp in opcodes.cpp (docs/49 RAW-06): position clamped to the image as
    in bilinear, taps x0 − 1 … x0 + 2 clamped to the edge, negative lobes kept."""
    h, w = img.shape
    sx = np.clip(sx, 0.0, w - 1.0)
    sy = np.clip(sy, 0.0, h - 1.0)
    x0 = np.minimum(np.floor(sx).astype(int), w - 2)
    y0 = np.minimum(np.floor(sy).astype(int), h - 2)
    wx, wy = _cr_weights(sx - x0), _cr_weights(sy - y0)
    out = np.zeros(sx.shape)
    for j in range(4):
        yj = np.clip(y0 - 1 + j, 0, h - 1)
        row = np.zeros(sx.shape)
        for i in range(4):
            row += wx[i] * img[yj, np.clip(x0 - 1 + i, 0, w - 1)]
        out += wy[j] * row
    return out


def bilinear(img: np.ndarray, sx: np.ndarray, sy: np.ndarray) -> np.ndarray:
    h, w = img.shape
    sx = np.clip(sx, 0.0, w - 1.0)
    sy = np.clip(sy, 0.0, h - 1.0)
    x0 = np.minimum(np.floor(sx).astype(int), w - 2)
    y0 = np.minimum(np.floor(sy).astype(int), h - 2)
    tx, ty = sx - x0, sy - y0
    return ((img[y0, x0] * (1 - tx) + img[y0, x0 + 1] * tx) * (1 - ty) +
            (img[y0 + 1, x0] * (1 - tx) + img[y0 + 1, x0 + 1] * tx) * ty)


# --- Writing (test images) -----------------------------------------------------------------------------------------


def build_list(ops: list[tuple[int, bytes]], flags: int = 0) -> bytes:
    out = struct.pack(">I", len(ops))
    for oid, params in ops:
        out += struct.pack(">IIII", oid, 0x01030000, flags, len(params)) + params
    return out


def gain_map_params(gains: np.ndarray, *, top=0, left=0, bottom, right, row_pitch=1, col_pitch=1, plane=0, planes=1,
                    origin=(0.0, 0.0), spacing=None) -> bytes:
    g = np.asarray(gains, dtype=float)
    if g.ndim == 2:
        g = g[..., None]
    nv, nh, mp = g.shape
    if spacing is None:
        spacing = (1.0 / max(nv - 1, 1), 1.0 / max(nh - 1, 1))
    return (struct.pack(">10I", top, left, bottom, right, plane, planes, row_pitch, col_pitch, nv, nh) +
            struct.pack(">4d", spacing[0], spacing[1], origin[0], origin[1]) + struct.pack(">I", mp) +
            g.astype(">f4").tobytes())


def warp_params(coeffs, center=(0.5, 0.5)) -> bytes:
    c = np.asarray(coeffs, dtype=float).reshape(-1, 6)
    return struct.pack(">I", len(c)) + struct.pack(">" + "d" * (6 * len(c) + 2), *c.ravel(), center[0], center[1])


def bad_pixels_params(points, rects=(), phase=0) -> bytes:
    vals = [v for p in points for v in p] + [v for r in rects for v in r]
    return struct.pack(">III", phase, len(points), len(rects)) + struct.pack(">" + "I" * len(vals), *vals)
