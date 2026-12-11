"""Lab reference of the halftone print (hook aging.color), same computation as modules/halftone/stage.glsl and
pack_halftone (modules/halftone/engine.cpp). The mezzotint grain uses the integer hash of the core (value_noise), so the
grain matches the GPU."""

from __future__ import annotations

import numpy as np

__all__ = ["aging_color", "pack", "spot", "grain", "value_noise", "ENLARGE", "LPI", "PAPER", "DENSITY", "GCR"]

ENLARGE = 7.0  # print long side / film long side
LPI = np.array([150.0, 85.0, 133.0, 120.0, 65.0, 50.0])  # magazine, newspaper, duotone, mezzotint, lines, comic
PAPER = np.array([[0.90, 0.90, 0.88], [0.80, 0.78, 0.70], [0.90, 0.89, 0.85],
                  [0.88, 0.87, 0.83], [0.88, 0.87, 0.83], [0.84, 0.80, 0.68]])
_CMY = [[1.40, 0.40, 0.15], [0.12, 1.30, 0.50], [0.03, 0.10, 1.00]]
_NO = [0.0, 0.0, 0.0]
DENSITY = np.array([  # slots C, M, Y, K per kind, density of a full ink layer per channel; 0 = slot unused
    _CMY + [[1.6] * 3],
    [_NO, _NO, _NO, [1.0] * 3],
    [[0.35, 0.45, 0.60], _NO, _NO, [1.6] * 3],
    [_NO, _NO, _NO, [1.4] * 3],
    [_NO, _NO, _NO, [1.4] * 3],
    _CMY + [[1.1] * 3]])
ANGLE_DEG = np.array([[15, 75, 0, 45], [0, 0, 0, 45], [75, 0, 0, 45], [0, 0, 0, 0], [0, 0, 0, 45], [15, 75, 0, 45]],
                     np.float64)
DIR = np.array([[1.0, 0.0], [0.0, 1.0], [-0.70710678, -0.70710678], [0.0, 0.0]])  # register direction per slot
GCR = 0.8  # share of the common grey that black replaces (magazine)
LUM = np.array([0.2126, 0.7152, 0.0722])
NOISE_SIGMA = 0.155  # standard deviation of the mezzotint noise (measured on the noise, test_halftone.py)
NOISE_SLOPE = 0.4  # gradient of the mezzotint noise per cell (measured mean |∇n| 0.47, one axis 0.30)
AA = 1.5  # width of the anti-alias ramp (px)
MASK = 0xFFFFFFFF


def pack(u: dict) -> dict:
    """Values of pack_halftone: kind, cell (µm on the film), paper, dot gain, ink reflectances (4, 3), angles (4,) and
    register offsets (4, 2) in screen cells."""
    kind = int(np.floor(float(np.clip(u["kind"], 0.0, 5.0)) + 0.5))
    lpi_in = float(np.clip(u.get("lpi", 0.0), 0.0, 200.0))
    lpi = max(lpi_in, 40.0) if lpi_in > 0.0 else float(LPI[kind])
    cell = 25400.0 / lpi / ENLARGE
    reg = float(np.clip(u.get("register_um", 40.0), 0.0, 200.0)) / ENLARGE / cell
    gain = min(float(np.clip(u.get("dot_gain", 0.15), 0.0, 0.3)) * lpi / float(LPI[kind]), 0.5)  # grows with ruling
    return {"kind": kind, "cell": cell, "paper": PAPER[kind], "gain": gain,
            "ink": 10.0 ** -DENSITY[kind], "angle": np.radians(ANGLE_DEG[kind]), "off": DIR * reg}


def _hash(x: np.ndarray) -> np.ndarray:
    """lowbias32 on uint32 (hash_u32 of the core)."""
    x = np.asarray(x, np.uint32).copy()
    x ^= x >> np.uint32(16)
    x *= np.uint32(0x7FEB352D)
    x ^= x >> np.uint32(15)
    x *= np.uint32(0x846CA68B)
    x ^= x >> np.uint32(16)
    return x


def _rand_cell(cx: np.ndarray, cy: np.ndarray, s: int) -> np.ndarray:
    """rand_cell of the core: random number in (0, 1) per cell and stream s."""
    hs = _hash(np.array([s], np.uint32))[0]
    ux = (np.asarray(cx, np.int64) & MASK).astype(np.uint32)
    uy = (np.asarray(cy, np.int64) & MASK).astype(np.uint32)
    h = _hash((ux * np.uint32(73856093)) ^ (uy * np.uint32(19349663)) ^ hs)
    return ((h >> np.uint32(8)).astype(np.float64) + 0.5) / 16777216.0


def value_noise(q: np.ndarray, s: int) -> np.ndarray:
    """value_noise of the core: 0 … 1, smooth interpolation between the grid points of rand_cell."""
    q = np.asarray(q, np.float64)
    fl = np.floor(q)
    i = fl.astype(np.int64)
    t = q - fl
    t = t * t * (3.0 - 2.0 * t)
    a, b = _rand_cell(i[:, 0], i[:, 1], s), _rand_cell(i[:, 0] + 1, i[:, 1], s)
    c, d = _rand_cell(i[:, 0], i[:, 1] + 1, s), _rand_cell(i[:, 0] + 1, i[:, 1] + 1, s)
    ab = a + (b - a) * t[:, 0]
    cd = c + (d - c) * t[:, 0]
    return ab + (cd - ab) * t[:, 1]


def _fract(x: np.ndarray) -> np.ndarray:
    return x - np.floor(x)


def _edge(r: np.ndarray, d: np.ndarray, cpx: float) -> np.ndarray:
    """Pixel coverage of a disc or band of radius r (cells) at distance d: 1.5 px ramp at the edge, faded out for
    features below half a pixel."""
    return np.clip((r - d) * cpx / AA + 0.5, 0.0, 1.0) * np.clip(2.0 * r * cpx, 0.0, 1.0)


def spot(q: np.ndarray, a: np.ndarray, cpx: float, line: bool) -> np.ndarray:
    """Pixel coverage of the clustered-dot screen at q (N, 2) in cells for the ink area share a (N,): round dot of area
    a around the cell center (small a), round hole of area 1 − a around the cell corner (large a), blended over
    a = 0.4 … 0.6 so the pattern changes continuously; line screen: band of width a (or a white band of width 1 − a)."""
    g = _fract(q) - 0.5
    h = _fract(q + 0.5) - 0.5
    if line:
        rd, dd = 0.5 * a, np.abs(g[:, 1])
        rh, dh = 0.5 * (1.0 - a), np.abs(h[:, 1])
    else:
        rd, dd = np.sqrt(np.maximum(a, 0.0) / np.pi), np.hypot(g[:, 0], g[:, 1])
        rh, dh = np.sqrt(np.maximum(1.0 - a, 0.0) / np.pi), np.hypot(h[:, 0], h[:, 1])
    dot, hole = _edge(rd, dd, cpx), 1.0 - _edge(rh, dh, cpx)
    return dot + (hole - dot) * _smoothstep(0.4, 0.6, a)


def grain(q: np.ndarray, a: np.ndarray, cpx: float) -> np.ndarray:
    """Pixel coverage of the mezzotint screen: ink where the grain noise n is below the threshold t(a); t from the
    logistic approximation of the distribution of n, so the mean coverage follows a."""
    n = 0.6 * value_noise(q, 41) + 0.4 * value_noise(2.03 * q, 43)
    ac = np.clip(a, 0.03, 0.97)  # the logit is steep beyond; there the coverage fades linearly to 0 and 1
    t = 0.5 + NOISE_SIGMA * np.log(ac / (1.0 - ac)) / 1.702
    k = np.clip((t - n) * cpx / (NOISE_SLOPE * AA) + 0.5, 0.0, 1.0)
    k = k * np.minimum(a / 0.03, 1.0)
    return 1.0 - (1.0 - k) * np.clip((1.0 - a) / 0.03, 0.0, 1.0)


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def _tint(x: np.ndarray) -> np.ndarray:
    """Comic: flat tints 0, 25 %, 50 %, 100 % (soft steps of width 0.12)."""
    return 0.25 * _smoothstep(0.065, 0.185, x) + 0.25 * _smoothstep(0.315, 0.435, x) + 0.5 * _smoothstep(0.69, 0.81, x)


def coverages(c: np.ndarray, kind: int, paper: np.ndarray) -> np.ndarray:
    """Area share (N, 4) of the ink slots C, M, Y, K from the output c (N, 3), before dot gain."""
    n = len(c)
    a = np.zeros((n, 4))
    if kind in (0, 5):
        cmy = 1.0 - np.clip(c / paper, 0.0, 1.0)
        m = cmy.min(axis=1)
        if kind == 0:  # grey component replacement
            k = GCR * m
            a[:, :3] = (cmy - k[:, None]) / np.maximum(1.0 - k, 1e-4)[:, None]
            a[:, 3] = k
        else:  # comic: flat tints, solid black only in the darkest parts
            a[:, :3] = _tint(cmy)
            a[:, 3] = _smoothstep(0.8, 0.9, m)
    else:
        t = 1.0 - np.clip((c @ LUM) / float(paper @ LUM), 0.0, 1.0)
        if kind == 2:  # duotone: warm ink over the whole scale, black only in the shadows
            a[:, 0] = t ** 0.8
            a[:, 3] = t ** 2.2
        else:
            a[:, 3] = t
    return a


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centers in the output image. u: amount (0 = off), kind, lpi,
    dot_gain, register_um, um_per_px (like f.geo.z)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_halftone[0].x = 0
        return c
    p = pack(u)
    kind, paper = p["kind"], p["paper"]
    cpx = max(p["cell"] / float(u["um_per_px"]), 3.0)  # a screen below 3 px per cell is enlarged to 3 px
    x = np.asarray(c, np.float64)
    a = coverages(x, kind, paper)
    px = np.asarray(ctx["px"], np.float64)
    pat = np.tile(paper, (len(x), 1))
    for i in range(4):
        ink = p["ink"][i]
        solid = kind == 5 and i == 3
        ai = a[:, i] if solid else np.clip(a[:, i] + p["gain"] * 4.0 * a[:, i] * (1.0 - a[:, i]), 0.0, 1.0)
        if np.any(ai > 0.0):
            if solid:
                k = ai
            else:
                v = px / cpx + p["off"][i]
                ca, sa = np.cos(p["angle"][i]), np.sin(p["angle"][i])
                q = np.stack([ca * v[:, 0] - sa * v[:, 1], sa * v[:, 0] + ca * v[:, 1]], axis=1)
                k = grain(q, ai, cpx) if kind == 3 else spot(q, ai, cpx, kind == 4)
                k = np.where(ai > 0.0, k, 0.0)
            pat *= 1.0 - k[:, None] * (1.0 - ink)
    out = x + (pat - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
