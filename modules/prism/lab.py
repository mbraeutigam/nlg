"""Lab reference of the prism filter (hook scene.light), same computation as modules/prism/stage.glsl and pack_prism
(modules/prism/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import SRGB_TO_XYZ, XYZ_TO_SRGB, aspect, scene_at

__all__ = ["scene_light", "XYZ_TO_SRGB", "SRGB_TO_XYZ"]

# Wavelength samples from violet (−1) to red (+1) and their weights in linear sRGB (each channel sums to 1)
T = np.array([-1.0, -0.5, 0.0, 0.5, 1.0])
W = np.array([[0.10, 0.00, 0.55], [0.00, 0.30, 0.35], [0.05, 0.40, 0.10], [0.35, 0.30, 0.00], [0.50, 0.00, 0.00]])


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light after the lens; ctx: p (h, w, 2) position in uv. u: amount (0 … 1), offset (fraction of the
    long side), angle (degrees, 0 = right, 90 = down), coverage (0 … 1), dispersion (0 … 1), frame_w, frame_h (image
    crop), width, height, scene (unshifted scene for sampling)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    offset = float(np.clip(u["offset"], 0.0, 0.3))
    if not (amount > 0.0 and offset > 0.0):  # off: like mod_prism[0].x = 0
        return xyz
    a = np.deg2rad(float(np.clip(u["angle"], 0.0, 360.0)))
    shift = offset * np.array([np.cos(a), np.sin(a)])
    edge = 1.0 - 2.0 * float(np.clip(u["coverage"], 0.0, 1.0))
    disp = float(np.clip(u["dispersion"], 0.0, 1.0))
    frame = np.array([np.clip(u.get("frame_w", 1.0), 1e-3, 1.0), np.clip(u.get("frame_h", 1.0), 1e-3, 1.0)])
    asp = aspect(u)
    p = np.asarray(ctx["p"], np.float64)
    direction = shift / np.linalg.norm(shift)
    d = (p - 0.5) * asp
    half_ext = 0.5 * (abs(direction[0]) * asp[0] * frame[0] + abs(direction[1]) * asp[1] * frame[1])
    s = (d @ direction) / max(half_ext, 1e-4)
    m = (amount * _smoothstep(edge - 0.1, edge + 0.1, s))[..., None]
    scene = u["scene"]
    ghost = np.zeros(p.shape[:-1] + (3,))
    for t, w in zip(T, W):
        sh = shift * (1.0 - 0.25 * disp * t)
        ghost += w * (scene_at(scene, p - sh / asp) @ XYZ_TO_SRGB.T)
    rgb = np.asarray(xyz, np.float64) @ XYZ_TO_SRGB.T
    out = rgb * (1.0 - 0.5 * m) + 0.5 * m * ghost
    return (out @ SRGB_TO_XYZ.T).astype(np.result_type(xyz, np.float32), copy=False)
