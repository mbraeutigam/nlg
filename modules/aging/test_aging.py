"""Lab test of fading and yellowing (modules/aging/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg


def _ctx(n: int) -> dict:
    return {"px": np.zeros((n, 2), np.float32)}


def test_off_is_identity():
    lab = reg.LAB["aging"]
    c = np.array([[0.01, 0.02, 0.03], [0.3, 0.2, 0.1], [1.0, 1.0, 1.0]], np.float32)
    assert lab.aging_color(c, _ctx(len(c)), {"fade": 0.0, "fade_light": 1.0, "yellowing": 0.0}) is c
    assert np.array_equal(reg.apply_hook("aging.color", c, _ctx(len(c)), {}), c)
    assert reg.RETIRED_NAMES["fade"] == ("aging.fade",)
    assert reg.RETIRED_NAMES["fade_light"] == ("aging.fade_light",)
    assert reg.RETIRED_NAMES["yellowing"] == ("aging.yellowing",)


def test_fade_limits_dye_loss_to_60_percent():
    c = np.array([[0.001, 0.01, 0.05], [0.1, 0.2, 0.5], [0.02, 0.6, 0.3]], np.float32)
    d0 = -np.log10(c)
    for light in (0.0, 1.0):
        for fade in (0.3, 1.0, 2.0):  # limited above 1
            out = reg.apply_hook("aging.color", c, _ctx(len(c)), {"aging.fade": fade, "aging.fade_light": light})
            loss = 1.0 - (-np.log10(out)) / d0
            assert np.all(loss <= 0.6 + 1e-5) and np.all(loss > 0.0)
    # stored in the dark: cyan (red) loses the full 60 %, magenta (green) the least → red cast
    dark = reg.apply_hook("aging.color", c, _ctx(len(c)), {"aging.fade": 1.0})
    np.testing.assert_allclose(-np.log10(dark[:, 0]), 0.4 * d0[:, 0], rtol=1e-5)
    np.testing.assert_allclose(-np.log10(dark[:, 1]), 0.79 * d0[:, 1], rtol=1e-5)
    # in light: magenta (green) loses the full 60 %
    lit = reg.apply_hook("aging.color", c, _ctx(len(c)), {"aging.fade": 1.0, "aging.fade_light": 1.0})
    np.testing.assert_allclose(-np.log10(lit[:, 1]), 0.4 * d0[:, 1], rtol=1e-5)


def test_yellowing_reduces_blue():
    c = np.array([[0.5, 0.5, 0.5], [1.0, 1.0, 1.0]], np.float32)
    out = reg.apply_hook("aging.color", c, _ctx(len(c)), {"aging.yellowing": 0.5})
    np.testing.assert_allclose(out, c * np.array([1.0, 0.975, 0.9], np.float32), rtol=1e-6)
