"""Lab reference of the hand colouring (hooks scene.light and print.color), same computation as
modules/hand_color/stage.glsl and pack_hand_color (modules/hand_color/engine.cpp). scene.light samples the scene colour
on a coarse grid and hands the paint transmission T0 to print.color through modkit.frame_prepass (docs/46 §7.7)."""

from __future__ import annotations

import numpy as np

from nlglab import modkit
from nlglab.scene_sample import XYZ_TO_SRGB, aspect, scene_at

__all__ = ["scene_light", "print_color", "paint_t0", "value_noise", "CELL_UM", "SURFACE"]

CELL_UM = 1200.0  # grid of the paint field on the film (strong low-pass)
TAP = 0.35  # taps of a grid corner at ± 0.35 cell
NOISE_UM = 4000.0  # cells of the bleed noise
EPS = 0.005  # dark scene parts give a neutral paint
SURFACE = 0.04  # uncoloured surface reflection of the paint layer
LUM = np.array([0.2126, 0.7152, 0.0722])
MASK = 0xFFFFFFFF
KEY = "hand_color"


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


def paint_t0(scene: np.ndarray, pos: np.ndarray, asp: np.ndarray, bleed_um: float) -> np.ndarray:
    """Transmission T0 (N, 3) of the paint at the uv positions pos (N, 2): scene colour on the 1.2 mm grid (5 taps per
    corner, smooth blend), lookup moved by bleed_um along value noise, then (rgb + ε) / (max(rgb) + ε)."""
    to_uv = 1.0 / (36000.0 * asp)
    q = pos * asp * 36000.0
    qn = q / NOISE_UM
    q = q + bleed_um * np.stack([2.0 * value_noise(qn, 71) - 1.0, 2.0 * value_noise(qn, 72) - 1.0], axis=-1)
    g = q / CELL_UM
    i = np.floor(g)
    t = g - i
    t = t * t * (3.0 - 2.0 * t)
    o = TAP * CELL_UM
    taps = np.array([[0.0, 0.0], [o, 0.0], [-o, 0.0], [0.0, o], [0.0, -o]])

    def corner(k):
        c = k * CELL_UM
        return sum(scene_at(scene, (c + d) * to_uv) for d in taps) * 0.2

    a, b = corner(i), corner(i + [1.0, 0.0])
    c, d = corner(i + [0.0, 1.0]), corner(i + [1.0, 1.0])
    tx, ty = t[:, :1], t[:, 1:]
    ab = a + (b - a) * tx
    cd = c + (d - c) * tx
    m = ab + (cd - ab) * ty
    rgb = np.maximum(m @ XYZ_TO_SRGB.T, 0.0)
    return (rgb + EPS) / (rgb.max(axis=1, keepdims=True) + EPS)


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) unchanged. Stores the paint transmission T0 (N, 3) for print_color. u: amount, bleed_mm, width,
    height, scene (unshifted scene for sampling)."""
    if not float(np.clip(u["amount"], 0.0, 1.0)) > 0.0:
        return xyz
    pos = np.asarray(ctx["p"], np.float64).reshape(-1, 2)
    bleed_um = 1000.0 * float(np.clip(u.get("bleed_mm", 1.0), 0.0, 3.0))
    modkit.frame_prepass(u, KEY, lambda: paint_t0(u["scene"], pos, aspect(u), bleed_um))
    return xyz


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB). u: amount (0 = off), saturation; T0 of scene_light (none: no tint). Glaze
    c · mix(1, T0^saturation, w), w = amount · clamp(1 − Rs / Y, 0, 1)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_hand_color[0].x = 0
        return c
    x = np.asarray(c, np.float64)
    t0 = modkit.frame_prepass(u, KEY, lambda: np.ones((len(x), 3)))
    sat = float(np.clip(u.get("saturation", 0.3), 0.0, 1.0))
    y = x @ LUM
    w = amount * np.clip(1.0 - SURFACE / np.maximum(y, 1e-6), 0.0, 1.0)
    paint = np.power(t0, sat)
    out = x * (1.0 + (paint - 1.0) * w[:, None])
    return out.astype(np.result_type(c, np.float32), copy=False)
