"""Lab reference of fading and yellowing (hook aging.color), same computation as pack_aging
(modules/aging/engine.cpp) and modules/aging/stage.glsl. Until Plan 2b only the engine computed this (aged in the core)."""

from __future__ import annotations

import numpy as np

__all__ = ["aging_color", "dye_share", "silver_mix", "SHEEN"]

YELLOW = np.array([1.0, 0.95, 0.80], np.float32)  # factor of the yellowed paper at yellowing 1
SHEEN = np.array([0.10, 0.12, 0.16], np.float32)  # linear sRGB: silver mirror reflecting a dim room, cool grey-blue
LUMA = np.array([0.2126, 0.7152, 0.0722], np.float32)


def dye_share(fade_light: float) -> np.ndarray:
    """Share of the fading per dye (cyan → red, magenta → green, yellow → blue): stored in the dark, cyan and
    yellow go; in light (fade_light ≥ 0.5) magenta."""
    return np.array([0.4, 1.0, 0.8] if fade_light >= 0.5 else [1.0, 0.35, 0.9], np.float32)


def silver_mix(c: np.ndarray, px: np.ndarray, silvering: float, frame: tuple[float, float],
               size: tuple[float, float]) -> np.ndarray:
    """Share m (N,) of the silver sheen: 0.85 · silvering · smoothstep(0.5, 1.5, D) · (0.3 + 0.7 · exp(−e / 0.15)),
    D = −log10 Y, e = distance of px to the nearest frame edge over the short half side (0 … 1). frame: crop
    (frame_w, frame_h), size: output image (w, h) in pixels. float32 like the shader."""
    geo = np.asarray(size, np.float32)
    hf = np.float32(0.5) * geo * np.asarray(frame, np.float32)
    d = hf - np.abs(np.asarray(px, np.float32) - np.float32(0.5) * geo)
    e = np.clip(np.minimum(d[:, 0], d[:, 1]) / max(float(hf.min()), 1.0), 0.0, 1.0).astype(np.float32)
    y = np.maximum(np.asarray(c, np.float32) @ LUMA, np.float32(1e-6))
    t = np.clip((-np.log10(y) - np.float32(0.5)) / np.float32(1.0), 0.0, 1.0)
    edge = np.float32(0.3) + np.float32(0.7) * np.exp(-e / np.float32(0.15))
    return (np.float32(0.85) * np.float32(silvering) * t * t * (np.float32(3.0) - 2.0 * t) * edge).astype(np.float32)


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear); ctx: px (unused). u: fade (0 … 1), fade_light (≥ 0.5: stored in light),
    yellowing (0 … 1), silvering (0 … 1), frame_w, frame_h (crop), width, height.

    Fading: max(c, 0)^(1 − 0.6 · fade · share) per channel (at most 60 % less density); yellowing:
    c · mix(1, (1, 0.95, 0.80), yellowing); silver mirroring: mix(c, SHEEN, silver_mix(…)). All 0: c unchanged (like
    mod_aging[0].x = 0).
    """
    fade = np.float32(np.clip(u["fade"], 0.0, 1.0))
    yellowing = np.float32(np.clip(u["yellowing"], 0.0, 1.0))
    silvering = np.float32(np.clip(u.get("silvering", 0.0), 0.0, 1.0))
    if not (fade > 0 or yellowing > 0 or silvering > 0):
        return c
    out = np.asarray(c, np.float32)
    if fade > 0:
        exponent = np.float32(1.0) - np.float32(0.6) * fade * dye_share(u["fade_light"])
        out = np.maximum(out, np.float32(0.0)) ** exponent
    if yellowing > 0:
        out = out * (np.float32(1.0) + (YELLOW - np.float32(1.0)) * yellowing)
    if silvering > 0:
        frame = (float(np.clip(u.get("frame_w", 1.0), 1e-3, 1.0)), float(np.clip(u.get("frame_h", 1.0), 1e-3, 1.0)))
        m = silver_mix(out, ctx["px"], float(silvering), frame, (float(u["width"]), float(u["height"])))[:, None]
        out = out + (SHEEN - out) * m
    return out.astype(c.dtype)
