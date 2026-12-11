"""Lab reference of the redscale (hook exposure.light), same computation as modules/redscale/stage.glsl and
pack_redscale (modules/redscale/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import SRGB_TO_XYZ, XYZ_TO_SRGB

__all__ = ["exposure_light", "log2_transmission", "band_factors"]

SCATTER = 0.7  # neutral transmission of one emulsion layer (scattering by the grains)
HALIDE_BLUE = 0.3  # blue transmission of a red- or green-sensitive layer (own blue absorption of the silver halide)
YELLOW_D = 1.0  # blue density of the yellow filter layer
ANTI_HALATION_D = 0.5  # neutral density of base and anti-halation layer


def log2_transmission() -> np.ndarray:
    """log2 T per band (R, G, B): transmission in front of the layer at reversed loading / at normal loading."""
    ah = 10.0 ** -ANTI_HALATION_D
    yellow = 10.0 ** -YELLOW_D
    hb = SCATTER * HALIDE_BLUE
    rev = np.array([ah, ah * SCATTER, ah * hb * hb * yellow])
    norm = np.array([SCATTER * SCATTER, SCATTER, 1.0])
    return np.log2(rev / norm)


def band_factors(amount: float, ev: float) -> np.ndarray:
    """k − 1 per band as float32 like the uniform mod_redscale[1]: k = 2^(amount · (log2 T + ev))."""
    a = float(np.float32(np.clip(amount, 0.0, 1.0)))
    e = float(np.float32(np.clip(ev, 0.0, 3.0)))
    return (np.exp2(a * (log2_transmission() + e)) - 1.0).astype(np.float32)


def exposure_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (..., 3) light before the exposure; ctx: p, px (unused). u: amount (0 … 1, 0 = off), ev (0 … 3).

    rgb = linear sRGB of the light, out = xyz + SRGB_TO_XYZ · (rgb · (k − 1)). Off (amount 0): xyz unchanged.
    """
    if not float(np.clip(u["amount"], 0.0, 1.0)) > 0.0:  # off: like mod_redscale[0].x = 0
        return xyz
    km1 = band_factors(u["amount"], u["ev"]).astype(np.float64)
    x = np.asarray(xyz, np.float64)
    out = x + ((x @ XYZ_TO_SRGB.T) * km1) @ SRGB_TO_XYZ.T
    return out.astype(np.result_type(xyz, np.float32), copy=False)
