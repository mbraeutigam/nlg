"""Lab reference of the zoom burst (hook scene.light), same computation as modules/zoom_burst/stage.glsl and
pack_zoom_burst (modules/zoom_burst/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab import scene_depth
from nlglab.scene_sample import aspect, scene_at

__all__ = ["scene_light"]


def protect_weight(p: np.ndarray, c: np.ndarray, frame: np.ndarray, protect: float, a: np.ndarray) -> np.ndarray:
    """Share of the strength at p (h, w, 2): 1 without protection, else smoothstep(protect, 1, r) with r the distance
    from c over the distance from c to the farthest corner of the crop (half extent frame / 2), in axes of equal length."""
    pr = float(np.clip(protect, 0.0, 0.9))
    if not pr > 0.0:
        return np.ones(p.shape[:-1])
    e = np.abs(c - 0.5) + 0.5 * frame
    r = np.linalg.norm((p - c) * a, axis=-1) / max(float(np.linalg.norm(e * a)), 1e-6)
    t = np.clip((r - pr) / (1.0 - pr), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light after the lens; ctx: p (h, w, 2) position in uv. u: amount (k, 0 … 0.5, 0 = off), center_x,
    center_y (uv of the image crop), frame_w, frame_h, scene (unshifted scene for sampling), viewfinder (8 instead of
    16 taps), dolly (0 … 1) and depth (depth map of the scene, nlglab.scene_depth): with a depth map k at p is
    k · mix(1, z, dolly), near objects (z = 1) streak by the full amount, far ones (z = 0) by (1 − dolly) of it;
    protect (0 … 0.9, 0 = off): k at p is k · smoothstep(protect, 1, r), r = distance from the center over the distance
    to the farthest corner of the image crop (axes of equal length, width and height give the aspect)."""
    k = float(np.clip(u["amount"], 0.0, 0.5))
    if not k > 0.0:  # off: like mod_zoom_burst[0].x = 0
        return xyz
    frame = np.array([np.clip(u.get("frame_w", 1.0), 1e-3, 1.0), np.clip(u.get("frame_h", 1.0), 1e-3, 1.0)])
    c = 0.5 + (np.array([np.clip(u["center_x"], 0.0, 1.0), np.clip(u["center_y"], 0.0, 1.0)]) - 0.5) * frame
    n = 8 if u.get("viewfinder", False) else 16
    p = np.asarray(ctx["p"], np.float64)
    dolly = float(np.clip(u.get("dolly", 0.0), 0.0, 1.0))
    z = scene_depth.sample(scene_depth.as_depth(u.get("depth")), p)
    kp = k * protect_weight(p, c, frame, float(u.get("protect", 0.0)), aspect(u))
    kp = (kp * np.where(z >= 0.0, 1.0 + (np.clip(z, 0.0, 1.0) - 1.0) * dolly, 1.0))[..., None]  # per pixel (h, w, 1)
    scene = u["scene"]
    total = np.zeros(p.shape[:-1] + (3,))
    for i in range(n):
        total += scene_at(scene, c + (p - c) * (1.0 - kp * (i + 0.5) / n))
    out = np.asarray(xyz, np.float64) + total / n - scene_at(scene, p)
    return out.astype(np.result_type(xyz, np.float32), copy=False)
