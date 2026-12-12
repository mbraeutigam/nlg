"""Lab reference of the alternative print (hook print.color), same computation as modules/alt_print/stage.glsl and
pack_alt_print (modules/alt_print/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["print_color", "colors", "dmax", "KINDS", "PAPER", "METAL"]

LUMA = np.array([0.2126, 0.7152, 0.0722])
KINDS = ("platinum", "palladium", "salt", "vandyke", "kallitype", "chrysotype", "albumen", "lumen")  # kind 0 … 7
# Linear sRGB, own choices (README, no measured data): natural paper without optical brightener, slightly warm; the
# albumen layer yellowed with age; a modern gelatin paper for the lumen print
PAPER = np.array([
    [0.92, 0.90, 0.84], [0.92, 0.90, 0.84], [0.92, 0.89, 0.81],
    [0.91, 0.88, 0.80], [0.92, 0.90, 0.83], [0.92, 0.90, 0.85], [0.90, 0.85, 0.68], [0.92, 0.91, 0.89]])
# Metal (or silver, gold) at Dmax: luminance density over the paper 1.51, 1.39, 1.28, 1.57, 1.69, 1.33, 1.79, 0.97
METAL = np.array([
    [0.026, 0.028, 0.034], [0.050, 0.034, 0.022], [0.085, 0.038, 0.022],
    [0.040, 0.020, 0.010], [0.026, 0.017, 0.011], [0.070, 0.030, 0.085], [0.022, 0.011, 0.016],
    [0.19, 0.07, 0.10]])


def dmax() -> np.ndarray:
    """Luminance density of the metal at Dmax over the paper per process: log10(Y_paper / Y_metal), in float32 like
    alt_print_dmax in pack_alt_print."""
    luma = LUMA.astype(np.float32)
    return np.log10((PAPER.astype(np.float32) @ luma) / (METAL.astype(np.float32) @ luma)).astype(np.float64)


def colors(kind: float) -> tuple[np.ndarray, np.ndarray, float]:
    """Paper, log2(metal / paper) per channel and Dmax for kind 0 … 7; a fractional kind mixes the two neighbouring
    processes linearly (like pack_alt_print)."""
    t = float(np.clip(kind, 0.0, len(KINDS) - 1.0))
    a = min(int(np.floor(t)), len(KINDS) - 2)
    w = t - a
    lg = np.log2(METAL / PAPER)
    d = dmax()
    return (PAPER[a] + (PAPER[a + 1] - PAPER[a]) * w, lg[a] + (lg[a + 1] - lg[a]) * w,
            float(d[a] + (d[a + 1] - d[a]) * w))


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (unused). u: amount (0 … 1, 0 = off), kind (0 … 7), contrast (0.5 … 2).

    x = max(−log10 Y, 0), s = 1 − exp(−contrast / Dmax · x), print = paper · (metal / paper)^s, mixed with amount.
    """
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_alt_print[0].x = 0
        return c
    paper, lg, d = colors(float(u["kind"]))
    k = float(np.clip(u["contrast"], 0.5, 2.0)) / d
    x = np.asarray(c, np.float64)
    y = np.maximum(x @ LUMA, 1e-4)
    s = (1.0 - np.exp(-k * np.maximum(-np.log10(y), 0.0)))[..., None]
    pr = paper * np.exp2(s * lg)
    out = x + (pr - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
