"""Creative blocks K2, lab process (docs/13 §5.1–5.2): silver retention and cross processing."""

from __future__ import annotations

import numpy as np
import pytest

from nlglab import LAB_ROOT
from nlglab.context import Context
from nlglab.output import linear_srgb_to_lab
from nlglab.pipeline import build, prepare, run
from nlglab.presets import PresetLibrary
from nlglab.preview import PreviewRenderer, bake, exact_pipeline
from nlglab.sources import chart
from nlglab.spectral import illuminant

from helpers import delta_e

LIB = PresetLibrary(LAB_ROOT)
NO_GRAIN = {"film/grain.strength": 0.0}


def render(film, extras=None, ov=None, light="D55"):
    ill = illuminant(light)
    scene, boxes = chart.scene(ill)
    pipe = build(LIB, film, overrides=dict(NO_GRAIN, **(ov or {})), extras=extras)
    ctx = Context(illuminant=ill, illuminant_label=light)
    prepare(pipe, ctx)
    out = run(pipe, scene, ctx)
    return pipe, linear_srgb_to_lab(chart.patch_means(out, boxes)), out


def chroma(lab):
    return np.hypot(lab[:18, 1], lab[:18, 2]).mean()


def test_silver_zero_is_identity():
    _, _, base = render("warm400")
    _, _, zero = render("warm400", {"lab": ["silber-negativ"]}, {"lab/silver-retention.retained": 0.0})
    assert np.allclose(base, zero, atol=1e-9)


def test_silver_on_negative_raises_contrast_keeps_gray_neutral():
    _, base, _ = render("warm400")
    pipe, ag, _ = render("warm400", {"lab": ["silber-negativ"]})
    assert ag[18, 0] > base[18, 0] + 3 and ag[23, 0] < base[23, 0] - 3  # white brighter, black deeper
    assert abs(ag[21, 0] - base[21, 0]) < 4  # gray card compensated by the lab
    # Silver is neutral: no additional cast compared to the film (the base tone of the scan look stays)
    assert np.hypot(ag[21, 1] - base[21, 1], ag[21, 2] - base[21, 2]) < 1.5
    assert "Silberrückhalt" in pipe.status_label


def test_silver_saturation_falls_monotonically():
    values = [chroma(render("cinemanight400", {"lab": ["silber-kopie"]}, {"lab/silver-retention-print.retained": r},
                           light="3200K")[1]) for r in (0.0, 0.5, 1.0)]
    assert values[0] > values[1] > values[2]


def test_silver_on_print_is_retimed_to_gray():
    _, base, _ = render("cinemanight400", light="3200K")
    _, ag, _ = render("cinemanight400", {"lab": ["silber-kopie"]}, light="3200K")
    assert abs(ag[21, 0] - base[21, 0]) < 2  # printing lights re-determined (LAD)
    assert ag[23, 0] < base[23, 0]  # deeper black
    assert chroma(ag) < 0.8 * chroma(base)


def test_silver_without_compensation_looks_overexposed_on_scan():
    _, base, _ = render("warm400")
    _, raw, _ = render("warm400", {"lab": ["silber-negativ"]}, {"lab/silver-retention.compensate": False})
    assert raw[21, 0] > base[21, 0] + 5  # denser negative without compensation: scan brighter


def test_cross_process_mirrors_curves_and_picks_output():
    pipe_r, _, _ = render("teal100", {"lab": ["cross"]})
    pipe_n, lab_n, _ = render("warm400", {"lab": ["cross"]})
    assert pipe_r.presets["output"].id == "nlg.scan.neutral"  # slide in the negative process is scanned
    assert pipe_n.presets["output"].id == "nlg.view.lighttable"  # negative in the slide process is viewed
    assert "cross-entwickelt" in pipe_n.status_label
    dev = next(p for p in pipe_r.plugins if p.short == "develop")
    x = np.linspace(*dev.range[1], 50)
    mirrored = dev.curve_value(1, x)
    assert np.allclose(mirrored + dev.curves[1](x), dev.dmax[1] + dev.fog[1])
    assert lab_n[21, 1] > 5 and lab_n[21, 2] > 5  # orange mask stays in the positive: warm cast


def test_cross_process_rejects_bw():
    with pytest.raises(ValueError):
        build(LIB, "bwneutral400", extras={"lab": ["cross"]})


@pytest.mark.parametrize("film,extras,light", [
    ("warm400", {"lab": ["silber-negativ"]}, "D55"),
    ("cinemanight400", {"lab": ["silber-kopie"]}, "3200K"),
    ("teal100", {"lab": ["cross"]}, "D55"),
    ("warm400", {"lab": ["cross"]}, "D55"),
])
def test_preview_matches_exact(film, extras, light):
    ill = illuminant(light)
    scene, _ = chart.scene(ill)
    tables = bake(LIB, film, extras=extras, illuminant=light, width_px=scene.shape[1], height_px=scene.shape[0])
    pipe, ctx = exact_pipeline(LIB, tables, extra=NO_GRAIN)
    prepare(pipe, ctx)
    ref = run(pipe, scene, ctx)
    out = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0})
    d = delta_e(ref, out)
    assert d.mean() <= 0.5
