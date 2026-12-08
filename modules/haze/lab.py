"""Lab reference of the atmospheric haze (hook scene.light), same computation as modules/haze/stage.glsl and pack_haze
(modules/haze/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import SRGB_TO_XYZ, XYZ_TO_SRGB

__all__ = ["scene_light", "airlight", "extinction", "D_MAX", "XYZ_TO_SRGB", "SRGB_TO_XYZ"]

D_MAX = 40.0  # distance of the sky (bottom edge of the frame = 1)
COLOR = np.array([0.92, 1.0, 1.12])  # airlight: slightly blue white in linear sRGB
LAMBDA = np.array([610.0, 550.0, 465.0])  # wavelengths of the channels (nm)


def airlight(ev: float) -> np.ndarray:
    """Airlight in linear sRGB: COLOR with Y = 0.18 · 2^ev (middle grey of the scene times 2^ev)."""
    y = 0.2126 * COLOR[0] + 0.7152 * COLOR[1] + 0.0722 * COLOR[2]
    return 0.18 * 2.0 ** float(np.clip(ev, -3.0, 5.0)) / y * COLOR


def extinction(density: float, blue: float) -> np.ndarray:
    """β per channel = density · (550 / λ)^blue."""
    return density * (550.0 / LAMBDA) ** float(np.clip(blue, 0.0, 4.0))


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light after the lens; ctx: p (h, w, 2) position in uv. u: density (0 … 0.5, 0 = off), horizon
    (uv of the image crop, 0 top … 1 bottom), blue (exponent k, 0 … 4), airlight (EV over middle grey), frame_h."""
    density = float(np.clip(u["density"], 0.0, 0.5))
    if not density > 0.0:  # off: like mod_haze[0].x = 0
        return xyz
    yh = float(np.clip(u["horizon"], 0.0, 1.0))
    frame_h = float(np.clip(u.get("frame_h", 1.0), 1e-3, 1.0))
    p = np.asarray(ctx["p"], np.float64)
    y = (p[..., 1] - 0.5) / frame_h + 0.5
    below = y > yh
    d = np.full(y.shape, D_MAX)
    d[below] = np.minimum(max(1.0 - yh, 1e-3) / (y[below] - yh), D_MAX)
    t = np.exp(-extinction(density, u["blue"]) * d[..., None])
    rgb = np.asarray(xyz, np.float64) @ XYZ_TO_SRGB.T
    out = rgb * t + airlight(u["airlight"]) * (1.0 - t)
    return (out @ SRGB_TO_XYZ.T).astype(np.result_type(xyz, np.float32), copy=False)
