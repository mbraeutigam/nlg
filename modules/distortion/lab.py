"""Lab reference of the radial distortion (hook scene.light), same computation as modules/distortion/stage.glsl and
pack_distortion (modules/distortion/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import aspect, scene_at

__all__ = ["scene_light", "fill_scale", "source_position"]

K_MAX = 0.25  # k = K_MAX · amount
NEWTON_STEPS = 4


def fill_scale(k: float, asp: np.ndarray) -> float:
    """Scale m (radius in the distorted image per output radius) that keeps the frame filled: barrel 1 + k (output
    corner = scene corner), pincushion 1 + k · e², e = short half side / half diagonal."""
    if k < 0.0:
        return 1.0 + k
    return 1.0 + k * float(min(asp)) ** 2 / float(np.dot(asp, asp))


def source_position(p: np.ndarray, k: float, asp: np.ndarray) -> np.ndarray:
    """Position (..., 2) in uv of the scene point that the lens images at the output position p (..., 2)."""
    p = np.asarray(p, np.float64)
    m = fill_scale(k, asp)
    t = m * np.linalg.norm((p - 0.5) * asp, axis=-1) / np.linalg.norm(0.5 * asp)
    c = k * t * t
    u = 1.0 - c
    for _ in range(NEWTON_STEPS):
        u = u - (u + c * u**3 - 1.0) / (1.0 + 3.0 * c * u * u)
    return 0.5 + (p - 0.5) * (m * u)[..., None]


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light after the lens; ctx: p (h, w, 2) position in uv. u: amount (−1 … 1, 0 = off, negative
    barrel, positive pincushion), width, height (aspect ratio like lens_aspect()), scene (unshifted scene)."""
    amount = float(np.clip(u["amount"], -1.0, 1.0))
    if amount == 0.0:  # off: like mod_distortion[0].x = 0
        return xyz
    k = K_MAX * amount
    asp = aspect(u)
    p = np.asarray(ctx["p"], np.float64)
    scene = u["scene"]
    out = np.asarray(xyz, np.float64) + scene_at(scene, source_position(p, k, asp)) - scene_at(scene, p)
    return out.astype(np.result_type(xyz, np.float32), copy=False)
