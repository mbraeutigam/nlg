"""Lab reference of the bas-relief (hook scene.light), same computation as modules/bas_relief/stage.glsl and
pack_bas_relief (modules/bas_relief/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import aspect, scene_at

__all__ = ["scene_light", "MID", "TOE"]

MID = 0.18  # even areas go to the middle grey of the scene light (white Y = 1)
TOE = 0.01  # the positive cannot become clearer than its base


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light; ctx: p (h, w, 2) position in uv. u: amount (0 = off), shift_mm, angle (degrees), width,
    height, scene (unshifted scene for sampling). xyz · ((MID + TOE) / (Y(p + d) + TOE))^amount."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0:  # off: like mod_bas_relief[0].x = 0
        return xyz
    um = float(np.float32(1000.0) * np.float32(np.clip(u["shift_mm"], 0.0, 0.6)))
    a = float(np.float32(np.clip(u["angle"], 0.0, 360.0)) * np.float32(np.pi / 180.0))
    d = np.array([um * np.cos(a), um * np.sin(a)]) / (36000.0 * aspect(u))
    p = np.asarray(ctx["p"], np.float64)
    ys = np.maximum(scene_at(u["scene"], p + d)[..., 1], 0.0)
    k = ((MID + TOE) / (ys + TOE)) ** amount
    out = np.asarray(xyz, np.float64) * k[..., None]
    return out.astype(np.result_type(xyz, np.float32), copy=False)
