"""Own raw stage v1 (04 §3) – reference for the engine (`engine/src/develop/raw.*`).

Lab and engine read DNGs by the same rules, laid down here, so that development on the device can be checked against
the lab:

1. **Read DNG** (own TIFF reader): raw image = IFD with NewSubfileType 0 and PhotometricInterpretation CFA (32803)
   in IFD 0 or a SubIFD; otherwise LinearRaw (34892, three values per pixel, already demosaicked). Uncompressed
   with 16 bit, lossless JPEG (Compression 7, `ljpeg.py`) or lossy JPEG (Compression 34892,
   8 bit, `jpeg_baseline.py`, bit-identical to libjpeg), in strips or tiles (tiles cropped at the edge).
   Crop to ActiveArea; the CFA pattern applies from its top left corner. Before that OpcodeList1 (defective
   pixels, `dng_opcodes.py`) on the stored CFA raw image.
2. **Linearize:** stored value x → LinearizationTable[min(x, length − 1)] (if present), then
   v = (value − black) / (white − black), clamped to 0 … 1. Black per pattern position and value
   (BlackLevel with BlackLevelRepeatDim, for LinearRaw per channel, plus BlackLevelDeltaH/V per column/row), white
   per channel (WhiteLevel).
2a. **Hot pixels** (CFA only, `fix_hot_pixels`): single pixels clearly above all same-color and direct
   neighbors get the mean of the same-color neighbors (criteria there). The Pixel camera delivers no list of
   defective pixels (no OpcodeList1), and merging the series does not remove them because they sit at the same
   spot in every frame. After demosaicing and denoising they would become colored blotches. Without a noise model the step is skipped.
3. **Demosaicing** (CFA only) after Malvar, He and Cutler (2004), 5×5 kernels, edge mirrored (without duplicating edge pixels, so
   the pattern phase is preserved); result ≥ 0.
4. **Crop** to DefaultCropOrigin/-Size (relative to the ActiveArea, integer), after steps 5 and 5a.
5. **Highlight reconstruction:** a channel with value ≥ 0.995 counts as blown out. If all three are blown out →
   neutral color of the capture at level 1 / min(n) (AsShotNeutral / minimum), the upper end of the partly blown-out
   range, so the core of a light is not darker than its ring. Otherwise each blown-out channel k gets at least the
   white-balanced level of the brightest non-blown-out channel: c_k' = max(c_k, L · n_k), L = max_j c_j / n_j
   (n = AsShotNeutral). This keeps the color of bright areas and does not run hard to white; values above 1
   are allowed (scene light is HDR).
5b. **Denoising** (`denoise.py`, CFA only): noise model from NoiseProfile (otherwise estimated), variance stabilization,
   opponent colors, à-trous wavelets with soft threshold; after highlight reconstruction, before the gains. LinearRaw
   (usually stored lossy) is not denoised.
5a. **Opcodes** (`dng_opcodes.py`): GainMaps of OpcodeList2 per color (lens shading; for LinearRaw per plane like
   list 3), then OpcodeList3
   (GainMap per plane, WarpRectilinear for distortion and lateral chromatic aberration), on the whole ActiveArea.
6. **Color:** camera RGB → XYZ without white balance per the DNG specification (ColorMatrix, CameraCalibration,
   AnalogBalance, interpolation over 1/CCT); the color temperature of the neutral color as the nearest point of the
   Planck locus in uv (approximation of the curve after Krystek 1985, own search), 8 iterations, 2000 … 12000 K.
7. **Exposure meter:** Y limited to the 99.5 % quantile (linear interpolation like numpy), then center-weighted
   (Gauss, σ = 0.35 · image size), spot (central square, edge 0.2 · short side) or mean; scale = 0.18 / measured value.

Multi-frame merge lives in `merge.py`.
"""

from __future__ import annotations

import math
import struct
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np

from ..masks import smoothstep
from . import denoise as dn
from . import jpeg_baseline
from . import ljpeg
from . import dng_opcodes as ops

# EXIF LightSource → color temperature (like sources/dng.py)
LIGHT_SOURCE_CCT = {
    1: 5500, 2: 4200, 3: 2856, 4: 5500, 9: 5500, 10: 6500, 11: 7500, 12: 6430, 13: 5000,
    14: 4150, 15: 3450, 16: 2940, 17: 2856, 18: 4874, 19: 6774, 20: 5503, 21: 6504,
    22: 7504, 23: 5003, 24: 3200,
}
CLIP = 0.995


def planck_uv(t: float) -> tuple[float, float]:
    """Planck locus in the CIE 1960 uv plane, rational approximation after Krystek (1985), valid for about 1000 to 15000 K."""
    u = (0.860117757 + 1.54118254e-4 * t + 1.28641212e-7 * t * t) / (1.0 + 8.42420235e-4 * t + 7.08145163e-7 * t * t)
    v = (0.317398726 + 4.22806245e-5 * t + 4.20481691e-8 * t * t) / (1.0 - 2.89741816e-5 * t + 1.61456053e-7 * t * t)
    return u, v


def xy_to_cct(x: float, y: float) -> float:
    """Correlated color temperature: the point of the Planck locus nearest in the CIE 1960 uv plane
    (CIE definition). Own implementation: coarse search in steps of 5 mired, then golden section in the
    neighboring interval. Valid for 1000 to 15000 K like the approximation of the curve."""
    denom = 1.5 - x + 6.0 * y
    u, v = 2.0 * x / denom, 3.0 * y / denom

    def dist2(mired: float) -> float:
        pu, pv = planck_uv(1.0e6 / mired)
        return (u - pu) ** 2 + (v - pv) ** 2

    lo_m, hi_m = 1.0e6 / 15000.0, 1.0e6 / 1000.0
    best, best_d = lo_m, dist2(lo_m)
    m = lo_m
    while m < hi_m:
        m = min(m + 5.0, hi_m)
        d = dist2(m)
        if d < best_d:
            best, best_d = m, d
    a, b = max(lo_m, best - 5.0), min(hi_m, best + 5.0)
    g = (math.sqrt(5.0) - 1.0) / 2.0
    c, d = b - g * (b - a), a + g * (b - a)
    fc, fd = dist2(c), dist2(d)
    for _ in range(60):
        if fc < fd:
            b, d, fd = d, c, fc
            c = b - g * (b - a)
            fc = dist2(c)
        else:
            a, c, fc = c, d, fd
            d = a + g * (b - a)
            fd = dist2(d)
    return 1.0e6 / (0.5 * (a + b))


# --- TIFF/DNG lesen -----------------------------------------------------------------------------------------------

TYPE_SIZE = {1: 1, 2: 1, 3: 2, 4: 4, 5: 8, 6: 1, 7: 1, 8: 2, 9: 4, 10: 8, 11: 4, 12: 8, 13: 4}
TYPE_FMT = {1: "B", 2: "B", 3: "H", 4: "I", 6: "b", 7: "B", 8: "h", 9: "i", 11: "f", 12: "d", 13: "I"}


def _read_ifd(data: bytes, offset: int, bo: str) -> tuple[dict[int, list[float]], int]:
    (n,) = struct.unpack_from(bo + "H", data, offset)
    tags: dict[int, list[float]] = {}
    for k in range(n):
        tag, typ, count, raw = struct.unpack_from(bo + "HHI4s", data, offset + 2 + 12 * k)
        size = TYPE_SIZE.get(typ, 1) * count
        pos = offset + 2 + 12 * k + 8 if size <= 4 else struct.unpack(bo + "I", raw)[0]
        if typ in (5, 10):
            fmt = bo + ("I" if typ == 5 else "i") * (2 * count)
            nums = struct.unpack_from(fmt, data, pos)
            tags[tag] = [nums[2 * i] / nums[2 * i + 1] if nums[2 * i + 1] else 0.0 for i in range(count)]
        elif typ in TYPE_FMT:
            tags[tag] = list(struct.unpack_from(bo + TYPE_FMT[typ] * count, data, pos))
    (next_ifd,) = struct.unpack_from(bo + "I", data, offset + 2 + 12 * n)
    return tags, next_ifd


@dataclass
class RawImage:
    cfa: np.ndarray | None  # (H, W) linear 0 … 1, ActiveArea; None for LinearRaw
    pattern: np.ndarray  # (2, 2) color per position: 0 R, 1 G, 2 B
    crop: tuple[int, int, int, int]  # y, x, h, w relative to the ActiveArea
    tags: dict[int, list[float]] = field(default_factory=dict)  # color tags from IFD 0
    orientation: int = 1
    opcodes: ops.Opcodes = field(default_factory=ops.Opcodes)  # lists 1–3 of the raw image IFD
    rgb: np.ndarray | None = None  # LinearRaw: (H, W, 3) linear 0 … 1, ActiveArea


def read_dng(path: Path) -> RawImage:
    data = Path(path).read_bytes()
    if data[:2] not in (b"II", b"MM"):
        raise ValueError(f"{Path(path).name}: not a TIFF/DNG.")
    bo = "<" if data[:2] == b"II" else ">"
    (magic, first) = struct.unpack_from(bo + "HI", data, 2)
    if magic != 42:
        raise ValueError(f"{Path(path).name}: not a TIFF/DNG.")
    ifd0, _ = _read_ifd(data, first, bo)
    candidates = [ifd0] + [_read_ifd(data, int(off), bo)[0] for off in ifd0.get(330, [])]
    main = [t for t in candidates if t.get(254, [0])[0] == 0]
    raw = next((t for t in main if t.get(262, [0])[0] == 32803), None)
    raw = raw or next((t for t in main if t.get(262, [0])[0] == 34892), None)
    if raw is None:
        raise ValueError(f"{Path(path).name}: no raw image (CFA or LinearRaw) found.")
    linear_raw = raw.get(262, [0])[0] == 34892
    spp = int(raw.get(277, [1])[0])
    comp = int(raw.get(259, [1])[0])
    bits = int(raw.get(258, [16])[0])
    if spp != (3 if linear_raw else 1) or comp not in (1, 7, 34892) or (comp == 1 and bits != 16) or \
            (comp == 34892 and bits != 8):
        raise ValueError(f"{Path(path).name}: only uncompressed 16-bit DNGs, lossless and lossy JPEG "
                         "are supported.")
    w, h = int(raw[256][0]), int(raw[257][0])
    img = _read_pixels(data, raw, bo, w, h, comp, Path(path).name, spp)
    opc = ops.Opcodes()
    for k, tag in ((1, 51008), (2, 51009), (3, 51022)):
        if tag in raw:
            opc.lists[k] = ops.parse_list(bytes(int(v) for v in raw[tag]))
    if opc.lists.get(1):
        if linear_raw:
            opc.notes.append("OpcodeList1 skipped for LinearRaw")
        else:
            img = ops.fix_bad_pixels(img, opc.lists[1], opc.notes)
    if 50712 in raw:  # LinearizationTable
        table = np.asarray(raw[50712], dtype=np.float64)
        img = table[np.minimum(img.astype(np.int64), len(table) - 1)]

    # WhiteLevel missing: 2^BitsPerSample − 1 (DNG specification), with LinearizationTable 65535 (16 bit output)
    default_white = (1 << bits) - 1 if 50712 not in raw and 0 < bits < 16 else 65535
    top, left, bottom, right = [int(v) for v in raw.get(50829, [0, 0, h, w])]
    img = img[top:bottom, left:right]
    delta = _black_delta(raw, img.shape[0], img.shape[1])
    if linear_raw:
        rr, rc = [int(v) for v in raw.get(50713, [1, 1])]
        black = np.resize(np.asarray(raw.get(50714, [0.0]), dtype=float), rr * rc * 3).reshape(rr, rc, 3)
        white = np.resize(np.asarray(raw.get(50717, [default_white]), dtype=float), 3)
        hh, ww = img.shape[:2]
        yy, xx = np.mgrid[0:hh, 0:ww]
        b = black[yy % rr, xx % rc] + delta[..., None]
        rgb = np.clip((img - b) / (white - b), 0.0, 1.0)
        cy, cx = [int(round(v)) for v in raw.get(50719, [0, 0])][::-1]
        cw, ch = [int(round(v)) for v in raw.get(50720, [ww, hh])]
        crop = (cy, cx, min(ch, hh - cy), min(cw, ww - cx))
        return RawImage(cfa=None, pattern=np.array([[0, 1], [1, 2]]), crop=crop, tags=ifd0,
                        orientation=int(ifd0.get(274, [1])[0]), opcodes=opc, rgb=rgb)
    dims = [int(v) for v in raw.get(33421, [2, 2])]
    if dims != [2, 2]:
        raise ValueError(f"{Path(path).name}: only 2×2 color patterns (Bayer) are supported.")
    pattern = np.array(raw[33422][:4], dtype=int).reshape(2, 2)
    if sorted(pattern.ravel().tolist()) != [0, 1, 1, 2]:
        raise ValueError(f"{Path(path).name}: not an RGGB-like Bayer pattern.")
    rr, rc = [int(v) for v in raw.get(50713, [1, 1])]
    black_vals = np.asarray(raw.get(50714, [0.0]), dtype=float)
    black = np.resize(black_vals, rr * rc).reshape(rr, rc)
    white = float(raw.get(50717, [default_white])[0])
    hh, ww = img.shape
    yy, xx = np.mgrid[0:hh, 0:ww]
    b = black[yy % rr, xx % rc] + delta
    # Do not clip at the bottom: this way the noise around black keeps its mean until it is denoised.
    # Clipped, it lifts dark areas, and the white balance gains (R, B > G) tint them magenta.
    cfa = np.minimum((img - b) / (white - b), 1.0)

    cy, cx = [int(round(v)) for v in raw.get(50719, [0, 0])][::-1]
    cw, ch = [int(round(v)) for v in raw.get(50720, [ww, hh])]
    crop = (cy, cx, min(ch, hh - cy), min(cw, ww - cx))
    return RawImage(cfa=cfa, pattern=pattern, crop=crop, tags=ifd0, orientation=int(ifd0.get(274, [1])[0]),
                    opcodes=opc)


def _black_delta(raw: dict, hh: int, ww: int) -> np.ndarray:
    """BlackLevelDeltaV (50716, per row) + BlackLevelDeltaH (50715, per column) of the active area as (hh, ww), added to
    BlackLevel (DNG specification, RAW-04). Each tag only with exactly one finite value per row or column, otherwise 0
    (like black_delta in engine/src/develop/raw.cpp)."""
    def one(tag: int, n: int) -> np.ndarray:
        v = np.asarray(raw.get(tag, []), dtype=float)
        return v if v.size == n and np.all(np.isfinite(v)) else np.zeros(n)
    return one(50716, hh)[:, None] + one(50715, ww)[None, :]


def _block(data: bytes, off: int, cnt: int, comp: int, bo: str, rows: int, cols: int, name: str,
           spp: int = 1) -> np.ndarray:
    """One strip or tile: rows × cols raw values (× spp)."""
    if off + cnt > len(data):
        raise ValueError(f"{name}: DNG corrupt (image data).")
    if comp == 1:
        a = np.frombuffer(data[off : off + cnt], dtype=bo + "u2")
        if a.size < rows * cols * spp:
            raise ValueError(f"{name}: DNG incomplete.")
        return a[: rows * cols * spp].reshape((rows, cols, spp) if spp > 1 else (rows, cols))
    if comp == 34892:  # lossy JPEG, 8 bit
        a = jpeg_baseline.decode(data[off : off + cnt])
        if a.shape[0] < rows or a.shape[1] < cols or a.shape[2] != spp:
            raise ValueError(f"{name}: JPEG block does not match the tile ({a.shape} instead of {rows}×{cols}×{spp}).")
        a = a[:rows, :cols]
        return a if spp > 1 else a[..., 0]
    a = ljpeg.decode(data[off : off + cnt])
    if a.size != rows * cols:
        raise ValueError(f"{name}: JPEG block does not match the tile ({a.shape} instead of {rows}×{cols}).")
    return a.reshape(rows, cols)


def _read_pixels(data: bytes, raw: dict, bo: str, w: int, h: int, comp: int, name: str, spp: int = 1) -> np.ndarray:
    img = np.zeros((h, w, spp) if spp > 1 else (h, w), dtype=np.float64)
    if 322 in raw:  # tiles
        tw, tl = int(raw[322][0]), int(raw[323][0])
        across = (w + tw - 1) // tw
        for k, (o, c) in enumerate(zip(raw[324], raw[325])):
            ty, tx = (k // across) * tl, (k % across) * tw
            if ty >= h:
                break
            t = _block(data, int(o), int(c), comp, bo, tl, tw, name, spp)
            img[ty : ty + tl, tx : tx + tw] = t[: min(tl, h - ty), : min(tw, w - tx)]
        return img
    if 273 not in raw:
        raise ValueError(f"{name}: no image data (neither strips nor tiles).")
    if comp == 1:  # uncompressed: strips concatenated
        buf = b"".join(data[int(o) : int(o) + int(c)] for o, c in zip(raw[273], raw[279]))
        if len(buf) < 2 * w * h * spp:
            raise ValueError(f"{name}: DNG incomplete.")
        return np.frombuffer(buf[: 2 * w * h * spp], dtype=bo + "u2").reshape(img.shape).astype(np.float64)
    rps = int(raw.get(278, [h])[0])
    for k, (o, c) in enumerate(zip(raw[273], raw[279])):
        y0 = k * rps
        if y0 >= h:
            break
        rows = min(rps, h - y0)
        img[y0 : y0 + rows] = _block(data, int(o), int(c), comp, bo, rows, w, name, spp)
    return img


# --- Demosaicing (Malvar, He, Cutler 2004) -------------------------------------------------------------------------

K_G_AT_RB = np.array([[0, 0, -1, 0, 0], [0, 0, 2, 0, 0], [-1, 2, 4, 2, -1], [0, 0, 2, 0, 0], [0, 0, -1, 0, 0]]) / 8.0
K_ROW = np.array([[0, 0, 0.5, 0, 0], [0, -1, 0, -1, 0], [-1, 4, 5, 4, -1], [0, -1, 0, -1, 0], [0, 0, 0.5, 0, 0]]) / 8.0
K_COL = K_ROW.T
K_DIAG = np.array([[0, 0, -1.5, 0, 0], [0, 2, 0, 2, 0], [-1.5, 0, 6, 0, -1.5], [0, 2, 0, 2, 0], [0, 0, -1.5, 0, 0]]) / 8.0
# Bilinear (same position as above): replaces MHC where a value in the 5×5 window is blown out (see demosaic_mhc)
B_G_AT_RB = np.array([[0, 0, 0, 0, 0], [0, 0, 2, 0, 0], [0, 2, 0, 2, 0], [0, 0, 2, 0, 0], [0, 0, 0, 0, 0]]) / 8.0
B_ROW = np.array([[0, 0, 0, 0, 0], [0, 0, 0, 0, 0], [0, 4, 0, 4, 0], [0, 0, 0, 0, 0], [0, 0, 0, 0, 0]]) / 8.0
B_COL = B_ROW.T
B_DIAG = np.array([[0, 0, 0, 0, 0], [0, 2, 0, 2, 0], [0, 0, 0, 0, 0], [0, 2, 0, 2, 0], [0, 0, 0, 0, 0]]) / 8.0


def _conv5(img: np.ndarray, k: np.ndarray) -> np.ndarray:
    p = np.pad(img, 2, mode="reflect")
    h, w = img.shape
    out = np.zeros_like(img)
    for dy in range(5):
        for dx in range(5):
            if k[dy, dx] != 0.0:
                out += k[dy, dx] * p[dy : dy + h, dx : dx + w]
    return out


def _clip_near(cfa: np.ndarray) -> np.ndarray:
    """Pixels in whose 5×5 window (cropped at the edge) at least one value ≥ CLIP lies."""
    over = cfa >= CLIP
    if not over.any():
        return over
    p = np.pad(over, 2, mode="constant")
    h, w = cfa.shape
    rows = np.zeros((h + 4, w), dtype=bool)
    for dx in range(5):
        rows |= p[:, dx : dx + w]
    out = np.zeros((h, w), dtype=bool)
    for dy in range(5):
        out |= rows[dy : dy + h]
    return out


def demosaic_mhc(cfa: np.ndarray, pattern: np.ndarray) -> np.ndarray:
    """Malvar-He-Cutler on a 2×2 Bayer pattern; result (H, W, 3), not clipped (also negative).

    Exception: where a value in the 5×5 window is blown out (≥ CLIP), bilinear interpolation is used because the
    gradient correction overshoots at such edges (colored fringes).
    """
    h, w = cfa.shape
    yy, xx = np.mgrid[0:h, 0:w]
    color = pattern[yy % 2, xx % 2]
    # Color of the neighbors in the same row: decides which kernel yields R or B at green positions
    row_color = pattern[yy % 2, (xx + 1) % 2]
    g_rb, k_row, k_col, k_diag = (_conv5(cfa, k) for k in (K_G_AT_RB, K_ROW, K_COL, K_DIAG))
    near_clip = _clip_near(cfa)
    if near_clip.any():
        for a, k in zip((g_rb, k_row, k_col, k_diag), (B_G_AT_RB, B_ROW, B_COL, B_DIAG)):
            a[near_clip] = _conv5(cfa, k)[near_clip]
    rgb = np.zeros((h, w, 3))
    for c in range(3):
        rgb[..., c] = np.where(color == c, cfa, 0.0)
    is_g = color == 1
    rgb[..., 1] = np.where(is_g, cfa, g_rb)
    for c in (0, 2):  # R and B
        other = 2 - c
        at_g_row = is_g & (row_color == c)  # green in a row with c: c left/right
        at_g_col = is_g & (row_color != c)  # green in a column with c: c above/below
        rgb[..., c] = np.where(color == c, cfa,
                       np.where(at_g_row, k_row, np.where(at_g_col, k_col, np.where(color == other, k_diag, 0.0))))
    return rgb


# --- Color and exposure meter --------------------------------------------------------------------------------------


def _mat(tags: dict, code: int) -> np.ndarray | None:
    v = tags.get(code)
    return None if v is None or len(v) < 9 else np.asarray(v[:9], dtype=float).reshape(3, 3)


def camera_to_xyz(tags: dict, neutral: np.ndarray) -> tuple[np.ndarray, float]:
    """Camera RGB → XYZ (not adapted) per the DNG specification, iterative over the color temperature."""
    cm1 = _mat(tags, 50721)
    if cm1 is None:
        raise ValueError("no DNG color matrix (ColorMatrix1).")
    cm2 = _mat(tags, 50722)
    cm2 = cm1 if cm2 is None else cm2
    cc1 = _mat(tags, 50723)
    cc2 = _mat(tags, 50724)
    cc1 = np.eye(3) if cc1 is None else cc1
    cc2 = np.eye(3) if cc2 is None else cc2
    ab = np.diag(tags[50727][:3]) if 50727 in tags else np.eye(3)
    t1 = LIGHT_SOURCE_CCT.get(int(tags.get(50778, [17])[0]), 2856)
    t2 = LIGHT_SOURCE_CCT.get(int(tags.get(50779, [21])[0]), 6504)
    if 50722 not in tags:
        t2 = t1
    cct = 5000.0
    to_xyz = np.eye(3)
    for _ in range(8):
        wgt = 1.0 if t1 == t2 else float(np.clip((1.0 / cct - 1.0 / t2) / (1.0 / t1 - 1.0 / t2), 0.0, 1.0))
        cm = wgt * (ab @ cc1 @ cm1) + (1.0 - wgt) * (ab @ cc2 @ cm2)
        to_xyz = np.linalg.inv(cm)
        white = to_xyz @ neutral
        s = white.sum()
        cct = float(np.clip(xy_to_cct(white[0] / s, white[1] / s), 2000.0, 12000.0))
    return to_xyz, cct


CENTER_BOOST_EV = 2.0  # center-weighted: the geometric mean brightens at most this far above the average
LOG_FLOOR_EV = 12.0    # black counts in the logarithm as 12 stops below the highlights (otherwise 0 would pull everything down)
FACE_KEY = 1.25       # face about ⅓ stop above mid gray (skin is usually brighter than the gray card)
FACE_LIMIT_EV = 2.0   # the face measurement deviates from the center-weighted one by at most this much


# Low light (docs/22 §7): with very little signal, black level errors of the sensor determine the color, not the
# light. All levels as log2 of the signal relative to white (camera RGB after the opcodes).
LOW_WB_CCT = 5500.0     # white balance default when the camera's estimate does not hold (neutral)
LOW_WB_LO = -13.0       # measured value of green (grid_meter) below this: only the default
LOW_WB_HI = -11.5       # above this: only the camera's white balance
LOW_FADE_LO = -13.0     # local signal below this: gray
LOW_FADE_HI = -10.5     # above this: full color
LOW_FADE_DIV = 512      # radius of the box mean: long side / LOW_FADE_DIV (at least 1 pixel)
GAIN_LIMIT_EV = 9.5     # highest amplification of the measurement (scale on camera RGB, white = 1)

# Smooth the hue of very pure colors (hue_smooth)
HUE_PURITY_LO = 0.85    # purity 1 − min/max (white-balanced) below this: unchanged
HUE_PURITY_HI = 0.95    # above this: hue entirely from the neighborhood
HUE_DIV = 1000          # radius of the box mean: long side / HUE_DIV (at least 1 pixel)
HUE_Q_MIN = -1.0        # lower bound of the ratio to the brightest channel (near-black pixels: q down to -50)


def neutral_for_cct(tags: dict, t: float) -> np.ndarray:
    """Camera neutral (green = 1) for the Planck color temperature t, color matrix weighted by t like camera_to_xyz."""
    u, v = planck_uv(t)
    d = 2.0 * u - 8.0 * v + 4.0
    x, y = 3.0 * u / d, 2.0 * v / d
    white = np.array([x / y, 1.0, (1.0 - x - y) / y])
    cm1 = _mat(tags, 50721)
    cm2 = _mat(tags, 50722)
    cm2 = cm1 if cm2 is None else cm2
    cc1, cc2 = _mat(tags, 50723), _mat(tags, 50724)
    cc1 = np.eye(3) if cc1 is None else cc1
    cc2 = np.eye(3) if cc2 is None else cc2
    ab = np.diag(tags[50727][:3]) if 50727 in tags else np.eye(3)
    t1 = LIGHT_SOURCE_CCT.get(int(tags.get(50778, [17])[0]), 2856)
    t2 = LIGHT_SOURCE_CCT.get(int(tags.get(50779, [21])[0]), 6504)
    if 50722 not in tags:
        t2 = t1
    wgt = 1.0 if t1 == t2 else float(np.clip((1.0 / t - 1.0 / t2) / (1.0 / t1 - 1.0 / t2), 0.0, 1.0))
    n = (wgt * (ab @ cc1 @ cm1) + (1.0 - wgt) * (ab @ cc2 @ cm2)) @ white
    return n / n[1]


def _box_mean(a: np.ndarray, r: int) -> np.ndarray:
    """Box mean (2r+1)² over the valid pixels (smaller window at the edge), separately by rows and columns."""
    out = a.astype(np.float64)
    for axis in (0, 1):
        n = out.shape[axis]
        c = np.cumsum(out, axis=axis)
        c = np.concatenate([np.zeros_like(np.take(c, [0], axis=axis)), c], axis=axis)
        i = np.arange(n)
        lo, hi = np.maximum(i - r, 0), np.minimum(i + r, n - 1) + 1
        s = np.take(c, hi, axis=axis) - np.take(c, lo, axis=axis)
        shape = [1, 1]
        shape[axis] = n
        out = s / (hi - lo).reshape(shape)
    return out


def low_light(rgb: np.ndarray, neutral: np.ndarray, tags: dict, crop: float = 1.0) -> tuple[np.ndarray, float]:
    """
    Camera RGB of the image region in low light (docs/22 §7), changes rgb in place.
    1. White balance: if the center-weighted measured value of green is below LOW_WB_HI, it pulls (in mired) toward the default
       LOW_WB_CCT, fully below LOW_WB_LO. The camera's estimate is then based on noise and black level errors.
    2. Color: where the local signal (box mean of the white-balanced brightness) is below LOW_FADE_HI,
       the color fades toward the brightness, fully gray below LOW_FADE_LO.
    Returns the new neutral and the measured value (log2). With enough light everything stays unchanged.
    """
    level = float(np.log2(max(grid_meter(luma_grid(rgb[..., 1], crop)), 1e-12)))
    if level < LOW_WB_HI:
        to_xyz, cam_cct = camera_to_xyz(tags, neutral)
        c = float(smoothstep((level - LOW_WB_LO) / (LOW_WB_HI - LOW_WB_LO)))
        t = 1.0 / (c / cam_cct + (1.0 - c) / LOW_WB_CCT)
        neutral = neutral_for_cct(tags, t)
    h, w = rgb.shape[:2]
    b = rgb / neutral
    lum = b @ np.array([0.25, 0.5, 0.25])
    big = _box_mean(np.maximum(lum, 0.0), max(1, int(round(max(h, w) / LOW_FADE_DIV))))
    wgt = smoothstep((np.log2(np.maximum(big, 1e-12)) - LOW_FADE_LO) / (LOW_FADE_HI - LOW_FADE_LO))
    m = wgt < 1.0
    if m.any():
        wm = wgt[m][:, None]
        lm = lum[m][:, None]
        rgb[m] = ((lm + wm * (b[m] - lm)) * neutral).astype(rgb.dtype)
    return neutral, level


def hue_smooth_matrix(tags: dict, neutral: np.ndarray) -> np.ndarray:
    """Camera RGB → linear sRGB, white-balanced: neutral to XYZ, via CAT16 to D65 (space of the purity in hue_smooth)."""
    from ..neutral import CAT16, SRGB_FROM_XYZ

    to_xyz, _ = camera_to_xyz(tags, neutral)
    white = to_xyz @ neutral
    white = white / white[1]
    d65 = np.array([0.95047, 1.0, 1.08883])
    cat = np.linalg.inv(CAT16) @ np.diag((CAT16 @ d65) / (CAT16 @ white)) @ CAT16
    return SRGB_FROM_XYZ @ cat @ to_xyz


def hue_smooth(rgb: np.ndarray, to_srgb: np.ndarray) -> None:
    """
    Hue of very pure, bright colors (traffic lights, tail lights, green signs) from the neighborhood, changes rgb
    (camera RGB) in place. Such lights often lie outside sRGB: the weak channels are near 0
    or below, and the noise makes their ratio to the brightest channel jump from pixel to pixel; the
    output curve turns that into glaring colored speckles. In linear sRGB (white-balanced, to_srgb from hue_smooth_matrix)
    the ratio of each channel to the brightest (linear, also < 0) is averaged per pixel over the pure pixels of a box
    (weighted by their purity); the brightest channel keeps its value. Purity: smoothstep of
    1 − min/max between HUE_PURITY_LO and HUE_PURITY_HI; it is also used for blending. Only pure pixels change and
    only pure neighbors count: gray next to a colored line (navigation display) stays gray, the line keeps its color.
    """
    h, w = rgb.shape[:2]
    b = rgb @ to_srgb.T
    m = b.max(axis=-1)
    ok = m > 0.0
    q = np.where(ok[..., None], np.maximum(b / np.where(ok, m, 1.0)[..., None], HUE_Q_MIN), 0.0)
    purity = 1.0 - q.min(axis=-1)
    pure = np.where(ok, smoothstep((purity - HUE_PURITY_LO) / (HUE_PURITY_HI - HUE_PURITY_LO)), 0.0)
    if not (pure > 0.0).any():
        return
    r = max(1, int(round(max(h, w) / HUE_DIV)))
    den = _box_mean(pure, r)
    sm = np.stack([_box_mean(q[..., c] * pure, r) for c in range(3)], axis=-1) / np.maximum(den, 1e-30)[..., None]
    smax = sm.max(axis=-1)
    sel = (pure > 0.0) & (smax > 0.0)
    if not sel.any():
        return
    new = m[sel][:, None] * sm[sel] / smax[sel][:, None]
    bs = b[sel]
    rgb[sel] = ((bs + pure[sel][:, None] * (new - bs)) @ np.linalg.inv(to_srgb).T).astype(rgb.dtype)


def region_rows_cols(region, h: int, w: int) -> tuple[int, int, int, int]:
    """Region [x0, y0, x1, y1] (0 … 1) → rows y0 … y1 and columns x0 … x1 (half-open, at least one pixel)."""
    x0 = min(max(int(np.floor(region[0] * w)), 0), w - 1)
    y0 = min(max(int(np.floor(region[1] * h)), 0), h - 1)
    x1 = min(max(int(np.ceil(region[2] * w)), x0 + 1), w)
    y1 = min(max(int(np.ceil(region[3] * h)), y0 + 1), h)
    return y0, y1, x0, x1


VIEW_GRID = 64  # width of the viewfinder's brightness grid (docs/22 §4); height by the aspect ratio
VIEW_LIMIT_EV = 1.0  # limit of the viewfinder measurement: at most this much brighter than the own measurement (docs/22 §4.1)


def luma_grid(y: np.ndarray, crop: float = 1.0) -> np.ndarray:
    """
    Brightness grid (box mean) of the region 1/crop around the center: VIEW_GRID × round(VIEW_GRID · h / w) cells,
    cell boundaries divided as integers like engine develop::luma_grid.
    """
    h, w = y.shape
    c = max(float(crop), 1.0)
    r0, r1, c0, c1 = region_rows_cols([0.5 - 0.5 / c, 0.5 - 0.5 / c, 0.5 + 0.5 / c, 0.5 + 0.5 / c], h, w)
    ww, wh = c1 - c0, r1 - r0
    gw = min(VIEW_GRID, ww)
    gh = min(max(int(np.floor(gw * wh / ww + 0.5)), 1), wh)  # wie std::lround (Werte > 0)
    g = np.empty((gh, gw))
    yy = y.astype(np.float64)
    for j in range(gh):
        a, b = r0 + j * wh // gh, r0 + (j + 1) * wh // gh
        for i in range(gw):
            g[j, i] = yy[a:b, c0 + i * ww // gw : c0 + (i + 1) * ww // gw].mean()
    return g.astype(np.float32)


def grid_meter(g: np.ndarray) -> float:
    """
    Center-weighted geometric mean of a brightness grid (docs/22 §4): highlights limited to the 99.5 % quantile p,
    floor p · 2^−LOG_FLOOR_EV, Gauss σ = 0.35 of the edges. Viewfinder and development measure equally this way.
    """
    gh, gw = g.shape
    p = float(np.percentile(g, 99.5))
    floor = max(p, 1e-9) * 2.0**-LOG_FLOOR_EV
    v = np.clip(g.astype(np.float64), 0.0, p)
    jj, ii = np.mgrid[0:gh, 0:gw]
    weight = np.exp(-(((jj - gh / 2) / (0.35 * gh)) ** 2)) * np.exp(-(((ii - gw / 2) / (0.35 * gw)) ** 2))
    return float(np.exp((np.log(np.maximum(v, floor)) * weight).sum() / weight.sum()))


def meter_scale(y: np.ndarray, meter: str = "center", region=None, view=None) -> float:
    """
    Scale that brings the measured value to 0.18 (Y limited to the 99.5 % quantile). With [region] (face, [x0, y0, x1, y1]
    in 0 … 1 of the image) the face is brought to 0.18 · FACE_KEY, at most FACE_LIMIT_EV away from the measurement.
    With [view] = (viewfinder measurement, zoom region[, limit]) it brings the image to the viewfinder's measured value
    (docs/22 §4); region then does not count. With limit (without tap and face) the image becomes at most
    VIEW_LIMIT_EV brighter than after its own measurement with [meter] (docs/22 §4.1).
    """
    if view is not None and view[0] > 0.0:
        s = float(view[0]) / max(grid_meter(luma_grid(y, view[1])), 1e-12)
        if len(view) > 2 and view[2]:
            s = min(s, meter_scale(y, meter) * 2.0**VIEW_LIMIT_EV)
        return s
    y = np.clip(y, 0.0, float(np.percentile(y, 99.5)))
    h, w = y.shape
    if meter == "spot":
        cy, cx, r = h // 2, w // 2, max(2, int(0.1 * min(h, w)))
        metered = float(y[cy - r : cy + r, cx - r : cx + r].mean())
    elif meter == "average":
        metered = float(y.mean())
    else:
        # Center-weighted, geometric mean (docs/22 §3): a bright sky in the middle pulls the average up
        # and the rest into the dark; in the logarithm it counts less. At most CENTER_BOOST_EV brighter than the average.
        yy, xx = np.mgrid[0:h, 0:w]
        weight = np.exp(-(((yy - h / 2) / (0.35 * h)) ** 2 + ((xx - w / 2) / (0.35 * w)) ** 2))
        mean = float((y * weight).sum() / weight.sum())
        floor = max(float(y.max()), 1e-9) * 2.0**-LOG_FLOOR_EV
        geo = float(np.exp((np.log(np.maximum(y.astype(np.float64), floor)) * weight).sum() / weight.sum()))
        metered = max(geo, mean * 2.0**-CENTER_BOOST_EV)
    if region is not None and region[2] > region[0] and region[3] > region[1]:
        r0, r1, c0, c1 = region_rows_cols(region, h, w)
        face = float(y[r0:r1, c0:c1].mean()) / FACE_KEY
        limit = 2.0**FACE_LIMIT_EV
        metered = min(max(face, metered / limit), metered * limit)
    return 0.18 / max(metered, 1e-9)


def reconstruct_highlights(rgb: np.ndarray, neutral: np.ndarray) -> np.ndarray:
    """Rule 5 (in place). Returns the mask of the pixels with at least one blown-out channel."""
    over = rgb >= CLIP
    any_clip = over.any(axis=-1)
    all_clip = over.all(axis=-1)
    balanced = np.where(over, -np.inf, rgb / neutral)  # only non-blown-out channels count
    level = balanced.max(axis=-1, keepdims=True)
    part = any_clip & ~all_clip
    rec = np.where(over, np.maximum(rgb, level * neutral), rgb)
    rgb[part] = rec[part]
    rgb[all_clip] = neutral / neutral.min()
    return any_clip


HOT_K = 8.0      # margin in σ (NoiseProfile, at the level of the pixel) in addition to HOT_RATIO · m
HOT_RATIO = 2.0  # factor on the brightest of the 8 same-color neighbors (distance 2)
HOT_RING = 3.0   # white-balanced this much brighter than each of the 8 direct neighbors


def fix_hot_pixels(cfa: np.ndarray, pattern: np.ndarray, model, neutral: np.ndarray) -> np.ndarray:
    """
    Rule 2a (in place): hot single pixels in the CFA mosaic. A pixel (at least 2 from the edge) counts as hot if
    1. v > HOT_RATIO · m + HOT_K · σ, m = maximum of the 8 same-color neighbors (distance 2), σ² = S · v + O from the
       NoiseProfile of its color. σ is taken at the level of the pixel itself because the neighbors in dark areas are often
       at 0;
    2. HOT_RING · b < v / n, b = maximum of the 8 direct neighbors, white-balanced (value / AsShotNeutral of their color).
       Light through the optics always falls on the direct neighbors too, a defective pixel does not;
    3. no value in the 3×3 field ≥ CLIP (blown-out highlights are not a defect).
    Replacement: mean of the 8 same-color neighbors. The decision is made on the unchanged image. Without a noise model
    (model None) nothing happens. Returns: mask of the replaced pixels. The engine (raw.cpp) computes the same.
    """
    h, w = cfa.shape
    mask = np.zeros((h, w), dtype=bool)
    if model is None or h < 5 or w < 5:
        return mask
    col = np.tile(np.asarray(pattern), (h // 2 + 1, w // 2 + 1))[:h, :w]
    s = np.array([float(m[0]) for m in model])
    o = np.array([float(m[1]) for m in model])
    n = np.asarray(neutral, dtype=np.float64)

    def at(a, dy, dx):
        return a[2 + dy : h - 2 + dy, 2 + dx : w - 2 + dx]

    v = at(cfa, 0, 0).astype(np.float64)
    cc = at(col, 0, 0)
    same = np.stack([at(cfa, dy, dx) for dy in (-2, 0, 2) for dx in (-2, 0, 2) if (dy, dx) != (0, 0)]).astype(np.float64)
    m = same.max(axis=0)
    sigma = np.sqrt(np.maximum(s[cc] * np.maximum(v, 0.0) + o[cc], 0.0))
    bal = cfa / n[col]
    ring = np.stack([at(bal, dy, dx) for dy in (-1, 0, 1) for dx in (-1, 0, 1) if (dy, dx) != (0, 0)]).max(axis=0)
    box = np.stack([at(cfa, dy, dx) for dy in (-1, 0, 1) for dx in (-1, 0, 1)]).max(axis=0)
    hot = (v > HOT_RATIO * m + HOT_K * sigma) & (HOT_RING * ring < v / n[cc]) & (box < CLIP)
    inner = cfa[2 : h - 2, 2 : w - 2]
    inner[hot] = (same.sum(axis=0) / 8.0)[hot]
    mask[2 : h - 2, 2 : w - 2] = hot
    return mask


@dataclass
class RawScene:
    xyz: np.ndarray  # (H, W, 3), gray card of the exposure meter = 0.18
    cct: float
    meter_scale: float
    clipped_share: float
    orientation: int


def develop_scene(raw: RawImage, meter: str = "center", max_size: int | None = None, region=None,
                  view=None) -> RawScene:
    """RAW → scene.linear (not white-balanced XYZ), steps 3–7."""
    linear_raw = raw.rgb is not None
    neutral = np.asarray(raw.tags.get(50728, [1.0, 1.0, 1.0])[:3], dtype=float)
    if not linear_raw:
        cfa = raw.cfa.copy()
        fix_hot_pixels(cfa, raw.pattern, dn.noise_model(raw.tags, raw.pattern), neutral)
    rgb = raw.rgb.copy() if linear_raw else demosaic_mhc(cfa, raw.pattern)
    clipped = reconstruct_highlights(rgb, neutral)
    if not linear_raw:
        rgb = dn.denoise(rgb, dn.noise_model(raw.tags, raw.pattern), neutral)
    if raw.opcodes.lists.get(2):
        if linear_raw:
            rgb = ops.apply_list3(rgb, raw.opcodes.lists[2], raw.opcodes.notes)
        else:
            ops.apply_gain_maps_cfa(rgb, raw.pattern, raw.opcodes.lists[2], raw.opcodes.notes)
    if raw.opcodes.lists.get(3):
        rgb = ops.apply_list3(rgb, raw.opcodes.lists[3], raw.opcodes.notes)
    y0, x0, ch, cw = raw.crop
    rgb = rgb[y0 : y0 + ch, x0 : x0 + cw]
    share = float(clipped[y0 : y0 + ch, x0 : x0 + cw].mean())  # share in the image at full resolution
    if max_size:  # lab only: box mean down to at most max_size
        factor = int(np.ceil(max(rgb.shape[:2]) / max_size))
        if factor > 1:
            h, w = (rgb.shape[0] // factor) * factor, (rgb.shape[1] // factor) * factor
            rgb = rgb[:h, :w].reshape(h // factor, factor, w // factor, factor, 3).mean(axis=(1, 3))
    if not linear_raw:  # low light (docs/22 §7); LinearRaw comes from finished images
        neutral, _ = low_light(rgb, neutral, raw.tags, view[1] if view is not None and view[0] > 0.0 else 1.0)
        hue_smooth(rgb, hue_smooth_matrix(raw.tags, neutral))
    to_xyz, cct = camera_to_xyz(raw.tags, neutral)
    xyz = rgb @ to_xyz.T
    scale = meter_scale(xyz[..., 1], meter, region, view)
    if not linear_raw:
        scale = min(scale, 2.0**GAIN_LIMIT_EV)
    return RawScene(xyz=xyz * scale, cct=cct, meter_scale=scale, clipped_share=share,
                    orientation=raw.orientation)


# --- Writing DNG (test images; layout like DngCreator: one IFD, strips, 16 bit) -------------------------------------


def write_dng(path: Path, cfa_raw: np.ndarray, *, pattern=(0, 1, 1, 2), black=(64, 64, 64, 64), white=1023,
              color_matrix1, color_matrix2=None, illuminant1=17, illuminant2=21, neutral=(1.0, 1.0, 1.0),
              forward_matrix1=None, orientation=1, active_area=None, default_crop=None,
              opcodes: dict[int, bytes] | None = None, noise_profile=None, compression: int = 1,
              tile: tuple[int, int] | None = None, ljpeg_components: int = 2, ljpeg_predictor: int = 1,
              ljpeg_restart_rows: int = 0, black_delta_h=None, black_delta_v=None) -> Path:
    """Minimal DNG (little endian) so that tests and engine vectors can be made without a camera. black_delta_h/_v:
    BlackLevelDeltaH (per column) and BlackLevelDeltaV (per row) of the active area, as rationals (1/1000)."""
    h, w = cfa_raw.shape
    blocks: list[bytes] = []
    if tile:  # tiles, padded at the edge with the last row/column
        tw, tl = tile
        for ty in range(0, h, tl):
            for tx in range(0, w, tw):
                t = cfa_raw[ty : ty + tl, tx : tx + tw]
                t = np.pad(t, ((0, tl - t.shape[0]), (0, tw - t.shape[1])), mode="edge")
                blocks.append(_encode_block(t, compression, ljpeg_components, ljpeg_predictor, ljpeg_restart_rows))
    else:
        blocks.append(_encode_block(cfa_raw, compression, ljpeg_components, ljpeg_predictor, ljpeg_restart_rows))
    entries: list[tuple[int, int, list]] = []

    def srat(m):
        return [(int(round(v * 10000)), 10000) for v in np.asarray(m, dtype=float).ravel()]

    entries += [(254, 4, [0]), (256, 4, [w]), (257, 4, [h]), (258, 3, [16]), (259, 3, [compression]),
                (262, 3, [32803]), (274, 3, [orientation]), (277, 3, [1]), (284, 3, [1]), (33421, 3, [2, 2]), (33422, 1, list(pattern)), (50706, 1, [1, 4, 0, 0]),
                (50713, 3, [2, 2]), (50714, 4, list(black)), (50717, 4, [white]),
                (50721, 10, srat(color_matrix1)), (50728, 5, [(int(round(v * 1e6)), 1000000) for v in neutral]),
                (50778, 3, [illuminant1])]
    if color_matrix2 is not None:
        entries += [(50722, 10, srat(color_matrix2)), (50779, 3, [illuminant2])]
    if forward_matrix1 is not None:
        entries += [(50964, 10, srat(forward_matrix1))]
    if active_area is not None:
        entries += [(50829, 4, list(active_area))]
    if default_crop is not None:
        entries += [(50719, 4, list(default_crop[:2])), (50720, 4, list(default_crop[2:]))]
    for k, tag in ((1, 51008), (2, 51009), (3, 51022)):  # opcode lists (big endian, see dng_opcodes)
        if opcodes and opcodes.get(k):
            entries += [(tag, 7, list(opcodes[k]))]
    for tag, d in ((50715, black_delta_h), (50716, black_delta_v)):
        if d is not None:
            entries += [(tag, 5, [(int(round(v * 1000)), 1000) for v in d])]
    if noise_profile is not None:  # NoiseProfile: (S, O) per color or one pair for all
        entries += [(51041, 12, [float(v) for v in np.ravel(noise_profile)])]
    if tile:
        entries += [(322, 4, [tile[0]]), (323, 4, [tile[1]]), (324, 4, [0] * len(blocks)),
                    (325, 4, [len(b) for b in blocks])]
    else:
        entries += [(273, 4, [0]), (278, 4, [h]), (279, 4, [len(blocks[0])])]
    entries.sort(key=lambda e: e[0])
    offset_tag = 324 if tile else 273
    # First build with placeholders to learn where the image data begins, then with the real offsets
    head = _tiff_head(entries)
    pos, offsets = len(head), []
    for b in blocks:
        offsets.append(pos)
        pos += len(b) + (len(b) % 2)
    entries = [(t, ty, offsets if t == offset_tag else v) for t, ty, v in entries]
    head = _tiff_head(entries)
    body = b"".join(b + (b"\0" if len(b) % 2 else b"") for b in blocks)
    Path(path).write_bytes(head + body)
    return Path(path)


def write_dng_lossy(path: Path, rgb8: np.ndarray, *, linearization, white: int = 65535, color_matrix1,
                    neutral=(1.0, 1.0, 1.0), illuminant1=21, tile=(256, 256), quality: int = 90, subsampling: int = 2,
                    orientation: int = 1, default_crop=None) -> Path:
    """Lossy DNG like from the lossy option of common programs: LinearRaw with 8 bit per channel as
    JPEG tiles (Pillow/libjpeg; subsampling 0 = 4:4:4, 2 = 4:2:0), linearization via LinearizationTable."""
    import io

    from PIL import Image

    h, w, _ = rgb8.shape
    tw, tl = tile
    blocks = []
    for ty in range(0, h, tl):
        for tx in range(0, w, tw):
            t = rgb8[ty : ty + tl, tx : tx + tw]
            t = np.pad(t, ((0, tl - t.shape[0]), (0, tw - t.shape[1]), (0, 0)), mode="edge")
            buf = io.BytesIO()
            Image.fromarray(np.ascontiguousarray(t)).save(buf, "JPEG", quality=quality, subsampling=subsampling)
            blocks.append(buf.getvalue())

    def srat(m):
        return [(int(round(v * 10000)), 10000) for v in np.asarray(m, dtype=float).ravel()]

    entries = [(254, 4, [0]), (256, 4, [w]), (257, 4, [h]), (258, 3, [8, 8, 8]), (259, 3, [34892]), (262, 3, [34892]),
               (274, 3, [orientation]), (277, 3, [3]), (284, 3, [1]), (50706, 1, [1, 4, 0, 0]),
               (50712, 3, [int(v) for v in linearization]), (50714, 4, [0]), (50717, 4, [white]),
               (50721, 10, srat(color_matrix1)), (50728, 5, [(int(round(v * 1e6)), 1000000) for v in neutral]),
               (50778, 3, [illuminant1]),
               (322, 4, [tw]), (323, 4, [tl]), (324, 4, [0] * len(blocks)), (325, 4, [len(b) for b in blocks])]
    if default_crop is not None:
        entries += [(50719, 4, list(default_crop[:2])), (50720, 4, list(default_crop[2:]))]
    entries.sort(key=lambda e: e[0])
    head = _tiff_head(entries)
    pos, offsets = len(head), []
    for b in blocks:
        offsets.append(pos)
        pos += len(b) + (len(b) % 2)
    entries = [(t, ty, offsets if t == 324 else v) for t, ty, v in entries]
    head = _tiff_head(entries)
    Path(path).write_bytes(head + b"".join(b + (b"\0" if len(b) % 2 else b"") for b in blocks))
    return Path(path)


def _encode_block(a: np.ndarray, compression: int, components: int, predictor: int, restart_rows: int = 0) -> bytes:
    if compression == 1:
        return np.ascontiguousarray(a.astype("<u2")).tobytes()
    if compression == 7:
        return ljpeg.encode(a.astype(np.uint16), components=components, predictor=predictor, restart_rows=restart_rows)
    raise ValueError(f"Compression {compression} is not written.")


def _tiff_head(entries) -> bytes:
    header = 8
    ifd_size = 2 + 12 * len(entries) + 4
    extra = bytearray()
    extra_base = header + ifd_size
    ifd = bytearray(struct.pack("<H", len(entries)))
    for tag, typ, vals in entries:
        if typ in (5, 10):
            payload = b"".join(struct.pack("<II" if typ == 5 else "<ii", a, b) for a, b in vals)
        else:
            payload = struct.pack("<" + TYPE_FMT[typ] * len(vals), *vals)
        if len(payload) <= 4:
            ifd += struct.pack("<HHI", tag, typ, len(vals)) + payload.ljust(4, b"\0")
        else:
            off = extra_base + len(extra)
            extra += payload + (b"\0" if len(payload) % 2 else b"")
            ifd += struct.pack("<HHII", tag, typ, len(vals), off)
    ifd += struct.pack("<I", 0)
    return b"II" + struct.pack("<HI", 42, header) + bytes(ifd) + bytes(extra)


# Black level of merged DNGs. With black 0, negative noise was clipped on saving; that lifted dark
# areas, and the white balance gains tinted them magenta. The offset leaves room for the noise downward.
MERGED_BLACK = 4096


def encode_merged(v: np.ndarray) -> np.ndarray:
    """Normalized values (black 0, white 1) → 16 bit with black MERGED_BLACK and white 65535; values below black are
    preserved, one rounding step is 1/(65535 - MERGED_BLACK)."""
    return np.clip(np.round(MERGED_BLACK + v * (65535.0 - MERGED_BLACK)), 0, 65535).astype(np.uint16)


def write_merged_dng(path: Path, cfa16: np.ndarray, ref: "RawImage", *, opcodes: dict[int, bytes], noise_profile,
                     default_crop, copy_tags, extra=()) -> Path:
    """Merged DNG (merge.merge_dngs): 16 bit linear, black MERGED_BLACK, white 65535, tags of the reference
    taken over."""
    h, w = cfa16.shape
    pixels = np.ascontiguousarray(cfa16.astype("<u2")).tobytes()
    entries: list[tuple[int, int, list]] = [
        (254, 4, [0]), (256, 4, [w]), (257, 4, [h]), (258, 3, [16]), (259, 3, [1]), (262, 3, [32803]),
        (277, 3, [1]), (284, 3, [1]), (33421, 3, [2, 2]), (33422, 1, [int(v) for v in ref.pattern.ravel()]),
        (50713, 3, [1, 1]), (50714, 4, [MERGED_BLACK]), (50717, 4, [65535]),
        (50719, 4, list(default_crop[:2])), (50720, 4, list(default_crop[2:])),
        (51041, 12, [float(v) for v in np.ravel(noise_profile)]),
        (273, 4, [0]), (278, 4, [h]), (279, 4, [len(pixels)]),
    ]
    for k, tag in ((2, 51009), (3, 51022)):
        if opcodes.get(k):
            entries.append((tag, 7, list(opcodes[k])))
    entries += list(extra)  # e.g. BaselineExposure of an HDR merge (hdr.bracket_merge_dngs)
    have = {e[0] for e in entries}
    for tag in copy_tags:
        if tag in ref.tags and tag not in have:
            vals = ref.tags[tag]
            if tag in (271, 272, 50708):  # ASCII
                entries.append((tag, 2, [int(v) for v in vals]))
            elif tag in (50706,):
                entries.append((tag, 1, [int(v) for v in vals]))
            elif tag in (274, 50778, 50779):
                entries.append((tag, 3, [int(v) for v in vals]))
            else:  # matrices, neutral color, AnalogBalance: as double (lossless)
                entries.append((tag, 12, [float(v) for v in vals]))
    entries.sort(key=lambda e: e[0])
    head = _tiff_head(entries)
    entries = [(t, ty, [len(head)] if t == 273 else v) for t, ty, v in entries]
    head = _tiff_head(entries)
    Path(path).write_bytes(head + pixels)
    return Path(path)
