"""Shared helpers of the lab tests."""

from __future__ import annotations

import numpy as np

from nlglab.output import linear_srgb_to_lab


def delta_e(a: np.ndarray, b: np.ndarray) -> np.ndarray:
    """ΔE2000 per pixel between two linear sRGB images; negative values count as 0."""
    import colour

    return colour.delta_E(linear_srgb_to_lab(np.clip(a, 0, None).reshape(-1, 3)),
                          linear_srgb_to_lab(np.clip(b, 0, None).reshape(-1, 3)), method="CIE 2000")
