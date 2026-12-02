"""Performance review, part A (scene → layer exposure): variants separated by color chart and random colors.

Variants: 3×3 matrix, root polynomials of degree 2 and 3 (Finlayson et al. 2015; exposure-invariant, i.e.
homogeneous of degree 1), 3D LUT 33³ with log shaper. Trained on an own data set (different randomness), checked on
the test set from perf_lut.py. Numbers: ΔE2000 after the full chain (development and output exact).

Usage: python tools/perf_stage_a.py [film …]
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "tools"))

import perf_lut as pl  # noqa: E402
from nlglab.presets import PresetLibrary  # noqa: E402


def features(x: np.ndarray, degree: int) -> np.ndarray:
    r, g, b = (np.maximum(x[:, i], 0.0) for i in range(3))
    f = [r, g, b]
    if degree >= 2:
        f += [np.sqrt(r * g), np.sqrt(g * b), np.sqrt(r * b)]
    if degree >= 3:
        c = np.cbrt
        f += [c(r * g * g), c(r * r * g), c(g * b * b), c(g * g * b), c(r * b * b), c(r * r * b), c(r * g * b)]
    return np.stack(f, axis=1)


def fit_weighted(feat: np.ndarray, target: np.ndarray) -> np.ndarray:
    """Per layer least squares on the relative error (weight 1/H)."""
    coef = []
    for k in range(3):
        w = 1.0 / np.maximum(target[:, k], 1e-9)
        c, *_ = np.linalg.lstsq(feat * w[:, None], target[:, k] * w, rcond=None)
        coef.append(c)
    return np.stack(coef, axis=1)


def run(lib, film: str) -> dict:
    ill, ctx, A, D, B = pl.stages(lib, film)
    test = pl.test_scenes(ill)
    n_chart = 24 * len(np.arange(-5, 6.01, 0.5))
    pl.RNG = np.random.default_rng(1234)  # own training set
    train = pl.test_scenes(ill, n_random=8000)
    m_rgb = ctx_rgb = None
    # Input like in the camera: linear RGB of the spectral model (here from XYZ), negative values clipped
    fe = next(p for p in pl.build(lib, film, None, pl.OFF).plugins if p.short == "film-exposure")
    fe.prepare(ctx)
    to_rgb = lambda x: np.maximum(x @ fe.scene_to_rgb.T, 0.0)
    h_train, h_test = A(train), A(test)
    ref = B(D(h_test))
    subsets = {"Color chart": slice(0, n_chart), "Random": slice(n_chart, None)}
    res = {"film": film}

    def score(name, h_pred):
        out = B(D(np.maximum(h_pred, 1e-12)))
        res[name] = {k: pl.de(ref[s], out[s]) for k, s in subsets.items()}

    x_tr, x_te = to_rgb(train), to_rgb(test)
    for deg in (1, 2, 3):
        coef = fit_weighted(features(x_tr, deg), h_train)
        score({1: "Matrix 3×3", 2: "Root polynomial 2 (6 terms)", 3: "Root polynomial 3 (13 terms)"}[deg], features(x_te, deg) @ coef)
    enc = lambda x: np.log2(np.maximum(x, 2.0**-14))
    fa, _ = pl.lut3d(lambda x: np.log2(np.maximum(A(x), 1e-12)), -14, 4, 33, enc, lambda g: 2.0**g)
    score("3D-LUT 33³ (log)", 2.0 ** fa(test))
    for n in (17, 33):
        score(f"Model grid 3 × {n}³", model_grid_lut(A, fe, n)(test))
    return res


def model_grid_lut(A, fe, n: int):
    """LUT in the grid of the spectral model: brightest channel s (smoothstep, s_min … 1) and two color ratios,
    one table per brightest channel. Outside s_min … reachable brightness scaled exactly (like in the model)."""
    from scipy.interpolate import RegularGridInterpolator

    s_min = fe.table.s_min
    u = np.linspace(0.0, 1.0, n)
    s_grid = s_min + (1.0 - s_min) * u * u * (3 - 2 * u)
    c_grid = np.linspace(0.0, 1.0, n)
    inv = np.linalg.inv(fe.scene_to_rgb)
    tables = []
    for m in range(3):
        S, C1, C2 = np.meshgrid(s_grid, c_grid, c_grid, indexing="ij")
        rgb = np.zeros(S.shape + (3,))
        rgb[..., m] = S
        rgb[..., (m + 2) % 3] = S * C1
        rgb[..., (m + 1) % 3] = S * C2
        vals = np.log(np.maximum(A(rgb.reshape(-1, 3) @ inv.T), 1e-30)).reshape(n, n, n, 3)
        tables.append(RegularGridInterpolator((s_grid, c_grid, c_grid), vals, bounds_error=False, fill_value=None))

    def apply(xyz):
        rgb = np.maximum(xyz @ fe.scene_to_rgb.T, 0.0)
        m_idx = np.argmax(rgb, axis=1)
        s = rgb[np.arange(len(rgb)), m_idx]
        out = np.full((len(rgb), 3), 1e-12)
        ok = s > 1e-9
        for m in range(3):
            sel = ok & (m_idx == m)
            if not np.any(sel):
                continue
            ss = s[sel]
            s_eff = np.minimum(np.clip(ss, s_min, 1.0), fe.table.reachable_s(rgb[sel]))  # in the shader: 2D table per channel
            c1 = np.clip(rgb[sel, (m + 2) % 3] / ss, 0, 1)
            c2 = np.clip(rgb[sel, (m + 1) % 3] / ss, 0, 1)
            out[sel] = np.exp(tables[m](np.stack([s_eff, c1, c2], axis=1))) * (ss / s_eff)[:, None]
        return out

    return apply


def main(films):
    lib = PresetLibrary(ROOT)
    out = []
    for film in films or ["warm400", "teal100", "cinemanight400"]:
        r = run(lib, film)
        out.append(r)
        print(f"\n== {film}")
        for name, sub in r.items():
            if isinstance(sub, dict):
                print(f"   {name:28s} " + "   ".join(f"{k}: mean {v['mean']:.2f} p95 {v['p95']:.2f} max {v['max']:.2f}" for k, v in sub.items()))
    (ROOT / "out/perf_stage_a.json").write_text(json.dumps(out, indent=2, ensure_ascii=False), encoding="utf-8")


if __name__ == "__main__":
    main(sys.argv[1:])
