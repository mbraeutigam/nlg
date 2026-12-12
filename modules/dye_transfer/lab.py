"""Lab reference of the dye transfer (hook print.color), same computation as modules/dye_transfer/stage.glsl and
pack_dye_transfer (modules/dye_transfer/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["print_color", "PAPER", "DYES", "DMAX", "MID"]

MID = 0.745  # density of middle grey (Y 0.18): pivot of the matrix contrast
DMAX = 3.2  # largest dye density of one matrix
PAPER = np.array([0.93, 0.93, 0.91])  # glossy mordanted paper
# Share of the dyes cyan, magenta, yellow (rows) in the density of the channels r, g, b; every channel sums to 1
DYES = np.array([[0.94, 0.10, 0.04], [0.05, 0.86, 0.12], [0.01, 0.04, 0.84]])


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (unused). u: amount (0 = off), contrast (0.8 … 1.6), saturation
    (1 … 2.5). Densities of the three records → matrix contrast around MID → gain of the differences → dyes."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0:  # off: like mod_dye_transfer[0].x = 0
        return c
    k = float(np.float32(np.clip(u["contrast"], 0.8, 1.6)))
    s = float(np.float32(np.clip(u["saturation"], 1.0, 2.5)))
    col = np.asarray(c, np.float64)
    x = MID + k * (-np.log10(np.maximum(col, 0.002)) - MID)
    m = x.mean(axis=-1, keepdims=True)
    d = np.clip(m + s * (x - m), 0.0, DMAX)
    out = col + (PAPER * 10.0 ** (-(d @ DYES)) - col) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
