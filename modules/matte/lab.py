"""Lab reference of matte (hook print.color), same computation as pack_matte (modules/matte/engine.cpp) and
modules/matte/stage.glsl.

Formerly the computation lived in preview.py (matte); it was moved here unchanged.
"""

from __future__ import annotations

import numpy as np

__all__ = ["print_color"]

MATTE_BLACK = 0.04  # matte 1: black at 0.04 linear (engine kMatteBlack)


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (unused). u: amount (0 … 1).

    Output m + (1 − m)·c with m = 0.04·amount; black raised, white stays. m = 0: c unchanged (like
    mod_matte[0].x = 0).
    """
    m = np.float32(MATTE_BLACK * np.clip(u["amount"], 0.0, 1.0))
    return c if m == 0 else m + (1 - m) * c
