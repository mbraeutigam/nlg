"""Synthetic scene: color chart (24 patches, measured reflectance spectra) under an illuminant.

The scene is generated spectrally exact (reflectance × illuminant × standard spectral values). An ideal
white reflector has Y = 1, the gray card 0.18. This makes an exposure measurement unnecessary.
"""

from __future__ import annotations

from functools import lru_cache

import numpy as np

from ..spectral import SHAPE, cmfs, colour

GRAY_PATCHES = tuple(range(18, 24))


@lru_cache(maxsize=1)
def reflectances() -> np.ndarray:
    """Reflectance spectra of the 24 patches (dataset "ColorChecker N Ohta" from colour-science), shape (24, 81)."""
    data = colour.SDS_COLOURCHECKERS["ColorChecker N Ohta"]
    return np.stack([np.clip(np.array(sd.copy().align(SHAPE).values, dtype=float), 0.0, 1.0) for sd in data.values()])


def scene(illuminant: np.ndarray, patch: int = 64, gap: int = 10, background: float = 0.03):
    """XYZ image (not adapted) and patch positions (y0, x0, size)."""
    refl = reflectances()
    rows, cols = 4, 6
    h = rows * patch + (rows + 1) * gap
    w = cols * patch + (cols + 1) * gap
    weights = illuminant[:, None] * cmfs()
    img = np.empty((h, w, 3))
    img[:] = np.full(len(illuminant), background) @ weights
    boxes = []
    for i in range(24):
        r, c = divmod(i, cols)
        y0, x0 = gap + r * (patch + gap), gap + c * (patch + gap)
        img[y0 : y0 + patch, x0 : x0 + patch] = refl[i] @ weights
        boxes.append((y0, x0, patch))
    return img, boxes


def flat_scene(illuminant: np.ndarray, reflectance: float = 0.18, size: int = 8) -> np.ndarray:
    """Uniform gray area (for tests)."""
    xyz = np.full(len(illuminant), reflectance) @ (illuminant[:, None] * cmfs())
    return np.broadcast_to(xyz, (size, size, 3)).copy()


def patch_means(img: np.ndarray, boxes) -> np.ndarray:
    """Mean of the inner half of each patch, shape (24, 3)."""
    out = []
    for y0, x0, s in boxes:
        q = s // 4
        out.append(img[y0 + q : y0 + s - q, x0 + q : x0 + s - q].reshape(-1, 3).mean(axis=0))
    return np.array(out)
