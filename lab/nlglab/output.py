"""Output: sRGB encoding, files, recipe file (01, §13)."""

from __future__ import annotations

import json
from pathlib import Path

import numpy as np

from .spectral import colour

SRGB_TO_XYZ = np.asarray(colour.RGB_COLOURSPACES["sRGB"].matrix_RGB_to_XYZ, dtype=float)
D65_WHITE = SRGB_TO_XYZ @ np.ones(3)


def encode_srgb(linear: np.ndarray) -> np.ndarray:
    x = np.clip(linear, 0.0, 1.0)
    return np.where(x <= 0.0031308, 12.92 * x, 1.055 * np.power(x, 1 / 2.4) - 0.055)


def linear_srgb_to_lab(rgb: np.ndarray) -> np.ndarray:
    from .upsampling import xyz_to_lab

    return xyz_to_lab(np.asarray(rgb) @ SRGB_TO_XYZ.T, D65_WHITE)


def to_uint8(linear: np.ndarray) -> np.ndarray:
    return np.round(encode_srgb(linear) * 255.0).astype(np.uint8)


def save(path: Path, linear: np.ndarray, recipe: dict | None = None) -> list[Path]:
    """Saves PNG (8 bit), TIFF (16 bit, sRGB) and optionally the recipe as JSON."""
    from PIL import Image
    import tifffile

    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    png = path.with_suffix(".png")
    tif = path.with_suffix(".tif")
    Image.fromarray(to_uint8(linear)).save(png)
    tifffile.imwrite(tif, np.round(encode_srgb(linear) * 65535.0).astype(np.uint16), photometric="rgb")
    written = [png, tif]
    if recipe is not None:
        rec = path.with_suffix(".recipe.json")
        rec.write_text(json.dumps(recipe, indent=2, ensure_ascii=False), encoding="utf-8")
        written.append(rec)
    return written
