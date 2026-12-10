"""Creative blocks K1 (docs/13): filter, graduated filter, multiple exposure, aging, light leak, light sources."""

from __future__ import annotations

import numpy as np
import pytest

from nlglab import LAB_ROOT
from nlglab.context import Context, VirtualCamera
from nlglab.output import linear_srgb_to_lab
from nlglab.pipeline import build, prepare, run
from nlglab.plugins.base import validate_values
from nlglab.gen.modules import LAB
from nlglab.presets import PresetLibrary
from nlglab.preview import PreviewRenderer, bake, exact_pipeline
from nlglab.sources import chart
from nlglab.spectral import illuminant

from helpers import delta_e

# Light-source plugins from their modules (modules/<id>/lab.py, since Plan 3)
Glow, Diffusion, Veil = LAB["glow"].Glow, LAB["diffusion"].Diffusion, LAB["veil"].Veil

LIB = PresetLibrary(LAB_ROOT)
ILL = illuminant("D55")
SCENE, BOXES = chart.scene(ILL)
NO_GRAIN = {"film/grain.strength": 0.0}


def render(film="warm400", extras=None, ov=None, ev=0.0, scene=SCENE, sources=None, f_number=None):
    pipe = build(LIB, film, overrides=dict(NO_GRAIN, **(ov or {})), extras=extras)
    ctx = Context(illuminant=ILL, illuminant_label="D55", camera=VirtualCamera(exposure_comp_ev=ev, f_number=f_number))
    ctx.sources = sources or {}
    prepare(pipe, ctx)
    return pipe, ctx, run(pipe, scene, ctx)


def exposure(film, extras=None, scene=SCENE, ev=0.0):
    """Exposure (film.exposure) after all exposure plugins, before halation."""
    pipe = build(LIB, film, overrides=NO_GRAIN, extras=extras)
    ctx = Context(illuminant=ILL, illuminant_label="D55", camera=VirtualCamera(exposure_comp_ev=ev))
    prepare(pipe, ctx)
    ctx.set_geometry(scene.shape[1], scene.shape[0])
    ctx.extras["image_shape"] = scene.shape[:2]
    data = scene
    for p in pipe.plugins:
        if p.short == "halation":
            return data
        data = p.apply(data, ctx)
    raise AssertionError("no halation in the chain")


def lab(img):
    return linear_srgb_to_lab(chart.patch_means(img, BOXES))


# --- Pipeline: roles and order -----------------------------------------------------------------------


def test_extras_are_sorted_by_physics():
    pipe = build(LIB, "warm400", extras={"lab": ["zimmer10", "rueckwand"], "filter": ["rot", "flou1-4"], "lens": ["aura135"]})
    shorts = [p.short for p in pipe.plugins]
    assert shorts.index("filter") < shorts.index("diffusion") < shorts.index("glow") < shorts.index("film-exposure")
    assert shorts.index("film-exposure") < shorts.index("light-leak") < shorts.index("halation")
    assert shorts.index("aging") < shorts.index("develop")
    assert pipe.refs()["lab"] == ["nlg.lab.zimmer10@0.1.0", "nlg.lab.rueckwand@0.1.0"]


def test_overrides_in_extra_roles_and_status():
    pipe = build(LIB, "warm400", overrides={"lab/aging.years": 3}, extras={"lab": ["zimmer10"], "filter": ["rot"]})
    aging = next(p for p in pipe.plugins if p.short == "aging")
    assert aging.values["years"] == 3
    assert pipe.status == "original"  # creative blocks do not change the film preset (13 §2)
    assert pipe.status_label == "original, gealtert"  # … but aging appears in the status
    with pytest.raises(KeyError):
        build(LIB, "warm400", overrides={"filter/aging.years": 3}, extras={"filter": ["rot"]})


# --- Color filters --------------------------------------------------------------------------------------------


def test_red_filter_factor_and_effect_on_bw():
    _, _, base = render("bwneutral400")
    pipe, _, red = render("bwneutral400", {"filter": ["rot"]})
    fe = next(p for p in pipe.plugins if p.short == "film-exposure")
    assert 4.0 < fe.filter_factor < 12.0  # red filter ≈ 8× (3 stops)
    lb, lr = lab(base), lab(red)
    assert abs(lr[21, 0] - lb[21, 0]) < 0.5  # gray card stays the same with compensation
    assert lb[2, 0] - lr[2, 0] > 10.0  # blue sky clearly darker (≥ 1 stop)
    assert lr[14, 0] > lb[14, 0] + 10.0  # red brighter


def test_neutral_filter_without_compensation_is_an_ev_shift():
    _, _, nd = render("warm400", {"filter": ["grau-nd8"]})
    _, _, ev = render("warm400", ev=-3.0)
    assert delta_e(nd, ev).mean() < 0.05


def test_conversion_filter_warms():
    _, _, base = render("warm400")
    _, _, warm = render("warm400", {"filter": ["warm112"]})
    assert lab(warm)[21, 2] > lab(base)[21, 2] + 5.0  # gray gets more yellowish (b* rises)


# --- Graduated filters ------------------------------------------------------------------------------------------


def test_gradient_zero_stops_is_identity_and_darkens_top():
    _, _, base = render("warm400")
    _, _, zero = render("warm400", {"filter": ["verlauf2-weich"]}, ov={"filter/graduated.stops": 0.0})
    assert np.allclose(zero, base, atol=1e-9)
    h_plain = exposure("warm400")
    h_grad = exposure("warm400", {"filter": ["verlauf3-hart"]})
    ratio = h_grad / h_plain
    top, bottom = ratio[: SCENE.shape[0] // 6].mean(), ratio[-SCENE.shape[0] // 6 :].mean()
    assert abs(np.log2(top) + 3.0) < 0.1 and abs(bottom - 1.0) < 1e-6


# --- Multiple exposure --------------------------------------------------------------------------------------


def test_double_exposure_of_same_scene_equals_single():
    _, _, single = render("bwneutral400")
    _, _, double = render("bwneutral400", {"capture": ["doppel"]}, sources={"exposures": [SCENE.copy()]})
    assert delta_e(single, double).mean() < 0.1  # 2 × (−1 EV) = 0 EV, apart from the reciprocity


def test_double_exposure_needs_second_image():
    with pytest.raises(RuntimeError):
        render("bwneutral400", {"capture": ["doppel"]})


# --- Aging -----------------------------------------------------------------------------------------------


def test_aging_zero_years_is_identity():
    _, _, base = render("warm400")
    _, _, aged = render("warm400", {"lab": ["zimmer10"]}, ov={"lab/aging.years": 0.0})
    assert np.allclose(aged, base, atol=1e-9)


def test_aging_fog_grows_with_time_temperature_and_speed():
    def fog(film, preset, years=None):
        ov = {"lab/aging.years": years} if years is not None else None
        _, ctx, _ = render(film, {"lab": [preset]}, ov=ov, scene=SCENE[:16, :16])
        return ctx.extras["aging"]["dfog"].mean()

    assert fog("warm400", "zimmer10", 5) < fog("warm400", "zimmer10", 10) < fog("warm400", "zimmer10", 20)
    assert fog("warm400", "kuehlschrank10") < fog("warm400", "zimmer10") < fog("warm400", "handschuhfach3", 10)
    assert fog("warm200", "zimmer10") < fog("warm800", "zimmer10")  # more sensitive film ages faster


# --- Light leak -------------------------------------------------------------------------------------------


def test_back_leak_hits_red_layer_first_and_remjet_blocks():
    leak_s = exposure("warm400", {"lab": ["rueckwand"]}) - exposure("warm400")
    leak_k = exposure("cinemanight400", {"lab": ["rueckwand"]}) - exposure("cinemanight400")
    peak_s = leak_s.reshape(-1, 3).max(axis=0)
    assert peak_s[0] > 2 * peak_s[1] > 2 * peak_s[2] > 0  # red before green before blue
    assert leak_s[..., 0].max() > 10 * leak_k[..., 0].max()  # back layer (remjet) blocks the light


def test_leak_is_independent_of_exposure_setting_and_resolution():
    a = exposure("warm400", {"lab": ["rueckwand"]}) - exposure("warm400")
    b = exposure("warm400", {"lab": ["rueckwand"]}, ev=2.0) - exposure("warm400", ev=2.0)
    assert np.allclose(a, b, rtol=1e-9, atol=1e-12)
    big = np.repeat(np.repeat(SCENE, 2, axis=0), 2, axis=1)
    c = exposure("warm400", {"lab": ["rueckwand"]}, scene=big) - exposure("warm400", scene=big)
    # same shape in mm: the image at double resolution, averaged, equals the simple one
    c_small = c.reshape(SCENE.shape[0], 2, SCENE.shape[1], 2, 3).mean(axis=(1, 3))
    assert np.abs(c_small - a).max() < 0.05 * a.max()


# --- Light sources -----------------------------------------------------------------------------------------------


@pytest.mark.parametrize("cls", [Glow, Diffusion, Veil])
def test_scene_optics_conserve_energy(cls):
    ctx = Context(illuminant=ILL, illuminant_label="D55")
    ctx.set_geometry(SCENE.shape[1], SCENE.shape[0])
    p = cls(validate_values(cls.schema, {}), LAB_ROOT)
    out = p.apply(SCENE, ctx)
    # Veil (σ 76 px): the blur with edge "nearest" loses light at the dark border of SCENE; the exact blur at full
    # resolution gives −0.53 %, the downscaled path −0.54 % (docs/49 MOD-01; before, with one sample per small pixel,
    # −0.24 % only by chance)
    assert abs(out.sum() / SCENE.sum() - 1.0) < 0.006


def test_glow_shrinks_when_stopped_down():
    ctx = Context(illuminant=ILL, illuminant_label="D55")
    p = Glow(validate_values(Glow.schema, {"fNumberRef": 2.8}), LAB_ROOT)
    ctx.camera.f_number = 2.8
    eta_open, w_open = p.effective(ctx)
    ctx.camera.f_number = 8.0
    eta_closed, w_closed = p.effective(ctx)
    assert eta_closed < 0.2 * eta_open and w_closed < 0.1 * w_open


# --- Preview parity ---------------------------------------------------------------------------------------

PREVIEW_CASES = [
    ("bwneutral400", {"filter": ["rot"]}),
    ("warm400", {"filter": ["verlauf-tabak"]}),
    ("teal100", {"lab": ["dachboden20"]}),
    ("warm400", {"lab": ["rueckwand"]}),
    ("warm400", {"filter": ["flou1-4"], "lens": ["aura135"]}),
    ("bwneutral400", {"capture": ["doppel"]}),
]


@pytest.mark.parametrize("film,extras", PREVIEW_CASES)
def test_preview_matches_exact(film, extras):
    h, w, _ = SCENE.shape
    second = SCENE[::-1, ::-1].copy()
    tables = bake(LIB, film, extras=extras, width_px=w, height_px=h)
    pipe, ctx = exact_pipeline(LIB, tables, extra=NO_GRAIN)
    ctx.sources = {"exposures": [second]} if "capture" in extras else {}
    prepare(pipe, ctx)
    ref = run(pipe, SCENE, ctx)
    out = PreviewRenderer(tables).render(SCENE, exposures=[second] if "capture" in extras else None,
                                       settings={"grain.strength": 0.0})
    assert delta_e(ref, out).mean() <= 0.5
