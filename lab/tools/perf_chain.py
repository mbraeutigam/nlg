"""Performance review: recommended live chain end to end against the exact model.

A: model-grid LUT 3 × 33³ (log H, fp16) + reachability map; D: three 1D tables with 1024 entries over
log H (fp16), push/contrast as uniform values; B: 3D LUT 33³ over dye amounts (fp16, trilinear).
Intermediate values in fp16. Additionally with push +1 and contrast 1.2 (without rebaking A and B).

Usage: python tools/perf_chain.py [film …]
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np
from scipy.interpolate import RegularGridInterpolator

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "tools"))

import perf_lut as pl  # noqa: E402
import perf_stage_a as pa  # noqa: E402
from nlglab.presets import PresetLibrary  # noqa: E402

half = pl.half


def live_chain(lib, film, overrides=None):
    ov = dict(pl.OFF, **(overrides or {}))
    preset = lib.resolve(film)
    if preset.defaults.get("output", "nlg.scan.neutral") == "nlg.scan.neutral":
        ov["output/scan.opticsUm"] = 0.0
    from nlglab.context import Context
    from nlglab.pipeline import build, prepare
    from nlglab.spectral import illuminant

    fe_bal = next(e for e in preset.chain if e.short == "film-exposure").values["balance"]
    light = "3200K" if fe_bal["type"] == "tungsten" else "D55"
    ill = illuminant(light)
    pipe = build(lib, film, None, ov)
    ctx = Context(illuminant=ill, illuminant_label=light)
    prepare(pipe, ctx)
    ps = {p.short: p for p in pipe.plugins}
    run = lambda plugins, x: pl._run(plugins, x, ctx)
    A = lambda x: run([ps["film-exposure"]], x)
    dev = ps["develop"]
    b_plugins = [p for p in pipe.plugins if p.domain_in == "film.density" and not (p.spatial or p.stochastic) and p.short != "dyes"]
    B = lambda x: run(b_plugins, x)
    exact = lambda xyz: B(run([dev], A(xyz)))
    return ill, ps["film-exposure"], dev, A, B, exact, ctx


def build_live(A, fe, dev, B, amax):
    a_lut = pa.model_grid_lut(A, fe, 33)
    # D: tables over log H with 1024 entries (without push/contrast: they come as uniform values)
    tabs = []
    for i, (lo, hi) in enumerate(dev.range):
        x = np.linspace(lo, hi, 1024)
        tabs.append((x, half(dev.curves[i](x))))
    n = 33
    axes = [np.linspace(0, amax, n)] * 3
    g = np.stack(np.meshgrid(*axes, indexing="ij"), axis=-1).reshape(-1, 3)
    b_lut = RegularGridInterpolator(axes, half(B(g).reshape(n, n, n, 3)), bounds_error=False, fill_value=None)

    def run(xyz, push=0.0, contrast=1.0):
        h = half(a_lut(xyz))
        shift, gain, dfog = dev.push_values(push)
        logh = half(np.log10(np.maximum(h, 1e-12)))
        amounts = np.empty_like(logh)
        for i, (x, y) in enumerate(tabs):
            lo, hi = dev.range[i]
            d = np.interp(np.clip(logh[:, i] + shift[i], lo, hi), x, y)
            amounts[:, i] = dev.fog[i] + dfog[i] + (d - dev.fog[i]) * gain[i] * contrast
        return np.asarray(b_lut(np.clip(half(amounts), 0, amax)))

    return run


def main(films):
    lib = PresetLibrary(ROOT)
    out = []
    for film in films or ["warm400", "teal100", "cinemanight400", "bwneutral400"]:
        ill, fe, dev, A, B, exact, ctx = live_chain(lib, film)
        test = pl.test_scenes(ill)
        n_chart = 24 * len(np.arange(-5, 6.01, 0.5))
        ref = exact(test)
        amax = 1.3 * float(dev.apply(A(test).reshape(-1, 1, 3), ctx).max())
        live = build_live(A, fe, dev, B, amax)
        r = {"film": film}
        res = live(test)
        r["Standard"] = {"Color chart": pl.de(ref[:n_chart], res[:n_chart]), "Random": pl.de(ref[n_chart:], res[n_chart:])}
        # Push +1, contrast 1.2: exact path with these values, live path with the same LUTs (uniform values only)
        _, _, _, _, _, exact_p, _ = live_chain(lib, film, {"film/develop.pushPull": 1, "film/develop.contrast": 1.2})
        ref_p = exact_p(test)
        res_p = live(test, push=1.0, contrast=1.2)
        r["Push +1, contrast 1.2"] = {"Color chart": pl.de(ref_p[:n_chart], res_p[:n_chart]), "Random": pl.de(ref_p[n_chart:], res_p[n_chart:])}
        out.append(r)
        print(f"\n== {film}")
        for k, v in r.items():
            if isinstance(v, dict):
                print(f"   {k:24s} " + "   ".join(f"{s}: mean {m['mean']:.2f} p95 {m['p95']:.2f} max {m['max']:.2f}" for s, m in v.items()))
    (ROOT / "out/perf_chain.json").write_text(json.dumps(out, indent=2, ensure_ascii=False), encoding="utf-8")


if __name__ == "__main__":
    main(sys.argv[1:])
