"""Lab reference of the cyanotype (hook print.color), same computation as modules/cyanotype/stage.glsl and
pack_cyanotype (modules/cyanotype/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["print_color", "colors", "PAPER", "BLUE", "TEA_PAPER", "TEA_DARK", "DMAX"]

LUMA = np.array([0.2126, 0.7152, 0.0722])
DMAX = 1.4  # luminance density of the blue at Dmax over the paper (≈ 1.38)
# Linear sRGB, own choices (no measured data):
PAPER = np.array([0.94, 0.93, 0.89])  # slightly warm paper white
BLUE = np.array([0.007, 0.038, 0.141])  # Prussian blue at Dmax (sRGB ≈ 20, 55, 105)
TEA_PAPER = np.array([0.85, 0.76, 0.58])  # tannin-stained paper (cream)
TEA_DARK = np.array([0.045, 0.028, 0.042])  # tea-toned Dmax (purple-brown black)


def colors(tea: float) -> tuple[np.ndarray, np.ndarray]:
    """Paper and log2(blue / paper) per channel, both mixed toward the tea-toned colors with tea (like pack_cyanotype)."""
    paper = PAPER + (TEA_PAPER - PAPER) * tea
    blue = BLUE + (TEA_DARK - BLUE) * tea
    return paper, np.log2(blue / paper)


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (unused). u: amount (0 … 1, 0 = off), contrast (0.5 … 2), tea (0 … 1).

    x = max(−log10 Y, 0), s = 1 − exp(−contrast / DMAX · x), print = paper · (blue / paper)^s, mixed with amount.
    """
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_cyanotype[0].x = 0
        return c
    k = float(np.clip(u["contrast"], 0.5, 2.0)) / DMAX
    paper, lg = colors(float(np.clip(u["tea"], 0.0, 1.0)))
    x = np.asarray(c, np.float64)
    y = np.maximum(x @ LUMA, 1e-4)
    s = (1.0 - np.exp(-k * np.maximum(-np.log10(y), 0.0)))[..., None]
    cy = paper * np.exp2(s * lg)
    out = x + (cy - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
