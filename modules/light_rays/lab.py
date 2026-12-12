"""Lab reference of the light rays (hook scene.light), same computation as modules/light_rays/stage.glsl and
pack_light_rays (modules/light_rays/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab import scene_depth
from nlglab.scene_sample import scene_at

__all__ = ["scene_light", "sun_uv", "dither", "TAU", "DEPTH_MIN"]

TAU = 0.3  # haze optical depth per unit of distance (the nearest object at 1, the sky at 1 / DEPTH_MIN)
DEPTH_MIN = 0.1


def dither(px: np.ndarray) -> np.ndarray:
    """R2 dither 0 … 1 from the integer pixel position, bit-identical to r2_dither of the core (uint mod 2^32)."""
    ip = np.floor(np.asarray(px, np.float64)).astype(np.uint64)
    j = ((ip[..., 0] * np.uint64(3242174889) + ip[..., 1] * np.uint64(2447445413)) & np.uint64(0xFFFFFFFF)) >> np.uint64(8)
    return j.astype(np.float64) / 16777216.0


def sun_uv(x: float, y: float, orientation: int, frame_w: float, frame_h: float) -> np.ndarray:
    """Position in the scene image (uv, sensor orientation) of the point (x, y) of the upright crop (0 … 1, y down);
    orientation = EXIF code of the photo (1, 3, 6, 8; others as 1). Inverse of haze.up_axis for both axes."""
    fw = float(np.clip(frame_w, 1e-3, 1.0))
    fh = float(np.clip(frame_h, 1e-3, 1.0))
    o = int(round(orientation))
    if o == 3:
        return np.array([0.5 - (x - 0.5) * fw, 0.5 - (y - 0.5) * fh])
    if o == 6:  # top of the photo at the left of the image, right of the photo at the top
        return np.array([0.5 + (y - 0.5) * fw, 0.5 - (x - 0.5) * fh])
    if o == 8:  # top of the photo at the right of the image, right of the photo at the bottom
        return np.array([0.5 - (y - 0.5) * fw, 0.5 + (x - 0.5) * fh])
    return np.array([0.5 + (x - 0.5) * fw, 0.5 + (y - 0.5) * fh])


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light; ctx: p (h, w, 2) position in uv, px (h, w, 2) pixel centre (dither). u: amount (0 = off),
    threshold, length, sun_x, sun_y, frame_w, frame_h, orientation (EXIF code, default 1), depth (depth map of the
    scene, nlglab.scene_depth), scene (unshifted scene), viewfinder (12 instead of 32 taps)."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 2.0)))
    if not amount > 0.0:  # off: like mod_light_rays[0].x = 0
        return xyz
    t = float(np.float32(np.clip(u["threshold"], 0.25, 3.0)))
    length = float(np.float32(np.clip(u["length"], 0.1, 1.0)))
    s = sun_uv(float(np.float32(np.clip(u["sun_x"], 0.0, 1.0))), float(np.float32(np.clip(u["sun_y"], 0.0, 1.0))),
               u.get("orientation", 1), u.get("frame_w", 1.0), u.get("frame_h", 1.0))
    s = s.astype(np.float32).astype(np.float64)  # uniform in the shader
    n = 12 if u.get("viewfinder") else 32
    p = np.asarray(ctx["p"], np.float64)
    step = (s - p) * length / n
    j = dither(ctx["px"])
    scene = u["scene"]
    acc = np.zeros(p.shape[:-1] + (3,))
    for i in range(n):
        c = scene_at(scene, p + (i + j)[..., None] * step)
        acc += c * (np.maximum(c[..., 1] - t, 0.0) / np.maximum(c[..., 1], 1e-6))[..., None]
    z = scene_depth.sample(scene_depth.as_depth(u.get("depth")), p)
    fh = np.where(z >= 0.0, 1.0 - np.exp(-TAU / np.maximum(z, DEPTH_MIN)), 1.0)
    out = np.asarray(xyz, np.float64) + (amount * fh / n)[..., None] * acc
    return out.astype(np.result_type(xyz, np.float32), copy=False)
