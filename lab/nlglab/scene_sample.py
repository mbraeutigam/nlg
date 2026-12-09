"""Helpers of the lab references for the hook scene.light (modules/misregister, modules/fringe): sampling the unshifted
scene like scene_xyz(p) in the shader and the 4-decimal matrices XYZ_TO_SRGB_L / SRGB_TO_XYZ_L from film_common.glsl."""

from __future__ import annotations

import numpy as np
from scipy import ndimage

# As in the shader (mat3 is column-major there, row-major here); deliberately the rounded values, not exactly inverse
XYZ_TO_SRGB = np.array([[3.2406, -1.5372, -0.4986], [-0.9689, 1.8758, 0.0415], [0.0557, -0.2040, 1.0570]])
SRGB_TO_XYZ = np.array([[0.4124, 0.3576, 0.1805], [0.2126, 0.7152, 0.0722], [0.0193, 0.1192, 0.9505]])


def scene_at(scene: np.ndarray, p: np.ndarray) -> np.ndarray:
    """Scene (h, w, 3) at the positions p (..., 2) in uv, bilinear like textureLod with CLAMP_TO_EDGE (pixel center at
    (i + 0.5) / w)."""
    h, w = scene.shape[:2]
    p = np.asarray(p, dtype=np.float64)
    x = p[..., 0] * w - 0.5
    y = p[..., 1] * h - 0.5
    out = np.empty(p.shape[:-1] + (3,), dtype=np.float64)
    for c in range(3):
        out[..., c] = ndimage.map_coordinates(np.asarray(scene[..., c], np.float64), [y, x], order=1, mode="nearest")
    return out


def keep_light(xyz: np.ndarray, g: np.ndarray, s: np.ndarray) -> np.ndarray:
    """Light after a module that moves the scene, like keep_light in film_common.glsl: xyz + g − s (earlier changes of
    the light kept as the difference), per component not below g · clamp(xyz / s, 0, 1), so never negative next to
    bright lamps whose earlier light is softer than the scene (bloom). g = moved scene, s = scene at the image point;
    components with s < 1e-12 keep the difference."""
    xyz, g, s = (np.asarray(a, np.float64) for a in (xyz, g, s))
    d = xyz + g - s
    lo = g * np.clip(xyz / np.maximum(s, 1e-12), 0.0, 1.0)
    return np.where(s >= 1e-12, np.maximum(d, lo), d)


def aspect(u: dict) -> np.ndarray:
    """uv → equal-length axes, like lens_aspect() in the shader (size of the scene image from u: width, height)."""
    w, h = float(u["width"]), float(u["height"])
    return np.array([w, h]) / max(w, h)
