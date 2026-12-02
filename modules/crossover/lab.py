"""Lab reference of the color crossover (hook negative.density), same computation as pack_crossover
(modules/crossover/engine.cpp) and modules/crossover/stage.glsl. The lab did not compute the color crossover before."""

from __future__ import annotations

import numpy as np

__all__ = ["negative_density", "offsets"]

LOG10_2 = np.log10(2.0)


def _hue_y1(deg: float) -> np.ndarray:
    """Hue (degrees) → linear sRGB with brightness 1 (HSV with S = V = 1, then divided by Y), like hue_rgb."""
    h = ((deg % 360.0) + 360.0) % 360.0 / 60.0
    x = 1.0 - abs(h % 2.0 - 1.0)
    c = ([1, x, 0] if h < 1 else [x, 1, 0] if h < 2 else [0, 1, x] if h < 3 else [0, x, 1] if h < 4
         else [x, 0, 1] if h < 5 else [1, 0, x])
    c = np.asarray(c, dtype=np.float64)
    return c / max(0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2], 1e-3)


def offsets(hue: float, amount: float, sign: float) -> np.ndarray:
    """Density offset per layer for a hue: sign · 0.12 · amount · (c − m) / m with c = color (brightness 1),
    m = mean of the channels; amount limited to 0 … 1."""
    c = _hue_y1(float(hue))
    m = c.mean()
    return sign * 0.12 * float(np.clip(amount, 0.0, 1.0)) * (c - m) / max(m, 1e-3)


def negative_density(dens: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """dens (h, w, 3) density after negative.develop; ctx: log_h (h, w, 3) log10 H per layer, px (unused).

    u: shadow_hue, shadow, high_hue, high (hue in degrees or strength 0 … 1 for shadows and highlights),
    exposure_offset (log10 h_white + EV · log10 2, like f.expo.y), manifest (output.kind: black-and-white paper off, slide
    with reversed sign). Off (both strengths 0 or black-and-white paper): dens unchanged (like mod_crossover[0].x = 0).
    """
    kind = ((u.get("manifest") or {}).get("output") or {}).get("kind")
    if kind == "paper" or not (u["shadow"] > 0.0 or u["high"] > 0.0):
        return dens
    sign = -1.0 if kind == "projection" else 1.0
    lo = offsets(u["shadow_hue"], u["shadow"], sign)
    hi = offsets(u["high_hue"], u["high"], sign)
    log_h = np.asarray(ctx["log_h"], dtype=np.float64)
    stops = (log_h.mean(axis=-1) - (float(u["exposure_offset"]) + np.log10(0.18))) / LOG10_2
    t = np.clip((stops + 3.0) / 6.0, 0.0, 1.0)
    w = (t * t * (3.0 - 2.0 * t))[..., None]
    out = np.maximum(np.asarray(dens, dtype=np.float64) + lo + (hi - lo) * w, 0.0)
    return out.astype(np.result_type(dens, np.float32), copy=False)
