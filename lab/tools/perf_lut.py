"""Performance review of the live preview: measure approximations of the pointwise film chain against the exact model.

Chain (without spatial and random plugins): scene (XYZ) → A: layer exposure → D: development (1D per layer)
→ [P: print] → B: output (linear sRGB). Variants:
- A as a 3×3 matrix, as a 2D chromaticity LUT × brightness, as a 3D LUT with log shaper (17/33/65)
- B as a 3D LUT over dye amounts (17/33/65), trilinear
- Number formats: fp16 for LUT entries and intermediate values, R11G11B10F for intermediate images

Result: ΔE2000 (mean, 95th percentile, maximum) against the exact path → out/perf_lut.json and console.
Usage: python tools/perf_lut.py [film …]
"""

from __future__ import annotations

import json
import os
import sys
import time
from pathlib import Path

import numpy as np
from scipy.interpolate import RegularGridInterpolator

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from nlglab.context import Context  # noqa: E402
from nlglab.output import linear_srgb_to_lab  # noqa: E402
from nlglab.pipeline import build, prepare  # noqa: E402
from nlglab.presets import PresetLibrary  # noqa: E402
from nlglab.sources import chart  # noqa: E402
from nlglab.spectral import cmfs, colour, illuminant  # noqa: E402

RNG = np.random.default_rng(7)
QUICK = os.environ.get("PERF_QUICK") == "1"  # without the 65 grid (faster)
SIZES = (17, 33) if QUICK else (17, 33, 65)
OFF = {"film/grain.strength": 0.0, "film/halation.amount": 0.0}


def stages(lib, film):
    preset = lib.resolve(film)
    fe = next(e for e in preset.chain if e.short == "film-exposure").values["balance"]
    light = "3200K" if fe["type"] == "tungsten" else "D55"
    ov = dict(OFF)
    out_id = preset.defaults.get("output", "nlg.scan.neutral")
    if out_id == "nlg.scan.neutral":
        ov["output/scan.opticsUm"] = 0.0
    pipe = build(lib, film, None, ov)
    ill = illuminant(light)
    ctx = Context(illuminant=ill, illuminant_label=light)
    prepare(pipe, ctx)
    ps = {p.short: p for p in pipe.plugins}
    a = [ps["film-exposure"]] + ([ps["reciprocity"]] if "reciprocity" in ps else [])
    d = [ps["develop"]]
    b = [p for p in pipe.plugins if p.domain_in == "film.density" and not (p.spatial or p.stochastic) and p.short != "dyes"]
    run = lambda plugins, x: _run(plugins, x, ctx)
    return ill, ctx, (lambda x: run(a, x)), (lambda x: run(d, x)), (lambda x: run(b, x))


def _run(plugins, x, ctx):
    data = np.asarray(x, dtype=float).reshape(-1, 1, 3)
    for p in plugins:
        data = p.apply(data, ctx)
    return data.reshape(-1, 3)


def test_scenes(ill, n_random=6000):
    """Color chart (24 patches) in an exposure series −5 … +6 EV plus random reflectance colors ±6 stops."""
    refl = chart.reflectances()  # (24, 81)
    w = ill[:, None] * cmfs()
    white = np.ones(len(ill)) @ w
    xyz_chart = refl @ w / white[1]
    evs = np.arange(-5, 6.01, 0.5)
    a = np.concatenate([xyz_chart * 2.0**ev for ev in evs])
    rgb = RNG.uniform(0.0, 1.0, (n_random, 3)) ** 2.2
    m = np.asarray(colour.RGB_COLOURSPACES["sRGB"].matrix_RGB_to_XYZ)
    wp = colour.xy_to_XYZ(colour.RGB_COLOURSPACES["sRGB"].whitepoint)
    cat = colour.adaptation.matrix_chromatic_adaptation_VonKries(wp, white / white[1], transform="CAT16")
    b = (rgb @ m.T) @ cat.T * 2.0 ** RNG.uniform(-6, 4, (n_random, 1))
    return np.concatenate([a, b])


def de(ref_rgb, test_rgb):
    lab_r = linear_srgb_to_lab(np.clip(ref_rgb, 0, None))
    lab_t = linear_srgb_to_lab(np.clip(test_rgb, 0, None))
    d = colour.delta_E(lab_r, lab_t, method="CIE 2000")
    return {"mean": float(d.mean()), "p95": float(np.percentile(d, 95)), "max": float(d.max())}


def half(x):
    return np.asarray(x, dtype=np.float16).astype(float)


def r11g11b10(x):
    """Floating point without sign: 6 or 5 bits of mantissa (R, G 11 bit; B 10 bit)."""
    x = np.maximum(np.asarray(x, dtype=float), 0.0)
    out = np.empty_like(x)
    for i, mbits in enumerate((6, 6, 5)):
        m, e = np.frexp(x[..., i])
        out[..., i] = np.ldexp(np.round(m * 2 ** (mbits + 1)) / 2 ** (mbits + 1), e)
    return out


def lut3d(fn, lo, hi, n, encode, decode_in):
    axes = [np.linspace(lo, hi, n)] * 3
    g = np.stack(np.meshgrid(*axes, indexing="ij"), axis=-1).reshape(-1, 3)
    vals = fn(decode_in(g)).reshape(n, n, n, 3)
    interp = RegularGridInterpolator(axes, vals, method="linear", bounds_error=False, fill_value=None)
    return (lambda x: interp(np.clip(encode(x), lo, hi))), vals


def experiment(lib, film):
    ill, ctx, A, D, B = stages(lib, film)
    xyz = test_scenes(ill)
    t0 = time.perf_counter()
    h = A(xyz)
    amounts = D(h)
    ref = B(amounts)
    t_exact = (time.perf_counter() - t0) / len(xyz) * 1e6
    res = {"film": film, "samples": int(len(xyz)), "exact_us_per_px_python": round(t_exact, 2)}

    # A: homogeneity (does the exposure scale linearly with the scene brightness?)
    h2 = A(xyz * 2.0)
    res["A_homogeneity_max_rel_err"] = float(np.abs(h2 / np.maximum(2 * h, 1e-12) - 1).max())

    # A as a 3×3 matrix (least squares in log weighting)
    m, *_ = np.linalg.lstsq(xyz, h, rcond=None)
    res["A_matrix"] = de(ref, B(D(np.maximum(xyz @ m, 1e-12))))

    # A as a 3D LUT over log2 scene values (shaper), range 2^-14 … 2^4 relative to the gray card
    enc = lambda x: np.log2(np.maximum(x, 2.0**-14))
    dec = lambda g: 2.0**g
    for n in SIZES:
        fa, _ = lut3d(lambda x: np.log2(np.maximum(A(x), 1e-12)), -14, 4, n, enc, dec)
        res[f"A_lut{n}"] = de(ref, B(D(2.0 ** fa(xyz))))

    # A as a 2D chromaticity LUT × Y (uses the homogeneity): xy grid n×n
    for n in (33, 65):
        s = xyz.sum(axis=1, keepdims=True)
        xy = xyz[:, :2] / np.maximum(s, 1e-12)
        axes = [np.linspace(0, 0.9, n)] * 2
        gx, gy = np.meshgrid(*axes, indexing="ij")
        gxyz = np.stack([gx, gy, np.clip(1 - gx - gy, 0, None)], axis=-1).reshape(-1, 3)
        vals = A(gxyz).reshape(n, n, 3)
        interp = RegularGridInterpolator(axes, vals, bounds_error=False, fill_value=None)
        res[f"A_xy{n}"] = de(ref, B(D(np.maximum(interp(np.clip(xy, 0, 0.9)) * s, 1e-12))))

    # B as a 3D LUT over dye amounts, range 0 … max·1.05 (linear), trilinear
    amax = float(amounts.max()) * 1.05
    for n in SIZES:
        fb, vals = lut3d(B, 0.0, amax, n, lambda x: x, lambda g: g)
        res[f"B_lut{n}"] = de(ref, fb(amounts))
        if n == 33:
            vals16 = half(vals)
            axes = [np.linspace(0, amax, n)] * 3
            interp16 = RegularGridInterpolator(axes, vals16, bounds_error=False, fill_value=None)
            res["B_lut33_fp16_entries"] = de(ref, interp16(np.clip(half(amounts), 0, amax)))
    # Intermediate images
    res["fp16_exposure_and_amounts"] = de(ref, B(D(half(h))))
    res["fp16_amounts"] = de(ref, B(half(amounts)))
    hm = 10.0 ** ctx.film.log10_h_mid  # exposure linear, relative to the gray card (no sign needed)
    res["r11g11b10_exposure"] = de(ref, B(D(np.maximum(r11g11b10(h / hm) * hm, 1e-12))))
    res["r11g11b10_amounts"] = de(ref, B(r11g11b10(amounts)))
    return res


def main(films):
    lib = PresetLibrary(ROOT)
    results = []
    for film in films or ["warm400", "teal100", "cinemanight400"]:
        r = experiment(lib, film)
        results.append(r)
        print(f"\n== {film} ({r['samples']} samples, exact {r['exact_us_per_px_python']} µs/px in Python)")
        print(f"   A homogeneous: max. rel. error {r['A_homogeneity_max_rel_err']:.2e}")
        for k, v in r.items():
            if isinstance(v, dict):
                print(f"   {k:28s} ΔE00 mean {v['mean']:.3f}  p95 {v['p95']:.3f}  max {v['max']:.3f}")
    (ROOT / "out").mkdir(exist_ok=True)
    name = "out/perf_lut_quick.json" if QUICK else "out/perf_lut.json"
    (ROOT / name).write_text(json.dumps(results, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main(sys.argv[1:])
