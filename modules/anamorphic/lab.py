"""Lab reference of the anamorphic streak (hook scene.light), same computation as modules/anamorphic/stage.glsl and
pack_anamorphic (modules/anamorphic/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import SRGB_TO_XYZ, XYZ_TO_SRGB, scene_at

__all__ = ["scene_light", "tint", "dither", "XYZ_TO_SRGB", "SRGB_TO_XYZ"]

TRUNC = 0.98168436  # 1 − exp(−4): kernel truncated at 4 L


def _hue_rgb(deg: float) -> np.ndarray:
    """Hue (degrees) → fully saturated linear sRGB (HSV with S = V = 1), like hue_rgb (engine/src/film/hue.h)."""
    h = ((deg % 360.0) + 360.0) % 360.0 / 60.0
    x = 1.0 - abs(h % 2.0 - 1.0)
    c = ([1, x, 0] if h < 1 else [x, 1, 0] if h < 2 else [0, 1, x] if h < 3 else [0, x, 1] if h < 4
         else [x, 0, 1] if h < 5 else [1, 0, x])
    return np.asarray(c, dtype=np.float64)


def tint(amount: float, hue: float, saturation: float) -> np.ndarray:
    """Tint (3,) in linear sRGB with brightness 1, times the share of the light 0.08 · amount, like pack_anamorphic."""
    c = _hue_rgb(hue)
    y = max(0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2], 1e-3)
    return 0.08 * amount * (1.0 + saturation * (c / y - 1.0))


def dither(px: np.ndarray) -> np.ndarray:
    """R2 dither 0 … 1 from the integer pixel position, bit-identical to anamorphic_dither (uint arithmetic mod 2^32)."""
    ip = np.floor(np.asarray(px, np.float64)).astype(np.uint64)
    h = (ip[..., 0] * np.uint64(3242174889) + ip[..., 1] * np.uint64(2447445413)) & np.uint64(0xFFFFFFFF)
    return (h >> np.uint64(8)).astype(np.float64) / 16777216.0


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light after the lens; ctx: p (h, w, 2) position in uv, px (h, w, 2) pixel center (dither).
    u: amount (0 … 1), length (decay length as a fraction of the image width), hue (degrees), saturation (0 … 1), scene
    (unshifted scene for sampling), viewfinder (optional: 12 instead of 24 taps)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_anamorphic[0].x = 0
        return xyz
    length = float(np.clip(u["length"], 0.05, 1.0))
    t = tint(amount, float(np.clip(u["hue"], 0.0, 360.0)), float(np.clip(u["saturation"], 0.0, 1.0)))
    n = 12 if u.get("viewfinder") else 24
    h = n // 2
    p = np.asarray(ctx["p"], np.float64)
    j = dither(ctx["px"])
    jl = (j + 0.5) % 1.0
    scene = u["scene"]
    acc = np.zeros(p.shape[:-1] + (3,))
    for i in range(h):
        xr = -length * np.log(1.0 - TRUNC * (i + j) / h)
        xl = -length * np.log(1.0 - TRUNC * (i + jl) / h)
        acc += scene_at(scene, p + np.stack([xr, np.zeros_like(xr)], axis=-1))
        acc += scene_at(scene, p - np.stack([xl, np.zeros_like(xl)], axis=-1))
    streak = t * (acc @ XYZ_TO_SRGB.T) / (2 * h)
    out = np.asarray(xyz, np.float64) + streak @ SRGB_TO_XYZ.T
    return out.astype(np.result_type(xyz, np.float32), copy=False)
