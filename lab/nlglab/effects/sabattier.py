"""Sabattier (13, §6.4): development progress and Mackie lines, shared by the modules sabattier_film and
sabattier_paper. Until Plan 5b, task 5 in nlglab.modkit; moved here verbatim (scope cut 7)."""

from __future__ import annotations

import numpy as np
from scipy import ndimage

__all__ = ["mackie", "mackie_source", "sabattier_partial", "sabattier_remaining"]

K_RATE = 3.0  # development progress after Nietz: p(τ) = (1 − e^(−kτ)) / (1 − e^(−k)), k = 3


def sabattier_partial(tau: float) -> float:
    """Fraction p(τ) of the final density that the first image has reached at time τ (0 … 1 of the development time)."""
    # formerly nlglab.plugins.sabattier.partial (pack_creative._partial computed the same)
    return (1.0 - np.exp(-K_RATE * tau)) / (1.0 - np.exp(-K_RATE))


def sabattier_remaining(tau: float) -> float:
    """Fraction of the final density that a fresh image reaches in the remaining time 1 − τ: p(1 − τ)."""
    # formerly nlglab.plugins.sabattier.remaining
    return sabattier_partial(1.0 - tau)


def mackie(d2: np.ndarray, d1t: np.ndarray, strength: float, sigma_px: float,
           around: np.ndarray | None = None) -> np.ndarray:
    """Mackie lines: d₂ · e^(−strength · max(0, G_σ ⊛ d₁τ − d₁τ)) for densities (h, w), σ = sigma_px pixels.

    Bromide from dense areas of the first image d₁τ inhibits the development of the second image d₂ next to them.
    Without strength or below σ 0.3 px, d2 comes back unchanged. around: already blurred source G_σ ⊛ d₁τ (h, w),
    e.g. that of the main image from frame_prepass (like the source shaders sabattier_film_src and sabattier_paper_src
    of the engine); None = computed from d1t.
    """
    # formerly nlglab.plugins.sabattier.mackie
    if strength <= 0 or sigma_px < 0.3:
        return d2
    if around is None:
        around = mackie_source(d1t, sigma_px)
    return d2 * np.exp(-strength * np.maximum(0.0, around - d1t))


def mackie_source(d1t: np.ndarray, sigma_px: float) -> np.ndarray:
    """Source of the Mackie lines: G_σ ⊛ d₁τ (h, w), edge `nearest` (for mackie(…, around=…))."""
    return ndimage.gaussian_filter(d1t, sigma_px, mode="nearest")
