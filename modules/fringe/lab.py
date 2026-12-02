"""Lab reference of the color fringing, same computation as modules/fringe/stage.glsl."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import SRGB_TO_XYZ, XYZ_TO_SRGB, aspect, scene_at

__all__ = ["scene_light", "hue_y1", "XYZ_TO_SRGB", "SRGB_TO_XYZ"]


def hue_y1(deg: float) -> np.ndarray:
    """Hue (degrees) → linear sRGB with brightness 1 (HSV with S = V = 1, then divided by Y), like pack_fringe."""
    h = ((deg % 360.0) + 360.0) % 360.0 / 60.0
    x = 1.0 - abs(h % 2.0 - 1.0)
    c = ([1, x, 0] if h < 1 else [x, 1, 0] if h < 2 else [0, 1, x] if h < 3 else [0, x, 1] if h < 4
         else [x, 0, 1] if h < 5 else [1, 0, x])
    c = np.asarray(c, dtype=np.float64)
    return c / max(0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2], 1e-3)


def _smoothstep(e0: float, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light after the lens; ctx: p (h, w, 2) position in the scene image in uv, px pixel center (unused).

    u: strength (0 … 3; 0 = off), width_um (width on the film in µm), threshold_ev (highlights from this many EV above
    middle gray), mode (0 highlights, 1 all hard edges), hue (hue of the fringe in degrees), width, height (size of the
    scene image), scene (unshifted scene (h, w, 3) for sampling).
    """
    strength = float(np.clip(u["strength"], 0.0, 3.0))
    if not strength > 0.0:  # off: like the dispatcher in the shader (mod_fringe[0].x = 0)
        return xyz
    width = max(float(u["width_um"]), 1.0) * max(strength, 1.0) / 36000.0
    th = 0.18 * 2.0 ** float(u["threshold_ev"])
    edges = float(u["mode"]) >= 0.5
    col = hue_y1(float(u["hue"]))
    asp = aspect(u)
    p = np.asarray(ctx["p"], dtype=np.float64)
    scene = u["scene"]
    rgb = np.asarray(xyz, np.float64) @ XYZ_TO_SRGB.T
    c0 = scene_at(scene, p) @ XYZ_TO_SRGB.T
    o = width / asp
    yc = np.maximum(c0[..., 1], 0) * 0.7152 + np.maximum(c0[..., 0], 0) * 0.2126 + np.maximum(c0[..., 2], 0) * 0.0722
    w = np.zeros(p.shape[:-1])
    for i in range(8):
        a = i * 0.785398
        d = np.array([np.cos(a), np.sin(a)])
        for ring in (1, 2):
            ys = np.maximum(scene_at(scene, p + o * (0.5 * ring) * d)[..., 1], 0.0)
            if edges:
                s = _smoothstep(1.0, 3.0, np.log2(np.maximum(ys, 1e-6) / np.maximum(yc, 1e-6)))
            else:
                s = _smoothstep(th, 2.0 * th, ys)
            w = np.maximum(w, s * (1.0 if ring == 1 else 0.6))
    if not edges:
        w = w * (1.0 - _smoothstep(th, 2.0 * th, yc))
    k = np.clip(w * strength, 0.0, 1.0)[..., None]
    rgb = rgb * (1.0 + (col - 1.0) * k)
    return (rgb @ SRGB_TO_XYZ.T).astype(np.result_type(xyz, np.float32), copy=False)
