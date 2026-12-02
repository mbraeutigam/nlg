"""Lab reference of the highlights (hook print.color), same computation as pack_highlights (modules/highlights/engine.cpp)
and modules/highlights/stage.glsl.

Previously the computation lived in preview.py (highlights); it was moved here unchanged.
"""

from __future__ import annotations

import numpy as np

__all__ = ["print_color"]

HIGHLIGHTS_GAIN = 0.3  # highlights: bend k per step (engine kHighlightsGain)
LUMA = np.array([0.2126, 0.7152, 0.0722], np.float32)


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (unused). u: amount (−3 … +3).

    Y' = Y + k·t·(1 − t)·0.82 with t = (Y − 0.18)/0.82, k = 0.3·amount; middle gray and white stay, hue stays.
    amount 0: c unchanged (like mod_highlights[0].x = 0).
    """
    k = np.float32(HIGHLIGHTS_GAIN * np.clip(u["amount"], -3.0, 3.0))
    if k == 0:
        return c
    y = c @ LUMA
    t = (y - np.float32(0.18)) / np.float32(0.82)
    f = (y + k * t * (1 - t) * np.float32(0.82)) / np.maximum(y, np.float32(1e-12))
    return c * np.where((y > 0.18) & (y < 1.0), f, np.float32(1.0))[:, None]
