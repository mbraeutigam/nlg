"""Lab reference of fading and yellowing (hook aging.color), same computation as pack_aging
(modules/aging/engine.cpp) and modules/aging/stage.glsl. Until Plan 2b only the engine computed this (aged in the core)."""

from __future__ import annotations

import numpy as np

__all__ = ["aging_color", "dye_share"]

YELLOW = np.array([1.0, 0.95, 0.80], np.float32)  # factor of the yellowed paper at yellowing 1


def dye_share(fade_light: float) -> np.ndarray:
    """Share of the fading per dye (cyan → red, magenta → green, yellow → blue): stored in the dark, cyan and
    yellow go; in light (fade_light ≥ 0.5) magenta."""
    return np.array([0.4, 1.0, 0.8] if fade_light >= 0.5 else [1.0, 0.35, 0.9], np.float32)


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear); ctx: px (unused). u: fade (0 … 1), fade_light (≥ 0.5: stored in light),
    yellowing (0 … 1).

    Fading: max(c, 0)^(1 − 0.6 · fade · share) per channel (at most 60 % less density); yellowing:
    c · mix(1, (1, 0.95, 0.80), yellowing). Both 0: c unchanged (like mod_aging[0].x = 0).
    """
    fade = np.float32(np.clip(u["fade"], 0.0, 1.0))
    yellowing = np.float32(np.clip(u["yellowing"], 0.0, 1.0))
    if not (fade > 0 or yellowing > 0):
        return c
    out = np.asarray(c, np.float32)
    if fade > 0:
        exponent = np.float32(1.0) - np.float32(0.6) * fade * dye_share(u["fade_light"])
        out = np.maximum(out, np.float32(0.0)) ** exponent
    if yellowing > 0:
        out = out * (np.float32(1.0) + (YELLOW - np.float32(1.0)) * yellowing)
    return out.astype(c.dtype)
