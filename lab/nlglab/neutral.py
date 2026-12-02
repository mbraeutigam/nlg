"""Neutral output of the film "Standard" (docs/45): calculation steps for lab, lab baking and engine.

The film exposes its layers with the standard spectral values x̄, ȳ, z̄ and develops them with the same curve. The
output converts the densities back to exposure via the curve, derives the scene XYZ from them, adapts to the
scene light (CAT16 to D65) and outputs linear sRGB; the neutral tone curve follows:
f(c) = a·c^γ / (1 + a·c^γ) with c = value / 0.18, a = g / (1 − g) and γ = toneContrast, so that mid gray gets the
value g; γ makes the curve steeper at the gray card (slope γ·(1 − g)) without shifting mid gray.

The preview gets the inverse per layer as a 1D table (relative exposure over density, 1024 sample points); the
matrix to sRGB and the tone curve are computed by the shader. A 3D table B with 33 sample points is not enough here:
Close to the fog, the inverse is very steep. Only numpy, no plugins: pack_bake.py uses the same functions,
engine/src/film/pack.cpp recomputes them.
"""

from __future__ import annotations

import numpy as np

CAT16 = np.array([[0.401288, 0.650173, -0.051461], [-0.250268, 1.204414, 0.045854], [-0.002079, 0.048952, 0.953127]])
SRGB_FROM_XYZ = np.array([[3.2404542, -1.5371385, -0.4985314], [-0.9692660, 1.8760108, 0.0415560],
                          [0.0556434, -0.2040259, 1.0572252]])
STEP_MIN = 1e-6  # smallest density step between two sample points of the inverse
GAMMA_MIN = 0.3  # shoulder: the inverse ends at the last point with slope dD/dlog H ≥ GAMMA_MIN


def inverse_points(d: np.ndarray, lo: float, hi: float) -> tuple[np.ndarray, np.ndarray]:
    """Sample points of the inverse of a rising curve, sampled evenly over log H from lo to hi.

    Flat sections (fog, shoulder) have no inverse: a sample point counts only if its density exceeds the last one taken
    by more than STEP_MIN. At the top, the inverse ends at the last point where the curve still rises with at least
    GAMMA_MIN: in the flat shoulder it turned tiny density differences between the layers (grain, noise) into huge
    exposure differences, and very bright warm highlights turned cyan (2026-11-19). Above that, the exposure
    clamps and all layers end up at white. Returns (density, log H), both strictly rising."""
    x = np.linspace(lo, hi, len(d))
    d = np.asarray(d, float)
    steep = np.flatnonzero(np.diff(d) / np.diff(x) >= GAMMA_MIN)
    end = int(steep[-1]) + 1 if steep.size else len(d) - 1  # last point with a steep stretch before it
    keep = [0]
    for j in range(1, end + 1):
        if d[j] > d[keep[-1]] + STEP_MIN:
            keep.append(j)
    return np.asarray(d, float)[keep], x[keep]


def invert(d: np.ndarray, lo: float, hi: float, amounts: np.ndarray) -> np.ndarray:
    """log H for dye amounts (clamped at the edge) via the curve d (sampled from lo to hi)."""
    dp, xp = inverse_points(d, lo, hi)
    return np.interp(amounts, dp, xp)


def to_srgb(src_white: np.ndarray, d65_white: np.ndarray, xyz_white: np.ndarray) -> np.ndarray:
    """Matrix relative layer exposure → linear sRGB: layer k times the XYZ white of the reference light gives the scene
    XYZ, CAT16 from the white of the scene light (src_white) to D65, then sRGB."""
    cat = np.linalg.inv(CAT16) @ np.diag((CAT16 @ d65_white) / (CAT16 @ src_white)) @ CAT16
    return SRGB_FROM_XYZ @ cat @ np.diag(xyz_white)


def log_rel(amounts: np.ndarray, curves: np.ndarray, ranges, log10_h_mid: float) -> np.ndarray:
    """Dye amounts (N, 3) → log10 of the exposure per layer relative to the gray card at nominal exposure.
    curves (3, n): curves per layer over their range ranges[k] = (lo, hi)."""
    out = np.empty((len(amounts), 3))
    for k in range(3):
        out[:, k] = invert(curves[k], ranges[k][0], ranges[k][1], amounts[:, k]) - log10_h_mid
    return out


def rel_table(curves: np.ndarray, ranges, log10_h_mid: float, amount_max, n: int = 1024) -> np.ndarray:
    """Table (3, n): relative exposure 0.18·10^(log H − log H_gray) per layer at the densities 0 … amount_max[k]."""
    out = np.empty((3, n))
    for k in range(3):
        a = np.linspace(0.0, amount_max[k], n)
        out[k] = 0.18 * 10.0 ** (invert(curves[k], ranges[k][0], ranges[k][1], a) - log10_h_mid)
    return out


def from_log_rel(e: np.ndarray, matrix: np.ndarray) -> np.ndarray:
    """log10 of the relative exposure → linear sRGB, mid gray at nominal exposure = 0.18."""
    return (0.18 * 10.0**e) @ matrix.T


def tone_keep_hue(lin: np.ndarray, mid_grey: float, strength: float, contrast: float = 1.0) -> np.ndarray:
    """Like tone, but with preserved hue for very saturated colors (hue.py); γ·(1 − g) is the slope at the gray card."""
    from .hue import keep_hue_lin

    return keep_hue_lin(tone(lin, mid_grey, contrast), lin, lambda x: tone(x, mid_grey, contrast),
                        contrast * (1.0 - mid_grey), strength)


def tone(lin: np.ndarray, mid_grey: float, contrast: float = 1.0) -> np.ndarray:
    """Neutral tone curve f(c) = a·c^γ / (1 + a·c^γ), γ = contrast; with γ = 1 like the reference of the preset strength
    (engine/shaders/film_common.glsl, neutral_color)."""
    a = mid_grey / (1.0 - mid_grey)
    c = (np.maximum(lin, 0.0) / 0.18) ** contrast
    return a * c / (1.0 + a * c)
