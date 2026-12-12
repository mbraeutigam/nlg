"""Lab test of the three-colour separation (modules/trichrome/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg


def _expose(xyz, shutter_s=None):
    """Stand-in for the core function expose: H per layer = XYZ (log10), flat (N, 3)."""
    assert shutter_s is None  # frames of the burst: time of the main exposure
    return np.log10(np.maximum(np.asarray(xyz, np.float64).reshape(-1, 3), 1e-12))


def _ctx(h, w):
    return {"px": np.zeros((h, w, 2), np.float32)}


def _u(scenes, **kw):
    return dict({"amount": 1.0, "interval_s": 0.5, "expose": _expose, "extra_scenes": scenes, "manifest": {}}, **kw)


def _frames():
    main = np.full((1, 3, 3), 0.2)
    f2 = np.full((1, 3, 3), 0.4)
    f3 = np.full((1, 3, 3), 0.8)
    return np.log10(main), [f2, f3]


def test_each_layer_from_its_frame():
    lh, scenes = _frames()
    out = reg.LAB["trichrome"].exposure_sum(lh, _ctx(1, 3), _u(scenes))
    np.testing.assert_allclose(10.0 ** out[0, 0], [0.2, 0.4, 0.8], rtol=1e-6)


def test_amount_mixes_linearly():
    lh, scenes = _frames()
    out = reg.LAB["trichrome"].exposure_sum(lh, _ctx(1, 3), _u(scenes, amount=0.5))
    np.testing.assert_allclose(10.0 ** out[0, 0], [0.2, 0.3, 0.5], rtol=1e-6)


def test_off_cases_are_identity():
    lab = reg.LAB["trichrome"]
    lh, scenes = _frames()
    assert lab.exposure_sum(lh, _ctx(1, 3), _u(scenes, amount=0.0)) is lh
    assert lab.exposure_sum(lh, _ctx(1, 3), _u(scenes[:1])) is lh  # single frame: no burst
    assert lab.exposure_sum(lh, _ctx(1, 3), _u([])) is lh
    assert lab.exposure_sum(lh, _ctx(1, 3), _u(scenes, viewfinder=True)) is lh
    multi = {"modules": {"multi_exposure": {"selected": True}}}
    assert lab.exposure_sum(lh, _ctx(1, 3), _u(scenes, manifest=multi)) is lh
    assert np.array_equal(reg.apply_hook("exposure.sum", lh, _ctx(1, 3), {}), lh)


def test_static_scene_unchanged_and_motion_fringes():
    """Same scene in all frames: no change. A bright bar that moves: the trailing copies are green and blue."""
    lab = reg.LAB["trichrome"]
    row = np.full((1, 8, 3), 0.05)
    row[0, 2] = 1.0
    out = lab.exposure_sum(np.log10(row), _ctx(1, 8), _u([row.copy(), row.copy()]))
    np.testing.assert_allclose(10.0 ** out, row, rtol=1e-6)
    f2, f3 = row.copy(), row.copy()
    f2[0, 2], f2[0, 4] = 0.05, 1.0
    f3[0, 2], f3[0, 6] = 0.05, 1.0
    lin = 10.0 ** lab.exposure_sum(np.log10(row), _ctx(1, 8), _u([f2, f3]))
    np.testing.assert_allclose(lin[0, 2], [1.0, 0.05, 0.05], rtol=1e-6)  # red ghost at the first place
    np.testing.assert_allclose(lin[0, 4], [0.05, 1.0, 0.05], rtol=1e-6)  # green ghost
    np.testing.assert_allclose(lin[0, 6], [0.05, 0.05, 1.0], rtol=1e-6)  # blue ghost


def test_parity_info():
    lab = reg.LAB["trichrome"]
    assert lab.parity_info("trichrome", {}) == {"burst_frames": 2}
    assert lab.parity_info("trichrome_single", {}) == {}
