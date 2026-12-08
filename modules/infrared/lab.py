"""Lab reference of the color infrared film (hook exposure.light), same computation as modules/infrared/stage.glsl and
pack_infrared (modules/infrared/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import SRGB_TO_XYZ, XYZ_TO_SRGB

__all__ = ["exposure_light", "near_infrared", "XYZ_TO_SRGB", "SRGB_TO_XYZ"]

BASE = np.array([0.6, 0.3, 0.1])  # infrared follows red more than blue (estimate, sum 1)
FOLIAGE_GAIN = 4.0  # extra infrared of green foliage (red edge of chlorophyll), per unit of g − max(r, b)


def near_infrared(rgb: np.ndarray, foliage: float) -> np.ndarray:
    """Estimated near infrared (...,) from linear sRGB rgb (..., 3) ≥ 0; foliage 0 … 2."""
    veg = np.maximum(rgb[..., 1] - np.maximum(rgb[..., 0], rgb[..., 2]), 0.0)
    return rgb @ BASE + foliage * FOLIAGE_GAIN * veg


def exposure_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (..., 3) scene light; ctx: p, px (unused). u: amount (0 … 1, 0 = off), foliage (0 … 2).
    False color (nir, r, g) as linear sRGB, mixed with amount."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_infrared[0].x = 0
        return xyz
    foliage = float(np.clip(u["foliage"], 0.0, 2.0))
    x = np.asarray(xyz, np.float64)
    rgb = np.maximum(x @ XYZ_TO_SRGB.T, 0.0)
    fc = np.stack([near_infrared(rgb, foliage), rgb[..., 0], rgb[..., 1]], axis=-1)
    out = x + (fc @ SRGB_TO_XYZ.T - x) * amount
    return out.astype(np.result_type(xyz, np.float32), copy=False)
