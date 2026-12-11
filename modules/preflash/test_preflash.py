"""Lab test of the pre-exposure (modules/preflash/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg


def _expose(xyz, shutter_s=None):
    """Stand-in for the core function expose: H per layer = XYZ (log10), flat (N, 3)."""
    return np.log10(np.maximum(np.asarray(xyz, np.float64).reshape(-1, 3), 1e-12))


def _u(**kw):
    return dict({"amount": 1.0, "ev": -3.0, "light_cct_k": 5500.0, "expose": _expose}, **kw)


def _ctx(h, w):
    return {"px": np.zeros((h, w, 2), np.float32)}


def _log_h(levels):
    return np.log10(np.repeat(np.asarray(levels, np.float64)[None, :, None], 3, axis=2))


def test_off_is_identity():
    lh = _log_h([1e-4, 0.18, 1.0])
    assert reg.LAB["preflash"].exposure_sum(lh, _ctx(1, 3), _u(amount=0.0)) is lh
    assert np.array_equal(reg.apply_hook("exposure.sum", lh, _ctx(1, 3), {}), lh)


def test_planck_curve():
    lab = reg.LAB["preflash"]
    for t, xy in ((2856.0, (0.4476, 0.4074)), (6500.0, (0.3135, 0.3236))):  # CIE illuminant A; Planck at 6500 K
        x = lab.planck_xyz(t)
        np.testing.assert_allclose((x[0] / x.sum(), x[1] / x.sum()), xy, atol=1e-3)
    warm, cool = lab.planck_xyz(2500.0), lab.planck_xyz(6500.0)
    assert warm[0] / warm[2] > 3.0 * cool[0] / cool[2]


def test_lifts_shadows_more_than_highlights():
    lab = reg.LAB["preflash"]
    lh = _log_h([1e-4, 1e-2, 0.18, 1.0])
    out = lab.exposure_sum(lh, _ctx(1, 4), _u())
    flash = lab.flash_xyz(_u())
    np.testing.assert_allclose(10.0 ** out[0], 10.0 ** lh[0] + flash, rtol=1e-6)  # H' = H + H_flash
    assert abs(float(flash[1]) - 0.18 / 8.0) < 1e-7  # −3 EV relative to middle grey
    gain = (out - lh)[0, :, 1]
    assert np.all(np.diff(gain) < 0.0)  # the lift falls from the shadows to the highlights
    assert gain[0] > 2.0 and gain[-1] < 0.01
    # amount scales the flash linearly, ev in stops
    np.testing.assert_allclose(lab.flash_xyz(_u(amount=0.5)), 0.5 * flash, rtol=1e-6)
    np.testing.assert_allclose(lab.flash_xyz(_u(ev=-2.0)), 2.0 * flash, rtol=1e-6)


def test_light_color_and_viewfinder():
    lab = reg.LAB["preflash"]
    warm, day = lab.flash_xyz(_u(light_cct_k=2800.0)), lab.flash_xyz(_u())
    assert warm[1] == day[1] and warm[2] / warm[0] < 0.6 * day[2] / day[0]
    # viewfinder: camera image balanced to D65; with a D65 scene the flash is the same as in the photo
    np.testing.assert_allclose(lab.flash_xyz(_u(viewfinder=True, scene_white=(0.95047, 1.0, 1.08883))), day, rtol=1e-6)
    # under tungsten scene light the viewfinder sees the daylight flash bluer, like the photo relative to the scene
    a = lab.planck_xyz(2856.0)
    vf = lab.flash_xyz(_u(viewfinder=True, scene_white=tuple(a / a[1])))
    assert vf[2] / vf[0] > 2.0 * day[2] / day[0]
