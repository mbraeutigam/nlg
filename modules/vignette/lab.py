"""Lab reference of the vignette, same computation as modules/vignette/stage.glsl (factor on the scene light)."""

from __future__ import annotations

import numpy as np

from nlglab.modkit import require


def exposure_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (..., 3) scene light; ctx: p (..., 2) position in the scene image in uv (center 0.5), px pixel center (unused).

    u: ev (EV in the corner, negative brightens), shape (0 … 1), frame_w, frame_h (image crop, default 1),
    width, height (size of the scene image in pixels; from them the aspect ratio like lens_aspect() in the shader).
    """
    ev = float(u["ev"])
    if ev == 0.0 or not np.isfinite(ev):  # off (NaN too): like the dispatcher in the shader (mod_vignette[0].x = 0)
        return xyz
    require(u, "width", "height", module="vignette")
    shape = 1.0 + 2.0 * float(np.clip(u["shape"], 0.0, 1.0))
    frame = np.array([np.clip(u.get("frame_w", 1.0), 1e-3, 1.0), np.clip(u.get("frame_h", 1.0), 1e-3, 1.0)])
    w, h = float(u["width"]), float(u["height"])
    asp = np.array([w, h]) / max(w, h)
    d = (np.asarray(ctx["p"], dtype=np.float64) - 0.5) * asp
    c = 0.5 * asp * frame
    r = np.clip(np.sum(d * d, axis=-1) / np.dot(c, c), 0.0, 1.5) ** shape
    return (xyz * np.exp2(-ev * r)[..., None]).astype(np.result_type(xyz, np.float32), copy=False)
