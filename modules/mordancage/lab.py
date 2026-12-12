"""Lab reference of the mordançage (hooks scene.light and print.color), same computation as
modules/mordancage/stage.glsl and pack_mordancage (modules/mordancage/engine.cpp). scene.light reads the scene at the
place a veil came from and hands the ratio to print.color through modkit.frame_prepass (docs/46 §7.7)."""

from __future__ import annotations

import numpy as np

from nlglab import modkit
from nlglab.scene_sample import aspect, scene_at

__all__ = ["scene_light", "print_color", "drift", "PAPER", "TONE"]

PAPER = np.array([0.88, 0.86, 0.81])  # bare fibre paper (own choice, README)
TONE = np.array([0.93, 1.0, 1.10])  # warm-black veils: density per channel relative to green
LUMA = np.array([0.2126, 0.7152, 0.0722])
MASK = 0xFFFFFFFF
KEY = "mordancage"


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


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def _um(u: dict, name: str, lo: float, hi: float) -> float:
    return float(np.float32(1000.0) * np.float32(np.clip(u[name], lo, hi)))


def drift(um: np.ndarray, veil_um: float, shift_um: float) -> np.ndarray:
    """Drift (N, 2) in µm of the veil at the positions um (N, 2) on the film: two octaves of value noise per axis."""
    q = um / veil_um
    n = np.stack([value_noise(q, 111), value_noise(q, 112)], axis=-1) * 2.0 - 1.0
    n += 0.35 * (np.stack([value_noise(6.0 * q, 113), value_noise(6.0 * q, 114)], axis=-1) * 2.0 - 1.0)
    return shift_um * n


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) unchanged. Stores ρ (N,) = scene luminance at the drifted place / at the point for print_color.
    ctx: p, px (h, w, 2). u: amount, shift_mm, veil_mm, um_per_px, width, height, scene (unshifted scene)."""
    if not float(np.clip(u["amount"], 0.0, 1.0)) > 0.0:
        return xyz
    p = np.asarray(ctx["p"], np.float64)
    um = np.asarray(ctx["px"], np.float64).reshape(-1, 2) * float(u["um_per_px"])
    scene = u["scene"]

    def make():
        d = drift(um, _um(u, "veil_mm", 0.5, 6.0), _um(u, "shift_mm", 0.0, 2.0)).reshape(p.shape)
        y0 = np.maximum(scene_at(scene, p)[..., 1], 0.0) + 0.002
        y1 = np.maximum(scene_at(scene, p + d / (36000.0 * aspect(u)))[..., 1], 0.0) + 0.002
        return np.clip(y1 / y0, 1e-3, 1e3).reshape(-1)

    modkit.frame_prepass(u, KEY, make)
    return xyz


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centres. u: amount (0 = off), lift (0 … 1), veil_mm,
    um_per_px; the ratio of scene_light (none: 1, no drift). D = x · (1 − l(x)) + 0.9 · x_v · l(x_v)."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0:  # off: like mod_mordancage[0].x = 0
        return c
    x0 = float(np.float32(1.3) - np.float32(1.1) * np.float32(np.clip(u["lift"], 0.0, 1.0)))
    col = np.asarray(c, np.float64)
    rho = modkit.frame_prepass(u, KEY, lambda: np.ones(len(col)))
    y = np.maximum(col @ LUMA, 1e-4)
    x = np.clip(-np.log10(y), 0.0, 2.0)
    xv = np.clip(-np.log10(y * rho), 0.0, 2.0)
    um = np.asarray(ctx["px"], np.float64).reshape(-1, 2) * float(u["um_per_px"])
    m = _smoothstep(0.3, 0.45, value_noise(um / (1.5 * _um(u, "veil_mm", 0.5, 6.0)), 115))
    d = x * (1.0 - m * _smoothstep(x0, x0 + 0.6, x)) + 0.9 * xv * m * _smoothstep(x0, x0 + 0.6, xv)
    pr = PAPER * 10.0 ** (-d[:, None] * TONE)
    out = col + (pr - col) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
