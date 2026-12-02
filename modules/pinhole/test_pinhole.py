"""Lab test of the pinhole camera (modules/pinhole/lab.py, via the generated registry nlglab.gen.modules)."""

from types import SimpleNamespace

import numpy as np

from nlglab.gen import modules as reg
from nlglab.plugin_base import validate_values


def _plugin(**values):
    cls = reg.LAB["pinhole"].PLUGIN
    return cls(validate_values(cls.schema, values), ".")


def test_registered_with_bake_exact():
    assert reg.PLUGIN_CLASSES["nlg.op.pinhole"] is reg.LAB["pinhole"].Pinhole
    assert ("pinhole", reg.LAB["pinhole"].bake_exact) in reg.EXACT_BAKES


def test_kernels_normalised_and_zone_plate_chromatic():
    ctx = SimpleNamespace(um_per_px=20.0)
    for kind in ("loch", "zonenplatte"):
        ks = _plugin(kind=kind).kernels(ctx)
        assert len(ks) == 3 and all(abs(k.sum() - 1.0) < 1e-9 for k in ks)
    zp = _plugin(kind="zonenplatte").kernels(ctx)
    assert zp[0].shape != zp[2].shape or not np.allclose(zp[0], zp[2])  # red and blue blurred differently


def test_vignetting_falls_off_to_the_corner():
    v = _plugin(foilUm=200.0).vignetting(30, 40, SimpleNamespace(um_per_px=500.0))
    assert v.max() <= 1.0 and v[15, 20] > v[0, 0]


def test_prepare_sets_long_time_and_f_number():
    p = _plugin(exposureTimeS=8.0, diameterMm=0.25, focalLengthMm=50.0)
    ctx = SimpleNamespace(camera=SimpleNamespace(shutter_s=1 / 125, f_number=None))
    p.prepare(ctx)
    assert ctx.camera.shutter_s == 8.0 and ctx.camera.f_number == 200.0


def test_bake_exact_entry_for_scene_optics():
    p = _plugin()
    bctx = SimpleNamespace(context=SimpleNamespace(camera=SimpleNamespace(f_number=166.0)))
    m = {}
    reg.LAB["pinhole"].bake_exact(p, bctx, m, None)
    assert m["sceneOptics"] == [{"op": "pinhole", "values": dict(p.values), "fNumber": 166.0, "amount": 1.0}]
    # scene_op (for scene_optics) computes with the same kernels as the plugin
    assert all(np.array_equal(a, b) for a, b in zip(reg.LAB["pinhole"].pinhole_kernels(p.values, 20.0),
                                                    p.kernels(SimpleNamespace(um_per_px=20.0))))
