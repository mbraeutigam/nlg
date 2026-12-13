"""Lab reference of the metal toning (hook print.color), same computation as modules/metal_toning/stage.glsl and
pack_metal_toning (modules/metal_toning/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["DENSITY", "KINDS", "density", "print_color"]

LUMA = np.array([0.2126, 0.7152, 0.0722])
KINDS = ("gold", "gold_sepia", "copper", "green")  # kind 0 … 3
# Density of the compound per density of converted silver, linear sRGB r, g, b: spectra in test_metal_toning.py, README
DENSITY = np.array([[1.234, 1.035, 0.932], [0.255, 0.909, 1.401], [0.502, 0.957, 1.177], [1.378, 1.018, 1.401]])


def density(kind: float) -> np.ndarray:
    """Density factors for kind 0 … 3; a fractional kind mixes the two neighbouring toners linearly."""
    t = float(np.clip(kind, 0.0, len(KINDS) - 1.0))
    a = min(int(t), len(KINDS) - 2)
    return DENSITY[a] + (DENSITY[a + 1] - DENSITY[a]) * (t - a)


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (unused). u: amount (0 … 1, 0 = off), kind (0 … 3)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_metal_toning[0].x = 0
        return c
    x = np.asarray(c, np.float64)
    y = np.clip(x @ LUMA, 1e-4, 1.0)[..., None]
    out = x * y ** (amount * (density(float(u["kind"])) - 1.0))
    return out.astype(np.result_type(c, np.float32), copy=False)
