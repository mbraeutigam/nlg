"""Lab reference of split toning (hook print.color), same computation as pack_split_tone
(modules/split_tone/engine.cpp) and modules/split_tone/stage.glsl.

Previously the computation lived in preview.py (split_tone, tone_factor); it was moved here unchanged.
"""

from __future__ import annotations

import numpy as np

from nlglab.masks import smoothstep

__all__ = ["print_color", "tone_factor"]

SPLIT_BALANCE_STOPS = 1.0  # balance 1 shifts the center by 1 stop (engine kSplitBalanceStops)
SPLIT_BALANCE_SHIFT = 1.5  # up to here only shifting the center (share of shadows 80 … 20 %)
SPLIT_BALANCE_MAX = 2.5  # entirely one color (share of shadows 100 or 0 %)
LUMA = np.array([0.2126, 0.7152, 0.0722], np.float32)


def tone_factor(hue: float, amount: float) -> np.ndarray:
    """Hue as a half-saturated color with brightness 1, (color − 1)·strength per channel (like the engine)."""
    h = (hue % 360.0) / 60.0
    x = 1.0 - abs(h % 2.0 - 1.0)
    c = [(1, x, 0), (x, 1, 0), (0, 1, x), (0, x, 1), (x, 0, 1), (1, 0, x)][min(int(h), 5)]
    t = 0.5 + 0.5 * np.asarray(c, np.float32)
    return np.float32(np.clip(amount, 0.0, 1.0)) * (t / (t @ LUMA) - 1.0)


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (unused). u: shadow_hue, shadow, high_hue, high (hue in degrees
    or strength 0 … 1), balance (−2.5 … +2.5).

    Weight of the highlights w = smoothstep(−2.5, 2.5, log2(Y/0.18) − center), center = −balance stops (up to ±1.5, beyond
    that transition to uniform up to ±2.5); factor 1 + (1 − w)·lo + w·hi, brought back to Y; faded out toward white
    (Y 0.9 … 1). Both strengths 0: c unchanged (like mod_split_tone[0].x = 0).
    """
    if u["shadow"] <= 0 and u["high"] <= 0:
        return c
    lo, hi = tone_factor(u["shadow_hue"], u["shadow"]), tone_factor(u["high_hue"], u["high"])
    y = c @ LUMA
    ok = (y > 1e-6) & (y < 1.0)
    ys = np.where(ok, y, np.float32(0.18))

    def smooth(e0, e1, x):
        return smoothstep((x - e0) / (e1 - e0))

    b = float(np.clip(u["balance"], -SPLIT_BALANCE_MAX, SPLIT_BALANCE_MAX))
    centre = -SPLIT_BALANCE_STOPS * float(np.clip(b, -SPLIT_BALANCE_SHIFT, SPLIT_BALANCE_SHIFT))
    e = float(np.clip((abs(b) - SPLIT_BALANCE_SHIFT) / (SPLIT_BALANCE_MAX - SPLIT_BALANCE_SHIFT), 0.0, 1.0))
    w = smooth(-2.5, 2.5, np.log2(ys / np.float32(0.18)) - np.float32(centre))[:, None]
    w = w * (1 - e) + (1.0 if b > 0 else 0.0) * e  # beyond 80/20: transition to uniform toning
    t = c * (1.0 + (1 - w) * lo + w * hi)
    yt = t @ LUMA
    t = np.maximum(t, 0.0) * (y / np.maximum(yt, np.float32(1e-6)))[:, None]
    fade = smooth(0.9, 1.0, y)[:, None]
    res = t * (1 - fade) + c * fade
    return np.where(ok[:, None], res, c).astype(c.dtype)
