"""Lab reference of the gum print (hook print.color), same computation as modules/gum_print/stage.glsl and
pack_gum_print (modules/gum_print/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["print_color", "pack", "hsl_linear", "value_noise", "PAPER"]

PAPER = np.array([0.86, 0.85, 0.80])  # watercolour paper without optical brightener
# HSL (saturation, lightness) of the coats by rank for 1, 2, 3 coats; key 0: bromoil ink, key -1: carbon tissue
COATS = {1: ((0.55, 0.25),), 2: ((0.60, 0.50), (0.50, 0.36)), 3: ((0.60, 0.60), (0.50, 0.46), (0.40, 0.38)),
         0: ((0.35, 0.12),), -1: ((0.45, 0.05),)}
CARBON_RANGE = 2.2  # density of the positive that gives the full pigment layer of the carbon print
CARBON_EXTRA = 0.25  # each further tissue in register adds 0.25 · tone² (multiple carbon: deeper shadows)
ALONG_UM, ACROSS_UM = 6000.0, 600.0
BRISTLE_ALONG_UM, BRISTLE_ACROSS_UM = 2000.0, 120.0
EDGE = 0.25
LAYER = 0.6
BRISTLE = 0.5
GRAIN_UM = 40.0
GRAIN = 0.4
LUM = np.array([0.2126, 0.7152, 0.0722])
MASK = 0xFFFFFFFF


def _decode(v: float) -> float:
    return v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4


def hsl_linear(hue_deg: float, sat: float, light: float) -> np.ndarray:
    """Pigment colour in linear sRGB from HSL, like gum_print_hsl in engine.cpp (without the log2)."""
    h = (hue_deg % 360.0) / 60.0
    c = (1.0 - abs(2.0 * light - 1.0)) * sat
    x = c * (1.0 - abs(h % 2.0 - 1.0))
    m = light - 0.5 * c
    rgb = [(c, x, 0.0), (x, c, 0.0), (0.0, c, x), (0.0, x, c), (x, 0.0, c), (c, 0.0, x)][min(int(h), 5)]
    return np.array([_decode(v + m) for v in rgb])


def pack(u: dict) -> dict:
    """Values of pack_gum_print: mode (0 gum bichromate, 1 bromoil for kind in (0.5, 1.5], 2 carbon above 1.5),
    n = round(c), brush (0 for carbon), direction (cos, sin), half width w = 0.5 / (c + 1), log2 transmission (n, 3)
    and thresholds 1 − (k + 1) / (c + 1) (n,); c = coats (unrounded), 1 for bromoil and carbon. extra = 0.25 · (coats − 1)
    for carbon (further tissues in register), else 0."""
    kind = float(np.clip(u.get("kind", 0.0), 0.0, 2.0))
    mode = 2 if kind > 1.5 else 1 if kind > 0.5 else 0
    bromoil, carbon = mode == 1, mode == 2
    cf = 1.0 if mode else float(np.clip(u.get("coats", 2.0), 1.0, 3.0))
    n = int(np.floor(cf + 0.5))
    hue = float(np.clip(u.get("pigment", 20.0), 0.0, 360.0))
    a = float(np.clip(u.get("angle_deg", 30.0), 0.0, 180.0)) * np.pi / 180.0
    coats = COATS[-1 if carbon else 0 if bromoil else n]
    return {"bromoil": bromoil, "carbon": carbon, "n": n,
            "brush": 0.0 if carbon else float(np.clip(u.get("brush", 0.5), 0.0, 1.0)),
            "dir": (np.cos(a), np.sin(a)), "w": 0.5 / (cf + 1.0),
            "lt": np.array([np.log2(hsl_linear(hue, sa, li)) for sa, li in coats]),
            "t": np.array([1.0 - (k + 1) / (cf + 1.0) for k in range(n)]),
            "extra": CARBON_EXTRA * (float(np.clip(u.get("coats", 2.0), 1.0, 3.0)) - 1.0) if carbon else 0.0}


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


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centers. u: amount (0 = off), kind (0 gum bichromate,
    1 bromoil, 2 carbon), coats (1 … 3), pigment (hue), brush (0 … 1), angle_deg, um_per_px (like f.geo.z)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_gum_print[0].x = 0
        return c
    p = pack(u)
    x = np.asarray(c, np.float64)
    y = np.maximum(x @ LUM, 0.0)
    v = 1.16 * np.power(y, 1.0 / 3.0) - 0.16
    upp = float(u["um_per_px"])
    um = np.asarray(ctx["px"], np.float64) * upp
    dc, ds = p["dir"]
    q = np.stack([dc * um[:, 0] + ds * um[:, 1], dc * um[:, 1] - ds * um[:, 0]], axis=-1)
    brush = p["brush"]
    wb = float(_smoothstep(1.5, 3.0, BRISTLE_ACROSS_UM / upp))
    wg = float(_smoothstep(1.0, 2.0, GRAIN_UM / upp))
    lt = np.zeros_like(x)
    for k in range(p["n"]):
        s = value_noise(q / [ALONG_UM, ACROSS_UM], 71 + k) - 0.5
        b = wb * (value_noise(q / [BRISTLE_ALONG_UM, BRISTLE_ACROSS_UM], 75 + k) - 0.5)
        if p["carbon"]:
            tone = np.clip(np.maximum(-np.log10(np.maximum(y, 1e-4)), 0.0) / CARBON_RANGE, 0.0, 1.0)
            tone = tone + p["extra"] * tone * tone
        elif p["bromoil"]:
            a = np.clip(1.0 - v + EDGE * brush * s, 0.0, 1.0)
            g = value_noise(um / GRAIN_UM, 81)
            tone = np.clip(a * (1.0 + wg * GRAIN * (2.0 * g - 1.0)), 0.0, 1.0)
        else:
            tone = 1.0 - _smoothstep(p["t"][k] - p["w"], p["t"][k] + p["w"], v + EDGE * brush * s)
        layer = np.maximum(1.0 + brush * (LAYER * s + BRISTLE * b), 0.0)
        lt += (tone * layer)[:, None] * p["lt"][k]
    o = PAPER * np.exp2(lt)
    out = x + (o - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
