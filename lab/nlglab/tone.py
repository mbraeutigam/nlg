"""Dynamic range mapping, de-halo and sharpening (docs/10).

All dynamic range methods work on the log10 luminance L of the reconstructed scan exposure
(relative to the gray card) and return an adjustment Δ(x) in log10 units. The caller applies
Δ equally to all channels; this preserves the color ratios.
"""

from __future__ import annotations

from typing import Callable

import numpy as np
from scipy import ndimage

LOG2 = np.log10(2.0)


# --- Basic building blocks ------------------------------------------------------------------

def box(img: np.ndarray, r: int) -> np.ndarray:
    return ndimage.uniform_filter(img, size=2 * r + 1, mode="nearest")


def guided_filter(guide: np.ndarray, src: np.ndarray, r: int, eps: float) -> np.ndarray:
    """Guided filter after He, Sun & Tang (2013)."""
    r = max(1, int(r))
    mi, ms = box(guide, r), box(src, r)
    var = box(guide * guide, r) - mi * mi
    cov = box(guide * src, r) - mi * ms
    a = cov / (var + eps)
    b = ms - a * mi
    return box(a, r) * guide + box(b, r)


def _down(img: np.ndarray) -> np.ndarray:
    return ndimage.gaussian_filter(img, 1.0, mode="nearest")[::2, ::2]


def _up(img: np.ndarray, shape) -> np.ndarray:
    z = ndimage.zoom(img, (shape[0] / img.shape[0], shape[1] / img.shape[1]), order=1)
    return z[: shape[0], : shape[1]]


def gaussian_pyramid(img: np.ndarray, levels: int) -> list[np.ndarray]:
    pyr = [img]
    for _ in range(levels - 1):
        pyr.append(_down(pyr[-1]))
    return pyr


def laplacian_pyramid(img: np.ndarray, levels: int) -> list[np.ndarray]:
    g = gaussian_pyramid(img, levels)
    return [g[i] - _up(g[i + 1], g[i].shape) for i in range(levels - 1)] + [g[-1]]


def collapse(pyr: list[np.ndarray]) -> np.ndarray:
    img = pyr[-1]
    for lev in reversed(pyr[:-1]):
        img = lev + _up(img, lev.shape)
    return img


def _levels(shape) -> int:
    return max(3, int(np.log2(min(shape))) - 3)


# --- Methods --------------------------------------------------------------------------------

def exposure_fusion(L: np.ndarray, curve: Callable, inverse: Callable, evs=(-2, -1, 0, 1, 2)) -> np.ndarray:
    """Exposure fusion (Mertens, Kautz & Van Reeth 2007) of synthetic exposures of the output curve."""
    imgs, weights = [], []
    for ev in evs:
        v = np.clip(curve(L + ev * LOG2), 1e-6, 1.0) ** (1 / 2.2)  # perceptually near-uniform
        lap = np.abs(ndimage.laplace(v))
        well = np.exp(-((v - 0.5) ** 2) / (2 * 0.2**2))
        imgs.append(v)
        weights.append((lap + 1e-3) * well)
    wsum = np.sum(weights, axis=0) + 1e-12
    levels = _levels(L.shape)
    fused = None
    for v, w in zip(imgs, weights):
        lp = laplacian_pyramid(v, levels)
        gp = gaussian_pyramid(w / wsum, levels)
        part = [a * b for a, b in zip(lp, gp)]
        fused = part if fused is None else [f + p for f, p in zip(fused, part)]
    out = np.clip(collapse(fused), 1e-6, 1.0) ** 2.2
    return inverse(out) - L


def local_laplacian(L: np.ndarray, sigma_r: float = 0.3, beta: float = 0.3, k: int = 10,
                    residual_factor: float = 0.4) -> np.ndarray:
    """Fast local Laplacian filter (Aubry et al. 2014): large differences compressed (β),
    details below σ_r unchanged; the coarse pyramid residual is compressed around the median so that
    the large-scale range also drops (otherwise it would be preserved and edges would turn into ramps)."""
    levels = max(3, int(np.log2(min(L.shape))) - 1)  # full depth: residual only a few pixels
    g_in = gaussian_pyramid(L, levels)
    lo, hi = float(L.min()), float(L.max())
    gammas = np.linspace(lo, hi, k)
    laps = []
    for g in gammas:
        d = L - g
        remap = np.where(np.abs(d) <= sigma_r, L, g + np.sign(d) * (sigma_r + beta * (np.abs(d) - sigma_r)))
        laps.append(laplacian_pyramid(remap, levels))
    out = []
    step = (hi - lo) / (k - 1) if k > 1 else 1.0
    for lev in range(levels - 1):
        gv = g_in[lev]
        pos = np.clip((gv - lo) / max(step, 1e-9), 0, k - 1 - 1e-6)
        j = pos.astype(int)
        t = pos - j
        stack = np.stack([laps[i][lev] for i in range(k)])
        a = np.take_along_axis(stack, j[None], 0)[0]
        b = np.take_along_axis(stack, np.minimum(j + 1, k - 1)[None], 0)[0]
        out.append((1 - t) * a + t * b)
    residual = g_in[-1]
    anchor = float(np.median(L))
    out.append(anchor + (residual - anchor) * residual_factor)  # compress the large-scale range
    return collapse(out) - L


def _base_compress(L: np.ndarray, base: np.ndarray, factor: float = 0.4) -> np.ndarray:
    anchor = float(np.median(base))
    return (anchor + (base - anchor) * factor) - base


def bilateral_base(L: np.ndarray, sigma_s: float, sigma_r: float = 0.4, k: int = 12) -> np.ndarray:
    """Fast bilateral filter (Durand & Dorsey 2002, piecewise linear)."""
    f = max(1, int(sigma_s / 4))
    small = L[::f, ::f]
    lo, hi = float(L.min()), float(L.max())
    levels = np.linspace(lo, hi, k)
    res = []
    for lv in levels:
        w = np.exp(-((small - lv) ** 2) / (2 * sigma_r**2))
        num = ndimage.gaussian_filter(w * small, sigma_s / f, mode="nearest")
        den = ndimage.gaussian_filter(w, sigma_s / f, mode="nearest") + 1e-12
        res.append(_up(num / den, L.shape))
    stack = np.stack(res)
    pos = np.clip((L - lo) / max((hi - lo) / (k - 1), 1e-9), 0, k - 1 - 1e-6)
    j = pos.astype(int)
    t = pos - j
    a = np.take_along_axis(stack, j[None], 0)[0]
    b = np.take_along_axis(stack, np.minimum(j + 1, k - 1)[None], 0)[0]
    return (1 - t) * a + t * b


def reinhard_global(L: np.ndarray) -> np.ndarray:
    y = 10.0**L
    white = float(np.percentile(y, 99.9))

    def f(v):
        return v * (1 + v / white**2) / (1 + v)

    return np.log10(np.maximum(f(y) / f(1.0), 1e-9)) - L


ALGORITHMS = ("exposure-fusion", "local-laplacian", "bilateral", "guided", "dodge", "reinhard", "none")


def dynamics_delta(L: np.ndarray, algorithm: str, curve, inverse) -> tuple[np.ndarray, float]:
    """Adjustment Δ at full strength and the radius (px) at which the method works."""
    size = max(L.shape)
    r_base = 0.03 * size
    if algorithm == "exposure-fusion":
        return exposure_fusion(L, curve, inverse), r_base
    if algorithm == "local-laplacian":
        return local_laplacian(L), r_base
    if algorithm == "bilateral":
        return _base_compress(L, bilateral_base(L, r_base)), r_base
    if algorithm == "guided":
        return _base_compress(L, guided_filter(L, L, int(r_base), 0.01)), r_base
    if algorithm == "dodge":
        base = ndimage.gaussian_filter(L, r_base, mode="nearest")
        return -(base - float(np.median(base))) * 0.6, r_base
    if algorithm == "reinhard":
        return reinhard_global(L), 0.0
    return np.zeros_like(L), 0.0


def joint_bilateral(guide: np.ndarray, src: np.ndarray, sigma_s: float, sigma_r: float, k: int = 16) -> np.ndarray:
    """Edge-preserving smoothing of src, steered by guide (piecewise linear bilateral grid)."""
    f = max(1, int(sigma_s / 6))
    g_small, s_small = guide[::f, ::f], src[::f, ::f]
    lo, hi = float(guide.min()), float(guide.max())
    levels = np.linspace(lo, hi, k)
    res = []
    for lv in levels:
        w = np.exp(-((g_small - lv) ** 2) / (2 * sigma_r**2))
        num = ndimage.gaussian_filter(w * s_small, sigma_s / f, mode="nearest")
        den = ndimage.gaussian_filter(w, sigma_s / f, mode="nearest") + 1e-12
        res.append(_up(num / den, guide.shape))
    stack = np.stack(res)
    pos = np.clip((guide - lo) / max((hi - lo) / (k - 1), 1e-9), 0, k - 1 - 1e-6)
    j = pos.astype(int)
    t_ = pos - j
    a = np.take_along_axis(stack, j[None], 0)[0]
    b = np.take_along_axis(stack, np.minimum(j + 1, k - 1)[None], 0)[0]
    return (1 - t_) * a + t_ * b


def dehalo(L: np.ndarray, delta: np.ndarray, r_base: float, amount: float = 1.0, k: float = 0.1) -> np.ndarray:
    """De-halo (docs/10, §5.2).

    1. The adjustment Δ is averaged over large areas in an edge-preserving way (joint bilateral,
       guide = input log luminance). Each image area receives the mean adjustment of its
       region; the fringe that a blurred base produces at edges disappears.
    2. Finer edge-preserving smoothing (guided filter) preserves medium structures.
    3. Limiting to the local value range (no overshoots).
    """
    if r_base <= 0 or amount <= 0:
        return delta
    d = joint_bilateral(L, delta, sigma_s=4.0 * r_base, sigma_r=0.1)
    d = guided_filter(L, d, int(max(1, r_base / 4)), 0.002)
    out = L + d
    lo = ndimage.minimum_filter(L, 5) + ndimage.minimum_filter(d, 5)
    hi = ndimage.maximum_filter(L, 5) + ndimage.maximum_filter(d, 5)
    span = (hi - lo) * k
    out = np.clip(out, lo - span, hi + span)
    return (1 - amount) * delta + amount * (out - L)


# --- Sharpening ------------------------------------------------------------------------------

SHARPEN = ("none", "usm", "edge-aware")


def sharpen(y: np.ndarray, algorithm: str, amount: float, radius_px: float, edge_guide: np.ndarray | None = None) -> np.ndarray:
    """Sharpening on perceptually near-uniform luminance with halo protection (limited to local min/max)."""
    if algorithm == "none" or amount <= 0:
        return y
    v = np.clip(y, 0, None) ** (1 / 2.2)
    detail = v - ndimage.gaussian_filter(v, max(radius_px, 0.3), mode="nearest")
    if algorithm == "edge-aware" and edge_guide is not None:
        g = np.hypot(*np.gradient(ndimage.gaussian_filter(edge_guide, 1.0)))
        detail = detail * (g / (g + np.percentile(g, 75) + 1e-9))
    out = v + amount * detail
    lo = ndimage.minimum_filter(v, 3)
    hi = ndimage.maximum_filter(v, 3)
    out = np.clip(out, lo - 0.02, hi + 0.02)
    return np.clip(out, 0, None) ** 2.2
