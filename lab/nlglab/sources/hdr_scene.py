"""Synthetic backlit scene for dynamic range and de-halo tests (docs/10, §5.4).

Dark wall (reflectance 4 %) with a bright window (luminance 40 times the gray card) and
a gray card (18 %) in the room. Result: XYZ under the given illuminant (gray card = 0.18).
"""

from __future__ import annotations

import numpy as np

from ..spectral import cmfs

WINDOW = (slice(60, 180), slice(140, 300))  # rows, columns
CARD = (slice(150, 200), slice(40, 90))


def scene(illuminant: np.ndarray, h: int = 240, w: int = 440, window_gain: float = 40.0) -> np.ndarray:
    weights = illuminant[:, None] * cmfs()
    white = np.ones(len(illuminant)) @ weights
    img = np.empty((h, w, 3))
    img[:] = 0.04 * white
    img[WINDOW] = 0.18 * window_gain * white
    img[CARD] = 0.18 * white
    return img


def halo_overshoot(lum: np.ndarray, near: tuple[int, int] = (2, 30), far: tuple[int, int] = (60, 100)) -> float:
    """Largest deviation (bright or dark) of the wall right next to the window edges from the wall farther away (in L*)."""
    from ..output import linear_srgb_to_lab

    rows = slice(WINDOW[0].start + 20, WINDOW[0].stop - 20)
    L = linear_srgb_to_lab(np.repeat(lum[..., None], 3, axis=-1))[..., 0]
    left, right = WINDOW[1].start, WINDOW[1].stop
    near_l = L[rows, left - near[1] : left - near[0]]
    near_r = L[rows, right + near[0] : right + near[1]]
    far_l = L[rows, max(0, left - far[1]) : left - far[0]]
    far_r = L[rows, right + far[0] : right + far[1]]
    ref_l, ref_r = np.median(far_l), np.median(far_r)
    return float(max(np.abs(near_l - ref_l).max(), np.abs(near_r - ref_r).max()))
