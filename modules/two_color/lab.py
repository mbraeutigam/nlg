"""Lab reference of the two-color film (hook print.color), same computation as modules/two_color/stage.glsl and
pack_two_color (modules/two_color/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["print_color", "BLUE_SHARE", "K_RO", "K_BG", "BALANCE_D"]

BLUE_SHARE = 0.3  # share of blue in the blue-green record (the filter passes the blue-green end of the blue band)
# Absorption per channel (linear sRGB) of the two dyes, own choices (README); K_RO + K_BG = 1 keeps grays neutral
K_RO = np.array([0.05, 0.80, 0.90])  # red-orange dye: absorbs green and blue, transmits red
K_BG = np.array([0.95, 0.20, 0.10])  # blue-green dye: absorbs red, a little green
BALANCE_D = 0.15  # density shift of each dye at balance ±1


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (unused). u: amount (0 … 1, 0 = off), balance (−1 … 1).

    r = c.r, g = mix(c.g, c.b, BLUE_SHARE); D_ro = max(−log10 g + b, 0), D_bg = max(−log10 r − b, 0),
    b = BALANCE_D · balance; print = 10^(−D_ro · K_RO − D_bg · K_BG), mixed with amount.
    """
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0:  # off: like mod_two_color[0].x = 0
        return c
    b = float(np.float32(BALANCE_D) * np.float32(np.clip(u["balance"], -1.0, 1.0)))
    x = np.asarray(c, np.float64)
    r = np.maximum(x[..., 0], 1e-4)
    g = np.maximum(x[..., 1] + (x[..., 2] - x[..., 1]) * BLUE_SHARE, 1e-4)
    d_ro = np.maximum(-np.log10(g) + b, 0.0)[..., None]
    d_bg = np.maximum(-np.log10(r) - b, 0.0)[..., None]
    pr = 10.0 ** -(d_ro * K_RO + d_bg * K_BG)
    out = x + (pr - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
