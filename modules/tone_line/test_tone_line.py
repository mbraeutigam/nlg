"""Lab test of the tone line (modules/tone_line/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 96, 64


def _p():
    yy, xx = np.mgrid[0:H, 0:W]
    return np.stack([(xx + 0.5) / W, (yy + 0.5) / H], axis=-1)


def _run(scene, **u):
    u = dict({"amount": 1.0, "width_mm": 0.4, "threshold": 0.6, "width": W, "height": H, "scene": scene}, **u)
    return reg.LAB["tone_line"].scene_light(scene.copy(), {"p": _p(), "px": _p() * [W, H]}, u)


def _square(hi=0.6):
    s = np.full((H, W, 3), 0.05)
    s[16:48, 32:64] = hi  # bright square on a dark ground
    return s


def test_off_is_identity():
    s = _square()
    lab = reg.LAB["tone_line"]
    u = {"amount": 0.0, "width_mm": 0.1, "threshold": 0.6, "width": W, "height": H, "scene": s}
    assert lab.scene_light(s, {"p": _p(), "px": _p()}, u) is s
    out = reg.apply_hook("scene.light", s, {"p": _p(), "px": _p()}, {"width": W, "height": H, "scene": s})
    assert np.array_equal(out, s)


def test_outline_on_white():
    y = _run(_square())[..., 1]
    np.testing.assert_allclose([y[30, 10], y[30, 45]], 1.0, rtol=1e-9)  # even areas white, dark or bright
    for q in (y[30, 32], y[30, 63], y[16, 45], y[47, 45]):  # all four edges give a line, whatever their direction
        assert q < 0.1
    assert y[30, 31] > 0.9 and y[15, 45] > 0.9  # line on the bright side only


def test_threshold_and_width():
    weak = _square(0.12)  # weak edge, about 1.3 EV
    assert _run(weak, threshold=0.2)[30, 32, 1] < 0.9
    assert _run(weak, threshold=1.0)[30, 32, 1] > 0.999
    lines = lambda w: np.sum(1.0 - _run(_square(), width_mm=w)[..., 1])
    assert lines(0.4) > 1.5 * lines(0.1)


def test_amount_mixes():
    s = _square()
    np.testing.assert_allclose(_run(s, amount=0.5), 0.5 * (s + _run(s)), rtol=1e-9)
