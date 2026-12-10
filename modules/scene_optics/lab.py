"""Lab reference of the light sources and the bloom (hook scene.source), same computation as the prepass SceneOptics
(modules/scene_optics/prepass/scene_optics.cpp: bloom_op, bloom_tint, record) and scene_optics_scale.frag next to it.

The light-source blocks of the film (glow, diffusion, fog, stars, pinhole camera; manifest "sceneOptics") are computed
by scene_op (formerly preview._scene_op), stars and pinhole camera via diffraction_op (formerly preview._diffraction_op).
The bloom is new in the lab and follows the engine step by step: remainder (1 − a) · L or with mask L − a · m · L, then per
level resampling with mask, Gaussian, resampling back with weight a · wₖ, neutral share and tint. Bokeh (viewfinder only)
and the prescale for fp16 (camera image only) do not exist in the lab.
"""

from __future__ import annotations

import numpy as np
from scipy import ndimage

from nlglab.modkit import footprint_resize, multi_scale, scene_blur

__all__ = ["scene_source", "scene_op", "diffraction_op", "bloom_op", "bloom_tint", "bloom"]

# Bloom like scene_optics.cpp: diffusion, 100 % = variant C of the blind comparison of 2026-11-15 (strength 0.45, smallest
# radius 40 µm, tail r^−2.1, five Gaussian kernels with factor 3); "highlights only" raises the strength by up to 0.35
BLOOM_STRENGTH, BLOOM_STRENGTH_HIGHLIGHTS, BLOOM_RADIUS_UM, BLOOM_TAIL = 0.45, 0.35, 40.0, 2.1
BLOOM_THRESHOLD = 1.0
BLOOM_LEVELS = 5
# White of the scene light for the neutral bloom: D65 like the engine for tables from the lab (PreviewTables,
# load_from_directory) and in the viewfinder (camera image already white-balanced)
D65_WHITE = np.array([0.95047, 1.0, 1.08883])
# sRGB (D65) ↔ XYZ, 4 digits like scene_optics_scale.frag
SRGB_TO_XYZ = np.array([[0.4124, 0.3576, 0.1805], [0.2126, 0.7152, 0.0722], [0.0193, 0.1192, 0.9505]])
XYZ_TO_SRGB = np.array([[3.2406, -1.5372, -0.4986], [-0.9689, 1.8758, 0.0415], [0.0557, -0.2040, 1.0570]])


def bloom_op(amount: float, k: float) -> tuple[float, list[float], list[float]]:
    """Strength a, radii (µm) and weights wₖ of the bloom (bloom_op in scene_optics.cpp); k = share "highlights only"."""
    a = min(1.0, (BLOOM_STRENGTH + BLOOM_STRENGTH_HIGHLIGHTS * k) * amount)
    radii = [BLOOM_RADIUS_UM * 3.0**i for i in range(BLOOM_LEVELS)]
    w = np.array([r ** (2.0 - BLOOM_TAIL) for r in radii])
    return a, radii, list(w / w.sum())


def _hue_rgb(deg: float) -> np.ndarray:
    """Hue → fully saturated color in linear sRGB (HSV with S = V = 1), like engine/src/film/hue.h."""
    h = ((deg % 360.0) + 360.0) % 360.0 / 60.0
    x = 1.0 - abs(h % 2.0 - 1.0)
    return np.array([(1, x, 0), (x, 1, 0), (0, 1, x), (0, x, 1), (x, 0, 1), (1, 0, x)][min(int(h), 5)], float)


def bloom_tint(amount: float, hue_deg: float) -> np.ndarray:
    """Factor per channel (linear sRGB) on the scattered light: mix(1, hue, strength), normalized to Y = 1."""
    a = float(np.clip(amount, 0.0, 1.0))
    if a <= 0.0:
        return np.ones(3)
    t = 1.0 + a * (_hue_rgb(hue_deg) - 1.0)
    return t / max(float(t @ np.array([0.2126, 0.7152, 0.0722])), 1e-3)


def _resize(img: np.ndarray, oh: int, ow: int) -> np.ndarray:
    """Resample to oh × ow like scene_optics_scale.frag (corner to corner, linear, edge repeated), per channel;
    downscaling averages over the footprint of the target pixel (footprint_resize, docs/49 MOD-01)."""
    h, w = img.shape[:2]
    if (oh, ow) == (h, w):
        return img
    if oh < h or ow < w:
        return footprint_resize(img, oh, ow)
    ys = np.arange(oh) * ((h - 1) / max(oh - 1, 1))
    xs = np.arange(ow) * ((w - 1) / max(ow - 1, 1))
    grid = np.meshgrid(ys, xs, indexing="ij")
    return np.stack([ndimage.map_coordinates(img[..., i], grid, order=1, mode="nearest") for i in range(img.shape[2])],
                    axis=-1)


def _mask(c: np.ndarray, k: float, threshold: float) -> np.ndarray:
    """Mask "highlights only" m = (1 − k) + k · max(Y − threshold, 0) / Y (Y = c[..., 1]), shape (h, w, 1)."""
    y = np.maximum(c[..., 1:2], 1e-6)
    return (1.0 - k) + k * np.maximum(y - threshold, 0.0) / y


def bloom(xyz: np.ndarray, amount: float, highlights: float, tint: float, tint_hue: float, neutral: float,
          um_per_px: float, white: np.ndarray = D65_WHITE) -> np.ndarray:
    """Bloom on the scene light xyz (h, w, 3), computation path like SceneOptics::prepare/record."""
    k = float(np.clip(highlights, 0.0, 1.0))
    a, radii, weights = bloom_op(amount, k)
    h, w = xyz.shape[:2]
    # Remainder: (1 − a) · L or with mask L − a · m · L (only the scattered share is missing afterwards)
    out = xyz - a * _mask(xyz, k, BLOOM_THRESHOLD) * xyz if k > 0.0 else (1.0 - a) * xyz
    scattered = np.zeros_like(xyz)
    for r, wk in zip(radii, weights):
        sigma = r / um_per_px
        f = max(2, int(sigma / 3.0)) if sigma > 4.0 else 1  # bloom downscaled from σ > 4 px
        sh, sw = max(1, int(np.rint(h / f))), max(1, int(np.rint(w / f)))
        small = _resize(xyz, sh, sw)
        if k > 0.0:
            small = _mask(small, k, BLOOM_THRESHOLD) * small
        small = np.stack([ndimage.gaussian_filter(small[..., i], sigma / f, mode="nearest") if sigma / f >= 0.15
                          else small[..., i] for i in range(3)], axis=-1)
        scattered += a * wk * _resize(small, h, w)
    n = float(np.clip(neutral, 0.0, 1.0))
    if n > 0.0:  # neutral: toward the white of the scene light at equal brightness Y
        scattered = (1.0 - n) * scattered + n * scattered[..., 1:2] * np.asarray(white)
    t = bloom_tint(tint, tint_hue)
    if np.any(t != 1.0):  # tint in linear sRGB, brightness stays
        scattered = scattered @ (SRGB_TO_XYZ @ np.diag(t) @ XYZ_TO_SRGB).T
    return out + scattered


def scene_source(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) scene light; ctx: p, px (unused, the blur needs the whole image).

    u: bloom, bloom_highlights, bloom_tint, bloom_tint_hue, bloom_neutral (controls), manifest (sceneOptics: light
    sources of the film), um_per_px. The white of the neutral bloom is always D65 (D65_WHITE), in the photo as in the
    viewfinder. Without light sources and without bloom xyz is returned unchanged (like mod_scene_optics[0].x = 0 in the
    shader).
    """
    ops = (u.get("manifest") or {}).get("sceneOptics", [])
    amount = float(u["bloom"])
    if not ops and not amount > 0.0:
        return xyz
    um = float(u["um_per_px"])
    for op in ops:  # light sources of the film, then the bloom (in the engine always the last block)
        xyz = scene_op(xyz, op, um)
    if amount > 0.0:
        xyz = bloom(xyz, amount, float(u["bloom_highlights"]), float(u["bloom_tint"]), float(u["bloom_tint_hue"]),
                    float(u["bloom_neutral"]), um)
    return xyz


# --- Light sources of the film (formerly preview._scene_op and preview._diffraction_op, bodies verbatim) ----------------------

def scene_op(xyz: np.ndarray, op: dict, um: float) -> np.ndarray:
    """Light sources on the scene light; blurs like the mip pyramid of the app (computed downscaled)."""
    if op["amount"] <= 0:
        return xyz
    if op["op"] in ("starburst", "pinhole"):
        return diffraction_op(xyz, op, um)
    if op["op"] == "glow":
        r = op["radiusUm"] / um
        halo = 0.6 * scene_blur(xyz, 0.5 * r) + 0.4 * scene_blur(xyz, r)
    elif op["op"] == "diffusion":
        halo = multi_scale(xyz, [r / um for r in op["radiiUm"]], np.asarray(op["weights"]))
    else:
        halo = scene_blur(xyz, op["radiusUm"] / um)
    return (1.0 - op["amount"]) * xyz + op["amount"] * halo


def diffraction_op(xyz: np.ndarray, op: dict, um: float) -> np.ndarray:
    """Stars or pinhole camera: scene_op of the module from the registry (SCENE_OPS, module ID = op["op"]) with the values
    of the plugin and the aperture; same kernels as the exact path, large kernels at reduced resolution.

    op: entry of the modules starburst or pinhole in sceneOptics (values of the plugin, aperture fNumber). Since Plan 5b,
    task 5 the computation lives in the two modules (scene_op in modules/starburst/lab.py and
    modules/pinhole/lab.py); scene_optics does not import them, the registry is the only way between modules.
    """
    # late: the registry loads all modules on import, including this one (import cycle)
    from nlglab.gen.modules import SCENE_OPS

    return SCENE_OPS[op["op"]](xyz, op["values"], um, op["fNumber"])
