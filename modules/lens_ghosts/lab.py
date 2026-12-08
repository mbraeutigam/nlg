"""Lab reference of the lens ghosts (hook scene.light), same computation as modules/lens_ghosts/stage.glsl and pack_lens_ghosts
(modules/lens_ghosts/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import SRGB_TO_XYZ, XYZ_TO_SRGB, aspect, scene_at

__all__ = ["scene_light", "tints", "dither", "M", "XYZ_TO_SRGB", "SRGB_TO_XYZ"]

M = np.array([-0.6, -1.3, 0.4, -0.25, 1.7])  # magnification of each ghost
LAMBDA_UM = np.array([0.610, 0.545, 0.465])  # wavelength per channel (R, G, B)
# Per ghost: design wavelengths (µm) of the two coated surfaces and disk radius relative to the others
GHOST = np.array([[0.53, 0.53, 1.0], [0.40, 0.75, 1.4], [0.55, 0.55, 0.6], [0.45, 0.66, 0.5], [0.50, 0.56, 1.8]])
N1, N2 = 1.38, 1.7  # MgF2 layer, glass


def _surface_r(lam, lam0, coating):
    """Reflectance of one surface at normal incidence (thin film, Hecht), mixed towards bare glass by coating."""
    r01 = (1.0 - N1) / (1.0 + N1)
    r12 = (N1 - N2) / (N1 + N2)
    c = 2.0 * r01 * r12 * np.cos(np.pi * lam0 / lam)
    rc = (r01 * r01 + r12 * r12 + c) / (1.0 + r01 * r01 * r12 * r12 + c)
    rb = ((N2 - 1.0) / (N2 + 1.0)) ** 2
    return rc + coating * (rb - rc)


def tints(amount: float, coating: float) -> np.ndarray:
    """Tint of each ghost (5, 3) in linear sRGB incl. amount: R_a · R_b, bare glass = 1 % of the light."""
    rb = ((N2 - 1.0) / (N2 + 1.0)) ** 2
    gain = amount * 0.01 / (rb * rb)
    return np.array([gain * _surface_r(LAMBDA_UM, a, coating) * _surface_r(LAMBDA_UM, b, coating) for a, b, _ in GHOST])


def dither(px: np.ndarray) -> np.ndarray:
    """R2 dither 0 … 1 from the integer pixel position, bit-identical to lens_ghosts_dither (uint arithmetic mod 2^32)."""
    ip = np.floor(np.asarray(px, np.float64)).astype(np.uint64)
    h = (ip[..., 0] * np.uint64(3242174889) + ip[..., 1] * np.uint64(2447445413)) & np.uint64(0xFFFFFFFF)
    return (h >> np.uint64(8)).astype(np.float64) / 16777216.0


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light after the lens; ctx: p (h, w, 2) position in uv, px (h, w, 2) pixel center (dither).
    u: amount (0 … 1), coating (0 modern … 1 uncoated), blur (0 … 1), width, height (size of the scene image), scene
    (unshifted scene for sampling), viewfinder (optional: 3 instead of 8 taps per ghost)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_lens_ghosts[0].x = 0
        return xyz
    coating = float(np.clip(u["coating"], 0.0, 1.0))
    blur = float(np.clip(u["blur"], 0.0, 1.0))
    tint = tints(amount, coating)
    radius = blur * 0.03 * GHOST[:, 2]
    n = 3 if u.get("viewfinder") else 8
    asp = aspect(u)
    p = np.asarray(ctx["p"], np.float64)
    j = dither(ctx["px"])[..., None]
    scene = u["scene"]
    ghost = np.zeros(p.shape[:-1] + (3,))
    for k in range(5):
        acc = np.zeros(p.shape[:-1] + (3,))
        for i in range(n):
            r = radius[k] * np.sqrt((i + j) / n)
            a = 2.3999632 * i + 6.2831853 * j + 1.3 * k
            s = 0.5 + (p + r * np.concatenate([np.cos(a), np.sin(a)], axis=-1) / asp - 0.5) / M[k]
            inside = np.all((s >= 0.0) & (s <= 1.0), axis=-1)[..., None]
            acc += inside * scene_at(scene, s)
        ghost += tint[k] * (acc @ XYZ_TO_SRGB.T) / n
    out = np.asarray(xyz, np.float64) + ghost @ SRGB_TO_XYZ.T
    return out.astype(np.result_type(xyz, np.float32), copy=False)
