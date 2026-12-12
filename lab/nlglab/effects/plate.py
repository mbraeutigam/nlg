"""Spectral sensitivity of early photographic plates, shared by the modules collodion (wet plate, ortho 0 … 1) and
daguerreotype (iodized silver plate, blue only). Same weights as PLATE_W_BLUE / PLATE_W_ORTHO in
engine/shaders/film_common.glsl. Analytic weights on linear sRGB (each sums to 1, neutral gray stays), not measured."""

from __future__ import annotations

import numpy as np

# W_BLUE and W_ORTHO are used only through plate_weights, hence not in __all__
__all__ = ["plate_weights"]

W_BLUE = np.array([0.00, 0.12, 0.88])  # silver halide without sensitizer: blue only
W_ORTHO = np.array([0.02, 0.48, 0.50])  # orthochromatic: blue and green, blind to red


def plate_weights(ortho: float) -> np.ndarray:
    """Sensitivity weights on linear sRGB (sum 1) for ortho 0 (blue only) … 1 (orthochromatic)."""
    o = float(np.clip(ortho, 0.0, 1.0))
    return W_BLUE + (W_ORTHO - W_BLUE) * o
