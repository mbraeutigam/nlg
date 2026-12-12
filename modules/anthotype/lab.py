"""Lab reference of the anthotype (hook print.color), same computation as modules/anthotype/stage.glsl and
pack_anthotype (modules/anthotype/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["print_color", "colors", "KINDS", "PAPER", "DYE"]

LUMA = np.array([0.2126, 0.7152, 0.0722])
KINDS = ("beetroot", "turmeric", "spinach", "blueberry", "diazo")  # kind 0 … 4
# Linear sRGB, own choices (README, no measured data): watercolour paper without optical brightener (diazo: coated
# copy paper); reflectance of the full dye layer on that paper
PAPER = np.array([[0.88, 0.86, 0.80], [0.88, 0.86, 0.80], [0.88, 0.86, 0.80], [0.88, 0.86, 0.80],
                  [0.87, 0.87, 0.85]])
DYE = np.array([[0.40, 0.10, 0.20], [0.62, 0.42, 0.04], [0.12, 0.22, 0.05], [0.20, 0.09, 0.32],
                [0.07, 0.045, 0.22]])


def colors(kind: float) -> tuple[np.ndarray, np.ndarray]:
    """Paper and log2(dye / paper) per channel for kind 0 … n − 1; a fractional kind mixes the two neighbouring dyes
    linearly (like pack_anthotype)."""
    t = float(np.clip(kind, 0.0, len(KINDS) - 1.0))
    a = min(int(np.floor(t)), len(KINDS) - 1)
    b = min(a + 1, len(KINDS) - 1)
    w = t - a
    lg = np.log2(DYE / PAPER)
    return PAPER[a] + (PAPER[b] - PAPER[a]) * w, lg[a] + (lg[b] - lg[a]) * w


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (unused). u: amount (0 … 1, 0 = off), kind, sun (1 … 12).

    s = exp(−sun · Y) (surviving dye under the positive), print = paper · (dye / paper)^s, mixed with amount.
    """
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_anthotype[0].x = 0
        return c
    paper, lg = colors(float(u["kind"]))
    sun = float(np.float32(np.clip(u["sun"], 1.0, 12.0)))
    x = np.asarray(c, np.float64)
    y = np.maximum(x @ LUMA, 0.0)
    s = np.exp(-sun * y)[..., None]
    pr = paper * np.exp2(s * lg)
    out = x + (pr - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
