"""Lab reference of the instant film chemistry (hook aging.color), same computation as modules/instant_chem/stage.glsl and
pack_instant_chem (modules/instant_chem/engine.cpp). Only fixed smooth functions, no randomness (exact parity)."""

from __future__ import annotations

import numpy as np

__all__ = ["aging_color", "cast_gain", "spread_coords", "undeveloped"]

BLANK = np.array([0.80, 0.80, 0.76])  # undeveloped: light, slightly warm (linear)
WAVES = ((0.35, 6.0, 3.4, 0.4), (0.25, -10.6, 8.2, 2.2), (0.20, 17.8, -4.6, 4.1), (0.12, -27.4, -18.2, 1.3),
         (0.08, 42.6, 13.4, 5.6))  # amplitude, wave vector over (a, s), phase
BANDS = ((0.6, 45.9, 0.4), (0.3, 112.5, 2.1), (0.1, 257.6, 4.0))  # amplitude, frequency over s, phase


def cast_gain(cast: float) -> np.ndarray:
    """Gain per channel (3,): exp(cast · (−0.12, 0.02, 0.05)), normalized to luminance 1 (Rec. 709 weights)."""
    g = np.exp(float(cast) * np.array([-0.12, 0.02, 0.05]))
    return g / (0.2126 * g[0] + 0.7152 * g[1] + 0.0722 * g[2])


def spread_coords(px: np.ndarray, w: float, h: float, um: float, frame: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """a (N,) −1 … 1 across and s (N,) 0 (pod) … 1 (far edge) along the long axis of the frame; pod at the end with the
    larger coordinate. The lab renders unrotated (no swap of the crop as in the viewfinder)."""
    size = np.array([w, h])
    q = (np.asarray(px, np.float64) - 0.5 * size) * um
    hf = 0.5 * size * frame * um
    wide = hf[0] >= hf[1]
    a = q[:, 1] / hf[1] if wide else q[:, 0] / hf[0]
    s = 0.5 * (1.0 - (q[:, 0] / hf[0] if wide else q[:, 1] / hf[1]))
    return a, s


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def undeveloped(a: np.ndarray, s: np.ndarray, amount: float) -> np.ndarray:
    """Weight (N,) of the blank beyond the reagent front 1 − amount · (0.05 + 0.15 · a⁴) + 0.04 · amount · n(a, s)."""
    n = sum(amp * np.sin(a * ka + s * ks + ph) for amp, ka, ks, ph in WAVES)
    front = 1.0 - amount * (0.05 + 0.15 * a**4) + 0.04 * amount * n
    return 0.9 * _smoothstep(front - 0.03, front + 0.03, s)


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear); ctx: px (N, 2) pixel centers in the output image. u: amount (0 … 1), cast (−1 … 1),
    um_per_px, frame_w, frame_h (crop), width, height. Off (amount 0 and cast 0): c unchanged."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    cast = float(np.clip(u["cast"], -1.0, 1.0))
    if not (amount > 0.0 or cast != 0.0):  # off: like mod_instant_chem[0].x = 0
        return c
    o = np.asarray(c, np.float64) * cast_gain(cast)
    if amount > 0.0:
        frame = np.array([np.clip(u.get("frame_w", 1.0), 1e-3, 1.0), np.clip(u.get("frame_h", 1.0), 1e-3, 1.0)])
        a, s = spread_coords(ctx["px"], float(u["width"]), float(u["height"]), float(u["um_per_px"]), frame)
        bands = sum(amp * np.sin(k * s + ph) for amp, k, ph in BANDS)
        o = o * (1.0 + 0.04 * amount * bands)[:, None]
        m = undeveloped(a, s, amount)[:, None]
        o = o + (BLANK - o) * m
    return o.astype(np.result_type(c, np.float32), copy=False)
