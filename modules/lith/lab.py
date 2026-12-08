"""Lab reference of the lith print (hook print.color), same computation as modules/lith/stage.glsl and pack_lith
(modules/lith/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["print_color", "lith_density", "PEACH", "SHADOW"]

LUMA = np.array([0.2126, 0.7152, 0.0722])
PEACH = np.array([1.18, 0.95, 0.84])  # warm highlights (fine colloidal silver), luminance ≈ 1
SHADOW = np.array([1.10, 0.98, 0.90])  # brownish black, luminance ≈ 1


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def lith_density(d: np.ndarray, contrast: float) -> np.ndarray:
    """Density after infectious development: D' = g·D + k·max(D, 0)², g = 1 − 0.25·contrast, k = 0.6·contrast."""
    dp = np.maximum(d, 0.0)
    return (1.0 - 0.25 * contrast) * d + 0.6 * contrast * dp * dp


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (unused). u: amount (0 … 1, 0 = off), contrast (0 … 2), warmth (0 … 1)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_lith[0].x = 0
        return c
    contrast = float(np.clip(u["contrast"], 0.0, 2.0))
    warmth = float(np.clip(u["warmth"], 0.0, 1.0))
    x = np.asarray(c, np.float64)
    y = np.maximum(x @ LUMA, 1e-4)
    d2 = lith_density(-np.log10(y), contrast)
    h = (1.0 - _smoothstep(0.2, 1.6, d2))[..., None]
    tint = 1.0 + (SHADOW + (PEACH - SHADOW) * h - 1.0) * warmth
    out = x + ((10.0 ** -d2)[..., None] * tint - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
