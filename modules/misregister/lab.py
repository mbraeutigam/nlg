"""Lab reference of misregistration, same computation as modules/misregister/stage.glsl."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import SRGB_TO_XYZ, XYZ_TO_SRGB, aspect, keep_light, scene_at

__all__ = ["scene_light", "XYZ_TO_SRGB", "SRGB_TO_XYZ"]


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light after the lens; ctx: p (h, w, 2) position in the scene image in uv, px pixel center (unused).

    u: r_x_um, r_y_um, b_x_um, b_y_um (offset against green in µm on the film, 35 mm scale), width, height
    (size of the scene image), scene (undisplaced scene (h, w, 3) for sampling at displaced positions).
    """
    mis = np.array([u["r_x_um"], u["r_y_um"], u["b_x_um"], u["b_y_um"]], dtype=np.float64) / 36000.0
    if not np.any(mis != 0.0):  # off: like the dispatcher in the shader (mod_misregister[0].x = 0)
        return xyz
    asp = aspect(u)
    p = np.asarray(ctx["p"], dtype=np.float64)
    scene = u["scene"]
    rgb = np.asarray(xyz, np.float64) @ XYZ_TO_SRGB.T
    c0 = scene_at(scene, p) @ XYZ_TO_SRGB.T
    g = c0.copy()
    g[..., 0] = (scene_at(scene, p - mis[0:2] / asp) @ XYZ_TO_SRGB.T)[..., 0]
    g[..., 2] = (scene_at(scene, p - mis[2:4] / asp) @ XYZ_TO_SRGB.T)[..., 2]
    k = keep_light(rgb, g, c0)
    rgb[..., 0], rgb[..., 2] = k[..., 0], k[..., 2]  # green stays as it is
    return (rgb @ SRGB_TO_XYZ.T).astype(np.result_type(xyz, np.float32), copy=False)
