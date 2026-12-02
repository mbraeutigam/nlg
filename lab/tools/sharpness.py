"""Measure the sharpness of captures from the raw (autofocus against tapped focus).

Measured in the green channel of the raw image (mean of the two green pixels per 2 × 2, without demosaicing and denoising),
so that only optics and focus count: gradient energy (Tenengrad, Sobel) divided by the square of the mean
brightness, i.e. independent of exposure. Region: square around the focus point of the recipe (upright
coordinates, converted to the sensor via the DNG orientation), otherwise the image center. Alongside, the center and
the sharpest cell of a 5 × 5 grid, in case the focus was elsewhere.

Usage: python tools/sharpness.py <DNG> […]   (recipe as a .json of the same name next to it, if present)
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from nlglab.sources import raw  # noqa: E402

BOX = 0.08  # edge length of the measuring square as a fraction of the short side


def green(r: raw.RawImage) -> np.ndarray:
    """Green channel at half resolution (mean of the two green pixels of each 2 × 2 cell)."""
    cfa = r.cfa
    h, w = cfa.shape[0] // 2 * 2, cfa.shape[1] // 2 * 2
    cells = [cfa[dy:h:2, dx:w:2] for dy in (0, 1) for dx in (0, 1)]
    g = [cells[2 * dy + dx] for dy in (0, 1) for dx in (0, 1) if r.pattern[dy, dx] == 1]
    return (g[0] + g[1]) / 2.0


def to_sensor(x: float, y: float, orientation: int) -> tuple[float, float]:
    """Point in the upright image (0 … 1) → sensor (0 … 1) per the EXIF orientation of the DNG."""
    return {
        1: (x, y), 2: (1 - x, y), 3: (1 - x, 1 - y), 4: (x, 1 - y),
        5: (y, x), 6: (y, 1 - x), 7: (1 - y, 1 - x), 8: (1 - y, x),
    }.get(orientation, (x, y))


MIN_MEAN = 0.02  # darker regions do not count in the grid (there the metric measures only noise)


def tenengrad(a: np.ndarray) -> float:
    gx = (a[1:-1, 2:] - a[1:-1, :-2]) * 2 + (a[:-2, 2:] - a[:-2, :-2]) + (a[2:, 2:] - a[2:, :-2])
    gy = (a[2:, 1:-1] - a[:-2, 1:-1]) * 2 + (a[2:, :-2] - a[:-2, :-2]) + (a[2:, 2:] - a[:-2, 2:])
    m = max(float(a.mean()), 1e-6)
    return float(np.mean(gx * gx + gy * gy)) / (m * m)


def box(g: np.ndarray, cx: float, cy: float) -> np.ndarray:
    h, w = g.shape
    s = int(BOX * min(h, w))
    x0 = int(np.clip(cx * w - s / 2, 0, w - s))
    y0 = int(np.clip(cy * h - s / 2, 0, h - s))
    return g[y0:y0 + s, x0:x0 + s]


def measure(path: Path) -> dict:
    r = raw.read_dng(path)
    if r.cfa is None:
        raise ValueError(f"{path.name}: not a Bayer raw")
    g = green(r)
    recipe_path = path.with_suffix(".json")
    recipe = json.loads(recipe_path.read_text()) if recipe_path.exists() else {}
    focus = recipe.get("focus") or {}
    fx, fy = focus.get("x", 0.5), focus.get("y", 0.5)
    sx, sy = to_sensor(fx, fy, r.orientation)
    cells = [box(g, (i + 0.5) / 5, (j + 0.5) / 5) for j in range(5) for i in range(5)]
    grid = [tenengrad(c) for c in cells if c.mean() >= MIN_MEAN] or [0.0]
    cam = recipe.get("camera", {})
    return {
        "file": path.name,
        "source": focus.get("source", "-"),
        "focus": tenengrad(box(g, sx, sy)),
        "center": tenengrad(box(g, 0.5, 0.5)),
        "best": max(grid),
        "af": f"{cam.get('afMode', '?')}/{cam.get('afState', '?')}",
        "lens": {True: "moving", False: "still"}.get(cam.get("lensMoving"), "?"),
        "dpt": cam.get("focusDiopters"),
        "frames": cam.get("mergedFrames", 1),
    }


def main(paths: list[str]) -> None:
    print(f"{'File':38} {'Source':6} {'Focus':>8} {'Center':>8} {'Grid':>8}  AF / Lens / dpt / Frames")
    for p in paths:
        m = measure(Path(p))
        dpt = f"{m['dpt']:.2f}" if isinstance(m["dpt"], (int, float)) else "?"
        print(f"{m['file']:38} {m['source']:6} {m['focus']:8.4f} {m['center']:8.4f} {m['best']:8.4f}  "
              f"{m['af']} / {m['lens']} / {dpt} / {m['frames']}")


if __name__ == "__main__":
    main(sys.argv[1:])
