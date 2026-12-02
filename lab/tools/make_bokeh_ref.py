"""Reference for the engine test of the bokeh (engine/tests/test_bokeh.cpp, docs/35 K6).

Writes one scene per case (H × W × 3, float32), the depth map in the app format (NLGD, float16), the values (JSON) and
the result of the lab model (nlg.op.defocus, without field zones). Usage: lab/.venv/bin/python lab/tools/make_bokeh_ref.py -o out/bokeh_ref
"""

from __future__ import annotations

import argparse
import json
import struct
import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from nlglab import LAB_ROOT  # noqa: E402
from nlglab.context import Context, VirtualCamera  # noqa: E402
from nlglab.plugins.base import validate_values  # noqa: E402
from nlglab.plugins import get_plugin_class  # noqa: E402
from nlglab.spectral import illuminant  # noqa: E402

Defocus = get_plugin_class("nlg.op.defocus")  # lab plugin of the module defocus (modules/defocus/lab.py)

CASES = {
    "rund": {"blades": 0, "lcaUm": 0.0},
    "lamellen_ring": {"blades": 6, "bladeRoundness": 0.2, "bladeRotationDeg": 15.0, "ring": 0.3, "sphericalAberration": 0.6},
    "weich_farbe": {"soft": 0.4, "sphericalAberration": -0.5, "lcaUm": 120.0},
    # Lenses of wave 3 (docs/42): one case per new block
    "satin": {"apodization": 0.5, "lcaUm": 20.0},
    "anulus": {"mask": "annulus", "maskA": 0.4},
    "ovalis": {"squeeze": 1.5, "sphericalAberration": -0.15, "lcaUm": 40.0},
    "stella": {"blades": 6, "bladeCurvature": -0.45, "bladeRotationDeg": 10.0, "lcaUm": 50.0},
    "asphera": {"ring": 0.25, "onionAmount": 0.25, "onionRings": 8, "lcaUm": 10.0, "maxKernelPx": 16},
    "velum": {"mask": "sieve", "maskA": 16, "maskB": 0.45, "soft": 0.15, "lcaUm": 30.0, "maxKernelPx": 16},
    "bifo": {"blades": 9, "bladeRoundness": 0.85, "lcaUm": 40.0, "splitDiopter": 0.35, "splitAngleDeg": 160.0,
             "splitPos": 0.1, "splitWidth": 0.15},
    "gemini": {"mask": "twin", "maskA": 0.32, "maskB": 0.62, "maskAngleDeg": 30.0, "maxKernelPx": 16},
    "rima": {"mask": "slit", "maskA": 0.14, "maskAngleDeg": 20.0, "maxKernelPx": 16},
    "luna": {"mask": "crescent", "maskA": 0.45, "maskB": 0.85, "maskAngleDeg": 15.0},
    "chroma": {"mask": "chroma"},
    "reticula": {"mask": "mesh", "maskA": 5, "maskB": 0.28, "maxKernelPx": 16},
    # Lenses of wave 4 (docs/43): one case per new block and per new mask
    "serra": {"blades": 6, "bladeRoundness": 0.3, "bladeSkew": 0.28, "bladeRotationDeg": 20.0, "lcaUm": 60.0},
    "bulla": {"ring": 0.75, "ringPower": 14.0, "sphericalAberration": 0.2, "lcaUm": 20.0},
    "nimbus": {"soft": 0.35, "sphericalAberration": -0.3, "lcaUm": 60.0, "coreAmount": 3.0},
    "ocellus": {"ring": 0.45, "lcaUm": 30.0, "coreAmount": 2.5},
    "rotula": {"blades": 5, "bladeCurvature": -0.35, "bladeSkew": 0.3, "ring": 0.05, "lcaUm": 50.0},
    "devia": {"ring": 0.1, "lcaUm": 40.0, "skew": 0.85, "skewAngleDeg": 35.0},
    "tinctura": {"ring": 0.15, "sphericalAberration": -0.15, "lcaUm": 30.0, "sphericalChroma": 0.4},
    "fascia": {"blades": 9, "bladeRoundness": 0.85, "lcaUm": 40.0, "splitDiopter": 0.35, "splitAngleDeg": 160.0,
               "splitPos": 0.1, "splitWidth": 0.12, "splitBand": 0.3},
    "aranea": {"mask": "spider", "maskA": 0.35, "maskB": 4, "maskC": 0.1, "maskAngleDeg": 20.0, "maxKernelPx": 16},
    "trichroma": {"mask": "trichroma", "maskA": 0.45, "maskB": 0.5},
    "iris": {"mask": "chromarings", "maskA": 0.58, "maskB": 0.82, "maskC": 0.1},
    "helix": {"mask": "spiral", "maskA": 2.5, "maskB": 0.45, "maskC": 1, "maxKernelPx": 16},
    "turbina": {"mask": "spiral", "maskA": 0.5, "maskB": 0.5, "maskC": 6, "maxKernelPx": 16},
    "tessella": {"mask": "checker", "maskA": 6, "maskAngleDeg": 10.0, "maxKernelPx": 16},
    "cyclos": {"mask": "rings", "maskA": 4, "maskB": 0.5, "maxKernelPx": 16},
    "crux": {"mask": "spokes", "maskA": 0.13, "maskB": 2, "maskAngleDeg": 15.0, "maxKernelPx": 16},
    "flora": {"mask": "phyllo", "maskA": 21, "maskB": 0.1, "maxKernelPx": 16},
    "tigris": {"mask": "stripes", "maskA": 5, "maskB": 0.5, "maskC": 0.12, "maxKernelPx": 16},
    "fractus": {"mask": "carpet", "maskA": 3, "maskB": 0.9, "maxKernelPx": 16},
}
UM = 20.0  # µm per pixel, like a crop from the full image


def scene(h: int = 120, w: int = 160) -> tuple[np.ndarray, np.ndarray]:
    rng = np.random.default_rng(5)
    s = np.full((h, w, 3), 0.05, np.float32)
    s += rng.uniform(0.0, 0.03, (h, w, 3)).astype(np.float32)
    d = np.full((h, w), 0.1, np.float32)  # background far
    for _ in range(12):  # lights in the background
        y, x = rng.integers(5, h - 5), rng.integers(5, w - 5)
        s[y - 1 : y + 2, x - 1 : x + 2] = rng.uniform(20, 200) * np.array([1.0, 0.8, 0.6], np.float32)
    s[30:90, 60:100] = [0.3, 0.2, 0.15]  # subject in focus
    d[30:90, 60:100] = 0.6
    s[95:, :50] = [0.4, 0.05, 0.05]  # foreground
    d[95:, :50] = 0.95
    return s, d


def write_depth(path: Path, d: np.ndarray) -> np.ndarray:
    h, w = d.shape
    half = np.clip(d, 0, 1).astype("<f2")
    path.write_bytes(b"NLGD" + struct.pack("<HHHB", 1, w, h, 1) + half.tobytes())
    return half.astype(np.float32)  # the engine reads the float16 values


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("-o", required=True)
    out = Path(ap.parse_args().o)
    out.mkdir(parents=True, exist_ok=True)
    s, d = scene()
    depth = write_depth(out / "depth.depth", d)
    s.astype("<f4").tofile(out / "scene.bin")
    meta = {"width": s.shape[1], "height": s.shape[0], "umPerPx": UM, "cases": {}}
    for name, extra in CASES.items():
        values = {"focalLengthMm": 50.0, "fNumber": 1.8, "focusX": 0.5, "focusY": 0.5, "nearM": 1.5, **extra}
        p = Defocus(validate_values(Defocus.schema, values), LAB_ROOT)
        ctx = Context(illuminant=illuminant("D55"), illuminant_label="D55", camera=VirtualCamera())
        ctx.set_geometry(s.shape[1], s.shape[0])
        ctx.um_per_px = UM
        ctx.extras["depth"] = depth
        res = p.apply(s.astype(np.float64), ctx).astype("<f4")
        res.tofile(out / f"{name}.bin")
        meta["cases"][name] = {"fNumber": 1.8, "focalMm": 50.0, "nearM": 1.5, "focusX": 0.5, "focusY": 0.5,
                               "blades": values.get("blades", 0), "roundness": values.get("bladeRoundness", 0.0),
                               "rotationDeg": values.get("bladeRotationDeg", 0.0), "ring": values.get("ring", 0.0),
                               "soft": values.get("soft", 0.0), "spherical": values.get("sphericalAberration", 0.0),
                               "lcaUm": values.get("lcaUm", 0.0),
                               # Wave 3, names like in the adjustment JSON of the app (engine/src/develop/bokeh.cpp parse_bokeh)
                               **{k: p.values[k] for k in ("bladeCurvature", "squeeze", "apodization", "onionAmount",
                                                           "onionRings", "mask", "maskA", "maskB", "maskAngleDeg",
                                                           "splitDiopter", "splitAngleDeg", "splitPos", "splitWidth",
                                                           "maxKernelPx",
                                                           # Wave 4 (docs/43)
                                                           "bladeSkew", "ringPower", "coreAmount", "skew", "skewAngleDeg",
                                                           "sphericalChroma", "splitBand", "maskC")}}
    (out / "meta.json").write_text(json.dumps(meta, indent=1), encoding="utf-8")
    print("Saved:", out)


if __name__ == "__main__":
    main()
