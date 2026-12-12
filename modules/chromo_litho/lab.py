"""Lab reference of the chromolithograph (hook print.color), same computation as modules/chromo_litho/stage.glsl and
pack_chromo_litho (modules/chromo_litho/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["print_color", "stones", "PAPER", "KEY", "INKS"]

GRAIN_UM = 25.0  # asphalt grain on the film (35 mm scale)
PAPER = np.array([0.89, 0.86, 0.78])  # cream printing paper
KEY = np.array([0.82, 0.90, 1.02])  # brown-black key stone: density per channel for density 1 of the image
INKS = np.array([[1.05, 0.38, 0.06], [0.05, 0.95, 0.50], [0.01, 0.10, 1.05]])  # blue, red, yellow ink at full tone
WEIGHT = np.array([0.42, 0.53, 0.11])  # luminance density of the full inks: cleared from the key stone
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


def stones(a: np.ndarray, px: np.ndarray, upp: float, n: float) -> np.ndarray:
    """Ink demand a (N, 3) 0 … 1 → the steps of n stones per ink with a short ramp between two steps, broken up by the
    grain of the asphalt (value noise per ink)."""
    q = np.asarray(px, np.float64).reshape(-1, 2) * upp / GRAIN_UM
    r = np.stack([value_noise(q, 121 + k) for k in range(3)], axis=-1)
    g = 0.7 * min(1.0, GRAIN_UM / upp)
    v = a * n + g * (r - 0.5)
    fl = np.floor(v)
    t = np.clip((v - fl - 0.35) / 0.3, 0.0, 1.0)
    return np.clip(fl + t * t * (3.0 - 2.0 * t), 0.0, n) / n


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centres. u: amount (0 = off), tones (stones per ink,
    rounded to 1 … 4), saturation (0.5 … 4), um_per_px."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0:  # off: like mod_chromo_litho[0].x = 0
        return c
    n = float(np.floor(np.clip(u["tones"], 1.0, 4.0) + 0.5))
    s = float(np.float32(np.clip(u["saturation"], 0.5, 4.0)))
    col = np.asarray(c, np.float64)
    y = np.maximum(col @ LUMA, 1e-4)[:, None]
    x = np.maximum(-np.log10(y), 0.0)
    e = np.maximum(np.log10(y / np.maximum(col, 1e-4)), 0.0)
    a = stones(1.0 - np.exp(-s * e), ctx["px"], float(u["um_per_px"]), n)
    k = np.maximum(x - (a @ WEIGHT)[:, None], 0.0)
    out = col + (PAPER * 10.0 ** (-(k * KEY + a @ INKS)) - col) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
