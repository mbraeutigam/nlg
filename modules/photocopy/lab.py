"""Lab reference of the photocopy (hook aging.color), same computation as modules/photocopy/stage.glsl and
pack_photocopy (modules/photocopy/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["aging_color", "toner", "value_noise", "PAPER", "TONER"]

PAPER = 0.88  # copy paper
TONER = 0.025  # black toner, density 1.5 over the paper
BIAS = 0.15  # developer bias as a share of the full charge
GRAIN_UM = 20.0  # toner grain on the film (35 mm scale)
LUMA = np.array([0.2126, 0.7152, 0.0722])
MASK = 0xFFFFFFFF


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


def toner(y: np.ndarray, px: np.ndarray, upp: float, contrast: float, streaks: float) -> np.ndarray:
    """Toner coverage a (N,) for the luminance y (N,) of the original at the pixel centers px (N, 2)."""
    m = np.maximum(np.exp(-6.0 * y) - BIAS, 0.0) / (1.0 - BIAS)
    um = np.asarray(px, np.float64).reshape(-1, 2) * upp
    half = np.full(len(um), 0.5)
    n1 = value_noise(np.stack([um[:, 0] / 150.0, half], axis=-1), 71)
    n2 = value_noise(np.stack([um[:, 0] / 3000.0, half], axis=-1), 72)
    m = m + streaks * (0.15 * _smoothstep(0.78, 0.92, n1) + 0.03 * n2)
    g = 0.5 * min(1.0, GRAIN_UM / upp)
    n3 = value_noise(um / GRAIN_UM, 73)
    return 1.0 - np.exp(-3.0 * contrast * m * (1.0 + g * (2.0 * n3 - 1.0)))


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centers in the output image. u: amount (0 = off), contrast
    (1 … 4), streaks (0 … 1), um_per_px. Copy = PAPER + (TONER − PAPER) · a, mixed with amount."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0:  # off: like mod_photocopy[0].x = 0
        return c
    contrast = float(np.float32(np.clip(u["contrast"], 1.0, 4.0)))
    streaks = float(np.float32(np.clip(u["streaks"], 0.0, 1.0)))
    x = np.asarray(c, np.float64)
    a = toner(np.maximum(x @ LUMA, 0.0), ctx["px"], float(u["um_per_px"]), contrast, streaks)
    o = PAPER + (TONER - PAPER) * a
    out = x + (o[:, None] - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
