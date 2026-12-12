"""Lab reference of the tone line (hook scene.light), same computation as modules/tone_line/stage.glsl and
pack_tone_line (modules/tone_line/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import aspect, scene_at

__all__ = ["scene_light", "line", "TOE", "INK", "D65_WHITE"]

TOE = 0.03  # base density of the two films: neither gets clearer or denser than this allows
INK = 5.64727776  # density 1.7 of a full line as a power of 2 (1.7 · log2 10)
D65_WHITE = np.array([0.95047, 1.0, 1.08883])  # without a pack and in the viewfinder, as in haze


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def line(scene: np.ndarray, p: np.ndarray, r: np.ndarray, threshold: float) -> np.ndarray:
    """Density share a (0 … 1) of the line film at p: smoothstep(t, t + 0.8, log2 S) with the light S behind the
    sandwich (12 directions at the distance r in uv)."""
    total = np.zeros(p.shape[:-1])
    for k in range(12):
        a = 0.52359878 * k
        total += 1.0 / (np.maximum(scene_at(scene, p - r * np.array([np.cos(a), np.sin(a)]))[..., 1], 0.0) + TOE)
    s = (np.maximum(scene_at(scene, p)[..., 1], 0.0) + TOE) * total / 12.0
    return _smoothstep(threshold, threshold + 0.8, np.log2(s))


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light; ctx: p (h, w, 2) position in uv. u: amount (0 = off), width_mm, threshold (EV), width,
    height, scene (unshifted scene), scene_white (XYZ of the scene light, default D65), viewfinder (always D65)."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0:  # off: like mod_tone_line[0].x = 0
        return xyz
    um = float(np.float32(1000.0) * np.float32(np.clip(u["width_mm"], 0.02, 0.4)))
    t = float(np.float32(np.clip(u["threshold"], 0.2, 2.0)))
    white = np.asarray(D65_WHITE if u.get("viewfinder", False) else u.get("scene_white", D65_WHITE), np.float64)
    a = line(u["scene"], np.asarray(ctx["p"], np.float64), um / (36000.0 * aspect(u)), t)
    x = np.asarray(xyz, np.float64)
    out = x + (white / white[1] * 2.0 ** (-INK * a)[..., None] - x) * amount
    return out.astype(np.result_type(xyz, np.float32), copy=False)
