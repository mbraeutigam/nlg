"""Lab reference of the motion blur (hook scene.light), same computation as modules/motion_blur/stage.glsl and
pack_motion_blur (modules/motion_blur/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import aspect, scene_at

__all__ = ["scene_light"]


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light after the lens; ctx: p (h, w, 2) position in uv. u: length (fraction of the long side,
    0 = off), angle (degrees, 0 = right, 90 = down), flash (0 … 1, sharp share at the end of the path), width, height,
    scene (unshifted scene for sampling), viewfinder (8 instead of 16 taps)."""
    length = float(np.clip(u["length"], 0.0, 0.1))
    if not length > 0.0:  # off: like mod_motion_blur[0].x = 0
        return xyz
    a = np.deg2rad(float(np.clip(u["angle"], 0.0, 360.0)))
    flash = float(np.clip(u["flash"], 0.0, 1.0))
    path = length * np.array([np.cos(a), np.sin(a)]) / aspect(u)
    n = 8 if u.get("viewfinder", False) else 16
    p = np.asarray(ctx["p"], np.float64)
    scene = u["scene"]
    total = np.zeros(p.shape[:-1] + (3,))
    for i in range(n):
        total += scene_at(scene, p - ((i + 0.5) / n - 0.5) * path)
    mean = (1.0 - flash) * total / n + flash * scene_at(scene, p - 0.5 * path)
    out = np.asarray(xyz, np.float64) + mean - scene_at(scene, p)
    return out.astype(np.result_type(xyz, np.float32), copy=False)
