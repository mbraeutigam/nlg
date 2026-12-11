"""Lab reference of the screen print (hooks scene.light and aging.color), same computation as
modules/screen_print/stage.glsl and pack_screen_print (modules/screen_print/engine.cpp). scene.light samples the scene
at the shifted stencils and hands the luminance ratios to aging.color through modkit.frame_prepass (docs/46 §7.7)."""

from __future__ import annotations

import numpy as np

from nlglab import modkit
from nlglab.scene_sample import aspect, scene_at

__all__ = ["scene_light", "aging_color", "pack", "hsl_linear", "value_noise", "PAPER"]

PAPER = np.array([0.88, 0.87, 0.84])
SAT = 0.75
LIGHT = {2: (0.62, 0.30), 3: (0.70, 0.48, 0.28)}  # HSL lightness of the inks by rank
DIR = np.array([[0.8, 0.6], [-0.6, 0.8]])  # register direction of stencils 2 and 3
OPACITY = 0.92
MOTTLE = 0.15
MOTTLE_UM = 1200.0
MESH = 0.06
MESH_UM = 16.6
LUM = np.array([0.2126, 0.7152, 0.0722])
MASK = 0xFFFFFFFF
KEY = "screen_print"


def _decode(v: float) -> float:
    return v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4


def hsl_linear(hue_deg: float, light: float) -> np.ndarray:
    """Ink colour in linear sRGB from HSL (saturation 0.75), like screen_print_hsl in engine.cpp."""
    h = (hue_deg % 360.0) / 60.0
    c = (1.0 - abs(2.0 * light - 1.0)) * SAT
    x = c * (1.0 - abs(h % 2.0 - 1.0))
    m = light - 0.5 * c
    rgb = [(c, x, 0.0), (x, c, 0.0), (0.0, c, x), (0.0, x, c), (x, 0.0, c), (c, 0.0, x)][min(int(h), 5)]
    return np.array([_decode(v + m) for v in rgb])


def pack(u: dict) -> dict:
    """Values of pack_screen_print: n, softness, offsets (2, 2) as a fraction of the long side, inks (n, 3) and
    thresholds (n,)."""
    n = 3 if float(np.clip(u.get("inks", 2.0), 2.0, 3.0)) > 2.5 else 2
    reg = float(np.clip(u.get("register_um", 60.0), 0.0, 400.0)) / 36000.0
    hues = [float(np.clip(u.get(f"hue_{k}", d), 0.0, 360.0)) for k, d in (("first", 45.0), ("second", 205.0), ("third", 350.0))]
    return {"n": n, "soft": max(float(np.clip(u.get("softness", 0.02), 0.0, 0.2)), 0.005), "off": DIR * reg,
            "ink": np.array([hsl_linear(hues[k], LIGHT[n][k]) for k in range(n)]),
            "t": np.array([1.0 - (k + 1) / (n + 1) for k in range(n)])}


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


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) unchanged. Stores ρ_k = Y(p − d_k) / Y(p) of stencils 2 and 3 (N, 2) for aging_color. u: amount,
    inks, register_um, width, height, scene (unshifted scene for sampling)."""
    if not float(np.clip(u["amount"], 0.0, 1.0)) > 0.0:
        return xyz
    p = pack(u)
    pos = np.asarray(ctx["p"], np.float64)
    scene, asp = u["scene"], aspect(u)

    def make():
        y0 = np.maximum(scene_at(scene, pos)[..., 1], 1e-6)
        r2 = np.clip(scene_at(scene, pos - p["off"][0] / asp)[..., 1] / y0, 0.0, 64.0)
        r3 = np.clip(scene_at(scene, pos - p["off"][1] / asp)[..., 1] / y0, 0.0, 64.0) if p["n"] == 3 else np.ones_like(y0)
        return np.stack([r2, r3], axis=-1).reshape(-1, 2)

    modkit.frame_prepass(u, KEY, make)
    return xyz


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centers. u: amount (0 = off), inks, hue_first … hue_third,
    register_um, softness, um_per_px (like f.geo.z); the ratios of scene_light (none: all 1, no register error)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_screen_print[0].x = 0
        return c
    p = pack(u)
    x = np.asarray(c, np.float64)
    ratio = modkit.frame_prepass(u, KEY, lambda: np.ones((len(x), 2)))
    y = np.maximum(x @ LUM, 0.0)
    um = np.asarray(ctx["px"], np.float64) * float(u["um_per_px"])
    wm = MESH * float(_smoothstep(1.5, 3.0, MESH_UM / float(u["um_per_px"])))
    mesh = wm * np.cos(6.2831853 * um[:, 0] / MESH_UM) * np.cos(6.2831853 * um[:, 1] / MESH_UM)
    o = np.tile(PAPER, (len(x), 1))
    s = p["soft"]
    for k in range(p["n"]):
        yk = y * (1.0 if k == 0 else ratio[:, k - 1])
        v = 1.16 * np.power(yk, 1.0 / 3.0) - 0.16
        cov = 1.0 - _smoothstep(p["t"][k] - s, p["t"][k] + s, v)
        mottle = MOTTLE * (value_noise(um / MOTTLE_UM, 61 + k) - 0.5)
        layer = np.clip(OPACITY * (1.0 + mottle + mesh), 0.0, 1.0)
        o = o + (p["ink"][k] - o) * (cov * layer)[:, None]
    out = x + (o - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
