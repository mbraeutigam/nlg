"""Lab reference of the solarization (hook exposure.logh), same computation as modules/solarization/stage.glsl and
pack_solarization (modules/solarization/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["exposure_logh", "turnover", "fold", "W"]

W = 0.30103  # half width of the turnover: one stop in log10 H (SOLARIZATION_W)


def turnover(h_white: float, threshold: float) -> float:
    """Turnover t (log10 H) = log10(0.18 · h_white) + threshold · log10 2: film middle grey at EV 0 plus threshold."""
    return float(np.log10(0.18 * max(float(h_white), 1e-12)) + threshold * np.log10(2.0))


def fold(d: np.ndarray) -> np.ndarray:
    """Smooth ramp sp(d): 0 for d ≤ −W, (d + W)² / (4W) in between, d for d ≥ W (C1)."""
    q = np.clip(d + W, 0.0, 2.0 * W)
    return np.where(d >= W, d, q * q / (4.0 * W))


def exposure_logh(log_h: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """log_h (h, w, 3) log10 H per layer; ctx: px (unused).

    u: amount (0 … 1, 0 = off), threshold (EV over the film middle grey, 1 … 10), manifest (exposure.hWhite).
    log_h' = log_h − 2 · amount · sp(log_h − t).
    """
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_solarization[0].x = 0
        return log_h
    threshold = float(np.clip(u["threshold"], 1.0, 10.0))
    h_white = (((u.get("manifest") or {}).get("exposure") or {}).get("hWhite", 1.0))
    x = np.asarray(log_h, np.float64)
    out = x - 2.0 * amount * fold(x - turnover(h_white, threshold))
    return out.astype(np.result_type(log_h, np.float32), copy=False)
