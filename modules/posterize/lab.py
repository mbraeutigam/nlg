"""Lab reference of the tone separation (hook print.color), same computation as modules/posterize/stage.glsl and
pack_posterize (modules/posterize/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["print_color", "pack", "X0", "X1", "RANGE"]

X0, X1 = 0.15, 1.35  # the separations cut the density of the positive between X0 and X1 (middle grey at 0.74)
RANGE = 1.8  # print density of the darkest tone


def pack(u: dict) -> dict:
    """Values of pack_posterize: n = round(tones), L = RANGE / (n − 1), σ = 0.06 + 0.2 · soft · L, thresholds
    t_k = X0 + (k + 1) · (X1 − X0) / n, k = 0 … n − 2."""
    n = int(np.floor(float(np.clip(u.get("tones", 3.0), 2.0, 4.0)) + 0.5))
    level = RANGE / (n - 1)
    soft = float(np.clip(u.get("soft", 0.3), 0.0, 1.0))
    dt = (X1 - X0) / n
    return {"n": n, "level": level, "sigma": 0.06 + 0.2 * soft * level,
            "t": np.array([X0 + (k + 1) * dt for k in range(n - 1)])}


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (unused). u: amount (0 = off), tones (2 … 4), soft (0 … 1).

    Per channel x = max(−log10 c, 0), D = L · Σ_k 1 / (1 + exp(−(x − t_k) / σ)), print = 10^−D, mixed with amount.
    """
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_posterize[0].x = 0
        return c
    p = pack(u)
    x = np.asarray(c, np.float64)
    dens = np.maximum(-np.log10(np.maximum(x, 1e-4)), 0.0)
    d = np.zeros_like(x)
    for t in p["t"]:
        d += 1.0 / (1.0 + np.exp(np.clip(-(dens - t) / p["sigma"], -60.0, 60.0)))
    pr = 10.0 ** (-d * p["level"])
    out = x + (pr - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
