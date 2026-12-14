"""Spectral sensitivity of early photographic plates, shared by the modules collodion (wet plate, ortho 0 … 1) and
daguerreotype (iodized silver plate, blue only). Same weights as PLATE_W_BLUE / PLATE_W_ORTHO in
engine/shaders/film_common.glsl. Analytic weights on linear sRGB (each sums to 1, neutral gray stays), not measured."""

from __future__ import annotations

import numpy as np

# W_BLUE and W_ORTHO are used only through plate_weights, dim_ev only by the renderer (modules get the frame entry dim_ev),
# hence not in __all__
__all__ = ["auto_exposure", "plate_weights"]

W_BLUE = np.array([0.00, 0.12, 0.88])  # silver halide without sensitizer: blue only
W_ORTHO = np.array([0.02, 0.48, 0.50])  # orthochromatic: blue and green, blind to red


def plate_weights(ortho: float) -> np.ndarray:
    """Sensitivity weights on linear sRGB (sum 1) for ortho 0 (blue only) … 1 (orthochromatic)."""
    o = float(np.clip(ortho, 0.0, 1.0))
    return W_BLUE + (W_ORTHO - W_BLUE) * o


# Longer exposure in low light (controls collodion.auto_exposure, sequence.auto_exposure), like engine/src/film/plate.h
MID_GREY = 0.18
DIM_START_EV = 1.5  # missing light from which the exposure gets longer; warm daylight scenes stay below
DIM_SLOPE = 1.25
DIM_MAX_EV = 1.7  # longest exposure: the noise of a night photo stays believable
LUMA = np.array([0.2126, 0.7152, 0.0722])


def dim_ev(rgb: np.ndarray, w: np.ndarray) -> float:
    """Light that a plate with the weights w is missing, in EV, from a brightness grid (gh, gw, 3) in linear sRGB
    (raw.luma_grid per channel): log2(0.18 / P) + log2(Y / P). P and Y are the center-weighted geometric means (grid_meter)
    of the light that the plate and the eye see. The second term counts the color of the light once more: the metering already
    lifts a night photo to mid gray for the eye, so the first term alone hardly sees the lamp light."""
    from ..sources.raw import grid_meter

    ev = [np.log2(max(grid_meter(np.maximum(rgb @ v, 0.0).astype(np.float32)), 1e-12)) for v in (w, LUMA)]
    return float(np.log2(MID_GREY) + ev[1] - 2.0 * ev[0])


def auto_exposure(amount: float, dim: float) -> float:
    """Factor of the longer exposure (>= 1) for the control amount (0 ... 1) and the missing light dim in EV."""
    a = float(np.clip(amount, 0.0, 1.0))
    return float(2.0 ** (a * np.clip(DIM_SLOPE * (dim - DIM_START_EV), 0.0, DIM_MAX_EV)))
