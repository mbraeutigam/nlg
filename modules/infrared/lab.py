"""Lab reference of the color infrared film (hook exposure.light), same computation as modules/infrared/stage.glsl and
pack_infrared (modules/infrared/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import SRGB_TO_XYZ, XYZ_TO_SRGB

__all__ = ["exposure_light", "near_infrared", "base_glow", "plate", "XYZ_TO_SRGB", "SRGB_TO_XYZ"]

BASE = np.array([0.6, 0.3, 0.1])  # infrared follows red more than blue (estimate, sum 1)
FOLIAGE_GAIN = 4.0  # extra infrared of green foliage (red edge of chlorophyll), per unit of g − max(r, b)
SKY_GAIN = 1.0  # black-and-white kind: less infrared per unit of blue excess b − max(r, g) (Rayleigh skylight)


def near_infrared(rgb: np.ndarray, foliage: float) -> np.ndarray:
    """Estimated near infrared (...,) from linear sRGB rgb (..., 3) ≥ 0; foliage 0 … 2."""
    veg = np.maximum(rgb[..., 1] - np.maximum(rgb[..., 0], rgb[..., 2]), 0.0)
    return rgb @ BASE + foliage * FOLIAGE_GAIN * veg


def base_glow(u: dict) -> float:
    """Share 0 … 1 by which the film lacks an anti-halation layer: amount · kind · glow (frame entry base_glow for the
    module halation), like halation_base_glow in modules/halation/prepass/halation.h."""
    return float(np.prod([np.float32(np.clip(u[k], 0.0, 1.0)) for k in ("amount", "kind", "glow")]))


def plate(u: dict) -> tuple[float, np.ndarray]:
    """Black-and-white infrared film has one emulsion instead of three layers: (share amount · kind, weights of its light).
    Frame entry plate for the module lateral_ca, like its pack_lateral_ca. False color (kind 0) keeps three layers."""
    return float(np.prod([np.float32(np.clip(u[k], 0.0, 1.0)) for k in ("amount", "kind")])), BASE


def exposure_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (..., 3) scene light; ctx: p, px (unused). u: amount (0 … 1, 0 = off), foliage (0 … 2), kind (0 color …
    1 black-and-white, optional). False color (nir, r, g) as linear sRGB; for kind k > 0 it goes towards the grey
    vec3(bw), bw = max(nir − SKY_GAIN · max(0, b − max(r, g)), 0.1 · nir), by k; mixed with amount."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_infrared[0].x = 0
        return xyz
    foliage = float(np.clip(u["foliage"], 0.0, 2.0))
    x = np.asarray(xyz, np.float64)
    rgb = np.maximum(x @ XYZ_TO_SRGB.T, 0.0)
    nir = near_infrared(rgb, foliage)
    fc = np.stack([nir, rgb[..., 0], rgb[..., 1]], axis=-1)
    k = float(np.float32(np.clip(u.get("kind", 0.0), 0.0, 1.0)))
    if k > 0.0:  # black-and-white infrared: like mod_infrared[0].w > 0
        sky = np.maximum(rgb[..., 2] - np.maximum(rgb[..., 0], rgb[..., 1]), 0.0)
        bw = np.maximum(nir - SKY_GAIN * sky, 0.1 * nir)
        fc = fc + (bw[..., None] - fc) * k
    out = x + (fc @ SRGB_TO_XYZ.T - x) * amount
    return out.astype(np.result_type(xyz, np.float32), copy=False)
