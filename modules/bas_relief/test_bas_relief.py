"""Lab test of the bas-relief (modules/bas_relief/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 96, 64


def _p():
    yy, xx = np.mgrid[0:H, 0:W]
    return np.stack([(xx + 0.5) / W, (yy + 0.5) / H], axis=-1)


def _run(scene, **u):
    u = dict({"amount": 1.0, "shift_mm": 0.6, "angle": 0.0, "width": W, "height": H, "scene": scene}, **u)
    return reg.LAB["bas_relief"].scene_light(scene.copy(), {"p": _p(), "px": _p() * [W, H]}, u)


def _square():
    s = np.full((H, W, 3), 0.05)
    s[16:48, 32:64] = 0.6  # bright square on a dark ground
    return s


def test_off_is_identity():
    s = _square()
    lab = reg.LAB["bas_relief"]
    u = {"amount": 0.0, "shift_mm": 0.3, "angle": 10.0, "width": W, "height": H, "scene": s}
    assert lab.scene_light(s, {"p": _p(), "px": _p()}, u) is s
    assert np.array_equal(reg.apply_hook("scene.light", s, {"p": _p(), "px": _p()}, {"width": W, "height": H, "scene": s}), s)


def test_even_areas_go_to_middle_grey():
    out = _run(_square())
    np.testing.assert_allclose(out[30, 10, 1], 0.05 * 0.19 / 0.06, rtol=1e-6)  # ground (toe ε)
    np.testing.assert_allclose(out[30, 45, 1], 0.6 * 0.19 / 0.61, rtol=1e-6)  # inside the square
    y = _square()[..., 1]
    np.testing.assert_allclose(_run(_square(), shift_mm=0.0)[..., 1], y * 0.19 / (y + 0.01), rtol=1e-6)  # no offset


def test_edges_light_and_dark_by_direction():
    out = _run(_square())  # shift to the right (angle 0): the positive is read 3.2 px further right
    assert out[30, 63, 1] > 1.5 and out[30, 31, 1] < 0.02  # right edge of the square light, left of it dark
    flip = _run(_square(), angle=180.0)
    assert flip[30, 32, 1] > 1.5 and flip[30, 64, 1] < 0.02


def test_colours_stay_and_amount_scales():
    s = np.full((H, W, 3), 0.2)
    s[..., 0] = 0.4
    out = _run(s)
    np.testing.assert_allclose(out[..., 0] / out[..., 2], 2.0, rtol=1e-9)
    half = _run(_square(), amount=0.5)
    np.testing.assert_allclose(half[30, 45, 1], 0.6 * (0.19 / 0.61) ** 0.5, rtol=1e-6)
