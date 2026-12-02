"""Creative blocks K2, capture (docs/13 §4): long exposure by stacking and sandwich."""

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
ILL = illuminant("D55")
SCENE, BOXES = chart.scene(ILL)
NO_GRAIN = {"film/grain.strength": 0.0}


def render(film, extras, sources, ov=None):
    pipe = build(LIB, film, overrides=dict(NO_GRAIN, **(ov or {})), extras=extras)
    ctx = Context(illuminant=ILL, illuminant_label="D55")
    ctx.sources = sources
    prepare(pipe, ctx)
    return pipe, ctx, run(pipe, SCENE, ctx)


def test_stack_of_identical_frames_equals_single_frame_at_that_time():
    _, ctx, stacked = render("bwneutral400", {"capture": ["langzeit2"]}, {"frames": [SCENE.copy(), SCENE.copy()]})
    _, _, single = render("bwneutral400", None, {}, ov={"film/reciprocity.exposureTimeS": 2.0})
    assert ctx.camera.shutter_s == 2.0  # reciprocity sees the virtual time
    assert np.allclose(stacked, single, atol=1e-9)


def test_stack_blurs_motion_and_handheld_aligns():
    moved = np.roll(SCENE, 12, axis=1)
    _, _, blur = render("bwneutral400", {"capture": ["langzeit2"]}, {"frames": [moved]})
    _, _, aligned = render("bwneutral400", {"capture": ["langzeit-freihand"]}, {"frames": [moved]})
    _, _, still = render("bwneutral400", {"capture": ["langzeit-freihand"]}, {"frames": [SCENE.copy()]})
    assert np.abs(blur - still).max() > 0.05  # motion blurs
    inner = (slice(20, -20), slice(30, -30))
    assert np.abs(aligned[inner] - still[inner]).mean() < 0.01  # handheld: aligned


def test_stack_needs_frames():
    with pytest.raises(RuntimeError):
        render("bwneutral400", {"capture": ["langzeit2"]}, {})


def test_sandwich_adds_density():
    _, _, base = render("warm400", None, {})
    pipe, _, sand = render("warm400", {"darkroom": ["sandwich"]}, {"sandwich": [SCENE[::-1].copy()]})
    lab_b = linear_srgb_to_lab(chart.patch_means(base, BOXES))
    lab_s = linear_srgb_to_lab(chart.patch_means(sand, BOXES))
    # negative denser (second image): positive brighter, contrast flatter
    assert lab_s[:, 0].mean() > lab_b[:, 0].mean()
    assert (lab_s[18, 0] - lab_s[23, 0]) < (lab_b[18, 0] - lab_b[23, 0])


@pytest.mark.parametrize("film,extras,kw", [
    ("bwneutral400", {"capture": ["langzeit30"]}, "frames"),
    ("warm400", {"darkroom": ["sandwich"]}, "sandwich"),
])
def test_preview_matches_exact(film, extras, kw):
    other = SCENE[::-1, ::-1].copy()
    tables = bake(LIB, film, extras=extras, width_px=SCENE.shape[1], height_px=SCENE.shape[0])
    pipe, ctx = exact_pipeline(LIB, tables, extra=NO_GRAIN)
    ctx.sources = {"frames": [other]} if kw == "frames" else {"sandwich": [other]}
    prepare(pipe, ctx)
    ref = run(pipe, SCENE, ctx)
    out = PreviewRenderer(tables).render(SCENE, **({"frames": [other]} if kw == "frames" else {"sandwich": other}),
                                       settings={"grain.strength": 0.0})
    d = delta_e(ref, out)
    assert d.mean() <= 0.5, d.mean()
