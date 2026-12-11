"""Lab reference of the pre-exposure (hook exposure.sum), same computation as modules/preflash/stage.glsl and
pack_preflash (modules/preflash/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["exposure_sum", "planck_xyz", "flash_xyz", "MID_GREY"]

MID_GREY = 0.18  # luminance of middle grey relative to white
D65_WHITE = (0.95047, 1.0, 1.08883)


def planck_xyz(t: float) -> np.ndarray:
    """XYZ (Y = 1) of a black body at t kelvin: CIE 1960 uv after Krystek (1985), then xy (like preflash_planck_xyz)."""
    u = (0.860117757 + 1.54118254e-4 * t + 1.28641212e-7 * t * t) / (1.0 + 8.42420235e-4 * t + 7.08145163e-7 * t * t)
    v = (0.317398726 + 4.22806245e-5 * t + 4.20481691e-8 * t * t) / (1.0 - 2.89741816e-5 * t + 1.61456053e-7 * t * t)
    d = 2.0 * u - 8.0 * v + 4.0
    x, y = 3.0 * u / d, 2.0 * v / d
    return np.array([x / y, 1.0, (1.0 - x - y) / y], np.float32)


def flash_xyz(u: dict) -> np.ndarray:
    """XYZ of the flash light: amount · 0.18 · 2^ev · planck_xyz(light_cct_k); in the viewfinder adapted by D65 / scene
    white (u["scene_white"], Y = 1), like pack_preflash. float32 like the uniforms."""
    amount = np.float32(np.clip(u["amount"], 0.0, 1.0))
    ev = np.float32(np.clip(u["ev"], -6.0, 0.0))
    xyz = planck_xyz(float(np.float32(np.clip(u["light_cct_k"], 2500.0, 6500.0))))
    if u.get("viewfinder", False):
        w = np.asarray(u.get("scene_white", D65_WHITE), np.float32)
        xyz = xyz * (np.asarray(D65_WHITE, np.float32) / np.maximum(w / np.maximum(w[1], np.float32(1e-6)), np.float32(1e-6)))
    return (amount * np.float32(MID_GREY) * np.exp2(ev) * xyz).astype(np.float32)


def exposure_sum(log_h: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """log_h (h, w, 3) log10 H of the exposure; ctx: px (unused, the flash is even). u: amount (0 … 1, 0 = off), ev
    (−6 … 0), light_cct_k (2500 … 6500), expose (core function expose(scene_xyz) → log10 H (N, 3)), viewfinder,
    scene_white.

    H' = H + H_flash, H_flash = 10^expose(flash XYZ) for an even image of the flash light (exposure.model and reciprocity
    included, like expose() in the shader). Off (amount 0): log_h unchanged.
    """
    if not float(u["amount"]) > 0.0:  # off: like mod_preflash[0].x = 0
        return log_h
    h, w = log_h.shape[:2]
    flash = np.broadcast_to(flash_xyz(u), (h, w, 3))
    h_flash = (10.0 ** u["expose"](flash)).reshape(h, w, 3)
    return np.log10(np.maximum(10.0 ** log_h + h_flash, 1e-12)).astype(log_h.dtype, copy=False)
