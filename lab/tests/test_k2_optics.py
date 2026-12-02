"""Creative blocks K2, diffraction optics (docs/13 §3.4, §3.8): stars, pinhole camera, zone plate."""

from __future__ import annotations

from types import SimpleNamespace

import numpy as np
import pytest

from nlglab import LAB_ROOT
from nlglab.context import Context, VirtualCamera
from nlglab.pipeline import build, prepare, run
from nlglab.plugins.base import validate_values
import nlglab.gen.modules  # noqa: F401  (registers the package nlg_modules of the module folders)
from nlglab.modkit import convolve_primaries as convolve
from nlg_modules.pinhole.lab import Pinhole
from nlg_modules.starburst.lab import Starburst
from nlglab.presets import PresetLibrary
from nlglab.preview import PreviewRenderer, bake, exact_pipeline
from nlglab.spectral import cmfs, illuminant

from helpers import delta_e

LIB = PresetLibrary(LAB_ROOT)
ILL = illuminant("D55")
WHITE = (np.ones(81) @ (ILL[:, None] * cmfs()))
WHITE = WHITE / WHITE[1]


def lamp_scene(h=200, w=300):
    s = np.broadcast_to(0.05 * WHITE, (h, w, 3)).copy()
    s[h // 2 - 1 : h // 2 + 2, w // 2 - 1 : w // 2 + 2] = 2000 * WHITE
    return s


def ctx_for(scene, f_number=None):
    c = Context(illuminant=ILL, illuminant_label="D55", camera=VirtualCamera(f_number=f_number))
    c.set_geometry(scene.shape[1], scene.shape[0])
    return c


def plugin(cls, **values):
    return cls(validate_values(cls.schema, values), LAB_ROOT)


@pytest.mark.parametrize("blades,count", [(6, 6), (7, 14), (8, 8), (9, 18)])
def test_blade_star_ray_count(blades, count):
    assert len(plugin(Starburst, kind="blende", blades=blades).directions()) == count


def test_star_filter_points():
    assert len(plugin(Starburst, kind="sternfilter", points="8").directions()) == 8


@pytest.mark.parametrize("cls,values", [(Starburst, {"kind": "blende"}), (Starburst, {"kind": "sternfilter"}),
                                        (Pinhole, {"kind": "loch", "foilUm": 5.0, "focalLengthMm": 300.0})])
def test_diffraction_conserves_energy_in_the_centre(cls, values):
    scene = lamp_scene()
    out = plugin(cls, **values).apply(scene, ctx_for(scene, 8.0))
    c = slice(60, 140), slice(110, 190)
    assert abs(out[c].sum() / scene[c].sum() - 1.0) < 0.03


def test_blade_stars_grow_when_stopped_down_and_red_is_longer():
    p = plugin(Starburst, kind="blende", blades=7)
    k8, s8 = p.kernels(SimpleNamespace(um_per_px=30.0, camera=SimpleNamespace(f_number=8.0)))
    k16, s16 = p.kernels(SimpleNamespace(um_per_px=30.0, camera=SimpleNamespace(f_number=16.0)))
    assert np.all(s16 > 3.5 * s8)  # share ∝ N²
    assert k16[0].shape[0] > k8[0].shape[0]  # longer rays
    assert k8[0].shape[0] >= k8[2].shape[0]  # red at least as long as blue


def test_round_blades_have_no_stars():
    _, shares = plugin(Starburst, kind="blende", rounding=1.0).kernels(SimpleNamespace(um_per_px=30.0, camera=SimpleNamespace(f_number=8.0)))
    assert np.all(shares == 0)


def test_pinhole_sets_long_time_and_reciprocity_and_vignettes():
    pipe = build(LIB, "bwneutral400", extras={"lens": ["pertusa50"]}, overrides={"film/grain.strength": 0.0})
    scene = np.broadcast_to(0.18 * WHITE, (120, 180, 3)).copy()
    ctx = ctx_for(scene)
    prepare(pipe, ctx)
    out = run(pipe, scene, ctx)
    assert ctx.camera.shutter_s == 4.0 and ctx.camera.f_number > 100
    y = out @ np.array([0.2126, 0.7152, 0.0722])
    assert y[0, 0] < y[60, 90]  # corners darker (cos⁴ and film)


def test_zone_plate_red_blur_differs_from_green():
    k = plugin(Pinhole, kind="zonenplatte", diameterMm=2.5).kernels(SimpleNamespace(um_per_px=40.0))
    centre = [kk[kk.shape[0] // 2, kk.shape[1] // 2] for kk in k]
    assert centre[1] > 2 * centre[0] and centre[1] > 2 * centre[2]  # only green (555 nm) in focus


@pytest.mark.parametrize("extras,f_number", [({"lens": ["blendenstern7"]}, 16.0), ({"filter": ["stern6"]}, None),
                                             ({"lens": ["pertusa50"]}, None), ({"lens": ["pertusa50-zone"]}, None)])
def test_preview_matches_exact(extras, f_number):
    scene = lamp_scene(240, 360)
    tables = bake(LIB, "warm400", extras=extras, width_px=360, height_px=240)
    pipe, ctx = exact_pipeline(LIB, tables, extra={"film/grain.strength": 0.0})
    ctx.camera.f_number = f_number
    prepare(pipe, ctx)
    ref = run(pipe, scene, ctx)
    tables_f = bake(LIB, "warm400", extras=extras, width_px=360, height_px=240)
    if f_number:  # aperture as bake value (stars depend on it)
        for op in tables_f.manifest.get("sceneOptics", []):
            op["fNumber"] = f_number
    out = PreviewRenderer(tables_f).render(scene, settings={"grain.strength": 0.0})
    d = delta_e(ref, out)
    assert d.mean() <= 0.5, d.mean()
