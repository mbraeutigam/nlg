"""Lab test of the vignette (modules/vignette/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np
import pytest

from nlglab.gen import modules as reg

W, H = 300, 200


def _u(**over):
    u = {"ev": 0.0, "shape": 0.5, "frame_w": 1.0, "frame_h": 1.0, "width": W, "height": H}
    u.update(over)
    return u


def _points():
    # image center and two corners of the full crop (p in uv, px in pixels)
    p = np.array([[0.5, 0.5], [0.0, 0.0], [1.0, 1.0]])
    return p, p * np.array([W, H])


def test_corner_is_darker_by_ev():
    # Formula as in the shader: factor 2^(−ev · r^shape), r = 1 in the corner of the crop. ev = +1 darkens the corner
    # by the factor 2^−1, ev = −1 brightens it by 2^+1 (golden case vignette: ev = −1.5).
    lab = reg.LAB["vignette"]
    p, px = _points()
    xyz = np.full((3, 3), 0.18)
    for ev in (1.0, -1.0):
        out = lab.exposure_light(xyz, {"p": p, "px": px}, _u(ev=ev, shape=0.5))
        np.testing.assert_allclose(out[0], xyz[0], atol=1e-6)  # center unchanged
        np.testing.assert_allclose(out[1:] / xyz[1:], 2.0 ** -ev, atol=1e-6)


def test_frame_corner_gets_full_ev():
    # crop 0.5 × 0.5: the corner of the crop gets the full darkening
    lab = reg.LAB["vignette"]
    p = np.array([[0.25, 0.25]])
    out = lab.exposure_light(np.full((1, 3), 1.0), {"p": p, "px": p * [W, H]}, _u(ev=1.0, frame_w=0.5, frame_h=0.5))
    np.testing.assert_allclose(out, 0.5, atol=1e-6)


def test_off_is_identity():
    lab = reg.LAB["vignette"]
    rng = np.random.default_rng(1)
    xyz = rng.random((H, W, 3)).astype(np.float32)
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    p = px / [W, H]
    out = lab.exposure_light(xyz, {"p": p, "px": px}, _u(ev=0.0, shape=0.9))
    assert np.array_equal(out, xyz)
    # likewise via the dispatcher with the defaults (vignette.ev = 0)
    assert np.array_equal(reg.apply_hook("exposure.light", xyz, {"p": p, "px": px}, {"width": W, "height": H}), xyz)


def test_apply_hook_uses_module_settings():
    p, px = _points()
    xyz = np.full((3, 3), 0.18)
    s = {"vignette.ev": 1.0, "vignette.shape": 0.5, "frame_w": 1.0, "frame_h": 1.0, "width": W, "height": H}
    out = reg.apply_hook("exposure.light", xyz, {"p": p, "px": px}, s)
    np.testing.assert_allclose(out[1:] / xyz[1:], 0.5, atol=1e-6)


def test_missing_frame_size_names_module():
    # If width/height (frame entries from FRAME_KEYS) are missing, the message names module and value
    lab = reg.LAB["vignette"]
    p, px = _points()
    u = _u(ev=1.0)
    del u["height"]
    with pytest.raises(KeyError, match="Module vignette: value height is missing"):
        lab.exposure_light(np.full((3, 3), 0.18), {"p": p, "px": px}, u)
