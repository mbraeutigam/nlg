"""Lab reference of the instant image transfer (hooks scene.light and aging.color), same computation as
modules/image_transfer/stage.glsl and pack_image_transfer (modules/image_transfer/engine.cpp). scene.light averages the
scene around the point and hands the ratio to aging.color through modkit.frame_prepass (docs/46 §7.7)."""

from __future__ import annotations

import numpy as np

from nlglab import modkit
from nlglab.scene_sample import XYZ_TO_SRGB, aspect, scene_at

__all__ = ["scene_light", "aging_color", "contact", "PAPER", "RATE"]

PAPER = np.array([0.90, 0.88, 0.82])  # watercolour paper
RATE = np.array([0.78, 0.74, 0.60])  # share of the dyes cyan, magenta, yellow that reaches the paper
FIBRE_UM = 120.0  # fibre structure of the paper on the film (35 mm scale)
BLEED_UM = 600.0  # radius of the bleeding at bleed = 1
MASK = 0xFFFFFFFF
KEY = "image_transfer"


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
    """value_noise of the core: 0 … 1, smooth interpolation between the grid points of rand_cell; q (N, 2)."""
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


def dither(px: np.ndarray) -> np.ndarray:
    """R2 dither 0 … 1 from the integer pixel position, bit-identical to r2_dither of the core (uint mod 2^32)."""
    ip = np.floor(np.asarray(px, np.float64)).astype(np.uint64)
    j = (ip[..., 0] * np.uint64(3242174889) + ip[..., 1] * np.uint64(2447445413)) & np.uint64(MASK)
    return (j >> np.uint64(8)).astype(np.float64) / 16777216.0


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def contact(um: np.ndarray, dropout: float) -> np.ndarray:
    """Share (N,) of the dye that finds paper at the positions um (N, 2): 1 = contact, 0 = bare patch."""
    n = 0.65 * value_noise(um / 1800.0, 131) + 0.35 * value_noise(um / 220.0, 132)
    t = float(np.float32(1.0) - np.float32(0.6) * np.float32(np.clip(dropout, 0.0, 1.0)))
    return 1.0 - _smoothstep(t - 0.06, t + 0.06, n)


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) unchanged. Stores ρ (N, 3) = mean of the scene around the point / scene at the point, linear sRGB,
    for aging_color. u: amount, bleed, width, height, scene (unshifted scene)."""
    if not float(np.clip(u["amount"], 0.0, 1.0)) > 0.0:
        return xyz
    r = BLEED_UM * float(np.float32(np.clip(u["bleed"], 0.0, 1.0))) / (36000.0 * aspect(u))
    p = np.asarray(ctx["p"], np.float64)
    scene = u["scene"]

    def rgb(q):
        return np.maximum(scene_at(scene, q) @ XYZ_TO_SRGB.T, 0.0)

    def make():
        c0 = rgb(p)
        total = c0.copy()
        j = dither(ctx["px"])
        for i in range(12):
            ring = i // 6
            a = 1.04719755 * (i % 6 + j + 0.5 * ring)
            total += rgb(p + (np.sqrt(0.5 * (ring + j)))[..., None] * r * np.stack([np.cos(a), np.sin(a)], axis=-1))
        return np.clip((total / 13.0 + 0.002) / (c0 + 0.002), 0.0, 64.0).reshape(-1, 3)

    modkit.frame_prepass(u, KEY, make)
    return xyz


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centres. u: amount (0 = off), bleed, dropout, um_per_px; the
    ratio of scene_light (none: 1, no bleeding)."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0:  # off: like mod_image_transfer[0].x = 0
        return c
    w = 0.7 * float(np.float32(np.clip(u["bleed"], 0.0, 1.0)))  # share of the dye that spreads
    upp = float(u["um_per_px"])
    col = np.asarray(c, np.float64)
    rho = modkit.frame_prepass(u, KEY, lambda: np.ones_like(col))
    cb = np.clip(col * (1.0 - w + w * rho), 10.0 ** -2.5, 1.0)
    um = np.asarray(ctx["px"], np.float64).reshape(-1, 2) * upp
    fibre = 1.0 + 0.2 * min(1.0, FIBRE_UM / upp) * (2.0 * value_noise(um / FIBRE_UM, 133) - 1.0)
    dye = fibre * contact(um, u["dropout"])
    pr = PAPER * cb ** (RATE * dye[:, None])
    out = col + (pr - col) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
