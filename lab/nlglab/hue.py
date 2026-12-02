"""Preserving hue in the output curve (2026-11-18): lab, preview chain and engine (film_common.glsl, keep_hue).

A per-channel output curve compresses only the brightest channel into the shoulder for very saturated colors; the others
keep rising, and the hue tips (red under red stage light → orange → white). For such colors the per-channel output is
blended with a ratio-preserving one: the brightest channel follows the curve, the others keep their ratio to it
(raised to γ, the slope of the curve at the gray card, so the midtones stay the same). Weight:
strength · smoothstep of the purity 1 − min/max between PURITY_LO and PURITY_HI; gray and ordinary colors stay
unchanged. Skin and wood stay practically the same in the test fields despite a purity around 0.8 (only Saturated up to 0.06),
see docs/45.
"""

from __future__ import annotations

import numpy as np

PURITY_LO = 0.75  # below this unchanged (until 2026-11-22: 0.85)
PURITY_HI = 0.9  # above this full strength (until 2026-11-22: 0.95)
LN10 = float(np.log(10.0))


def _blend(pc: np.ndarray, idx: np.ndarray, purity: np.ndarray, r: np.ndarray, top: np.ndarray, gamma: float,
           strength: float) -> np.ndarray:
    """Blend at the pixels idx (indices of the flat pixel list): purity (n,), r (n, 3) log10 of the ratio to the
    brightest channel (≤ 0), top (n, 1) curve at the brightest channel."""
    t = np.clip((purity - PURITY_LO) / (PURITY_HI - PURITY_LO), 0.0, 1.0)
    w = (strength * t * t * (3.0 - 2.0 * t))[:, None]
    out = pc.copy()
    flat = out.reshape(-1, 3)
    p = flat[idx]
    flat[idx] = p + w * (top * np.exp((gamma * LN10) * r) - p)  # exp schneller als 10 ** x
    return out


def look_spread(e_matrix) -> float:
    """Spread of the channel distances by the look matrix of the film (saturation s = M[0][0] − M[1][0]), at least 1.
    The purity for keep_hue is measured with the distances divided by spread, otherwise slightly warm tones would count as saturated at s > 1."""
    m = np.asarray(e_matrix, float)
    return max(float(m[0, 0] - m[1, 0]), 1.0)


def keep_hue_log(pc: np.ndarray, e: np.ndarray, curve, gamma: float, strength: float, spread: float = 1.0) -> np.ndarray:
    """pc (…, 3): per-channel output curve(e); e (…, 3): log10 values before the curve; curve: curve per value;
    gamma: slope of the curve at the gray card (log10 output over e);
    spread: spread of the distances in e by the look (look_spread), only for the weight; 1 = without look. Computed only at pixels with purity above PURITY_LO."""
    if strength <= 0.0:
        return pc
    e = e.reshape(-1, 3)
    em = np.maximum(np.maximum(e[:, 0], e[:, 1]), e[:, 2])  # faster than max(axis=-1)
    rmin = np.minimum(np.minimum(e[:, 0], e[:, 1]), e[:, 2]) - em
    idx = np.flatnonzero(rmin < spread * np.log10(1.0 - PURITY_LO))
    if idx.size == 0:
        return pc
    emi = em[idx][:, None]
    return _blend(pc, idx, 1.0 - np.exp(LN10 * rmin[idx] / spread), e[idx] - emi, curve(emi), gamma, strength)


def keep_hue_lin(pc: np.ndarray, lin: np.ndarray, curve, gamma: float, strength: float) -> np.ndarray:
    """Like keep_hue_log, but for linear values lin (…, 3) before the curve; values ≤ 0 count as 1e-12."""
    if strength <= 0.0:
        return pc
    lin = lin.reshape(-1, 3)
    lm = np.maximum(np.maximum(lin[:, 0], lin[:, 1]), lin[:, 2])
    idx = np.flatnonzero((np.minimum(np.minimum(lin[:, 0], lin[:, 1]), lin[:, 2]) < (1.0 - PURITY_LO) * lm) & (lm > 0.0))
    if idx.size == 0:
        return pc
    p = np.maximum(lin[idx], 1e-12)
    pm = p.max(axis=-1, keepdims=True)
    return _blend(pc, idx, 1.0 - p.min(axis=-1) / pm[:, 0], np.log10(p / pm), curve(pm), gamma, strength)


def scan_gamma(dmax: float, k: float, e0: float) -> float:
    """Slope of the scan output curve out = 10^(−Dmax / (1 + 10^(k·(e − e0)))) at e = 0 in log10 out over e."""
    x = 10.0 ** (-k * e0)
    return float(dmax * np.log(10.0) * k * x / (1.0 + x) ** 2)
