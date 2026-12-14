"""Lab reference of the wet-plate collodion (hooks exposure.light, print.color), same computation as
modules/collodion/stage.glsl and
pack_collodion (modules/collodion/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.effects.plate import auto_exposure, plate_weights
from nlglab.scene_sample import SRGB_TO_XYZ, XYZ_TO_SRGB, aspect

__all__ = ["exposure_light", "plate", "print_color", "weights", "XYZ_TO_SRGB", "SRGB_TO_XYZ"]

WHITE = np.array([0.9505, 1.0, 1.089])  # SRGB_TO_XYZ_L · (1, 1, 1)
EDGE_MIN = 0.1  # light factor at the border of the crop
LUMA = np.array([0.2126, 0.7152, 0.0722])


def weights(ortho: float) -> np.ndarray:
    """Sensitivity weights on linear sRGB (sum 1) for ortho 0 (collodion) … 1 (orthochromatic), shared with the
    daguerreotype (nlglab.effects.plate)."""
    return plate_weights(ortho)


def plate(u: dict) -> tuple[float, np.ndarray]:
    """One emulsion instead of three film layers: (share 0 … 1, its weights on red, green, blue). Frame entry plate for the
    module lateral_ca, like its pack_lateral_ca."""
    return float(np.clip(u["amount"], 0.0, 1.0)), weights(u["ortho"])


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); u: amount (0 = off), manifest (output kind). Neutral gray of the same luminance,
    mixed with amount; black-and-white paper stays (monochrome by itself, its color is the paper and its toning)."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0 or ((u.get("manifest") or {}).get("output") or {}).get("kind") == "paper":
        return c
    x = np.asarray(c, np.float64)
    out = x + (np.maximum(x @ LUMA, 0.0)[..., None] - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def exposure_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (..., 3) scene light; ctx: p (..., 2) position in uv. u: amount (0 … 1, 0 = off), ortho (0 … 1), edge
    (0 … 1), auto_exposure (0 … 1) with dim_ev (longer exposure in low light), frame_w, frame_h (image crop), width, height
    (aspect ratio like lens_aspect())."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_collodion[0].x = 0
        return xyz
    edge = float(np.clip(u["edge"], 0.0, 1.0))
    x = np.asarray(xyz, np.float64)
    s = np.maximum((x @ XYZ_TO_SRGB.T) @ weights(u["ortho"]), 0.0)
    v = x + (s[..., None] * WHITE - x) * amount
    v = v * auto_exposure(u.get("auto_exposure", 0.0), (u.get("dim_ev") or {}).get("collodion", 0.0))
    if edge > 0.0:
        frame = np.array([np.clip(u.get("frame_w", 1.0), 1e-3, 1.0), np.clip(u.get("frame_h", 1.0), 1e-3, 1.0)])
        asp = aspect(u)
        d = (np.asarray(ctx["p"], np.float64) - 0.5) * asp
        c = 0.5 * asp * frame
        dist = np.minimum(c[0] - np.abs(d[..., 0]), c[1] - np.abs(d[..., 1]))
        n = (0.45 * np.sin(29.0 * d[..., 0] + 1.7) + 0.35 * np.sin(47.0 * d[..., 1] + 0.4)
             + 0.2 * np.sin(83.0 * (d[..., 0] - d[..., 1]) + 2.9))
        wdt = 0.06 * edge * (1.0 + 0.6 * n)
        v = v * (EDGE_MIN + (1.0 - EDGE_MIN) * _smoothstep(0.0, wdt, dist))[..., None]
    return v.astype(np.result_type(xyz, np.float32), copy=False)
