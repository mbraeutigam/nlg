"""Lab test of the daguerreotype (modules/daguerreotype/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.effects.plate import plate_weights
from nlglab.gen import modules as reg

H, W = 128, 192


def _px():
    yy, xx = np.mgrid[0:H, 0:W]
    return np.stack([xx + 0.5, yy + 0.5], axis=-1).reshape(-1, 2)


def _u(**over):
    u = {"amount": 1.0, "tarnish": 0.3, "um_per_px": 36000.0 / W, "width": W, "height": H}
    u.update(over)
    return u


def _plate(c, **over):
    return reg.LAB["daguerreotype"].print_color(c, {"px": _px()}, _u(**over))


def test_off_is_identity():
    c = np.full((H * W, 3), 0.3, np.float32)
    assert reg.LAB["daguerreotype"].print_color(c, {"px": _px()}, _u(amount=0.0)) is c
    assert np.array_equal(reg.apply_hook("print.color", c, {"px": _px()},
                                         {"um_per_px": 300.0, "width": W, "height": H}), c)


def test_blue_sensitive_with_blue_black_shadows():
    lab = reg.LAB["daguerreotype"]
    np.testing.assert_allclose(plate_weights(0.0), [0.00, 0.12, 0.88])  # same weights as collodion (ortho 0)
    red = _plate(np.tile([0.6, 0.05, 0.05], (H * W, 1)), tarnish=0.0)
    blue = _plate(np.tile([0.05, 0.05, 0.6], (H * W, 1)), tarnish=0.0)
    assert red.mean() < 0.3 * blue.mean()  # red renders dark
    black = _plate(np.zeros((H * W, 3)), tarnish=0.0)[0]
    np.testing.assert_allclose(black, lab.MIRROR)
    assert black[2] > black[0]  # the shadows are the mirror: blue-black


def test_tarnish_only_at_the_edge():
    grey = np.full((H * W, 3), 0.4)
    clean = _plate(grey, tarnish=0.0).reshape(H, W, 3)
    old = _plate(grey, tarnish=1.0).reshape(H, W, 3)
    assert np.allclose(old[H // 2, W // 2], clean[H // 2, W // 2], atol=1e-3)
    edge = old[H // 2, 0] / clean[H // 2, 0]
    assert np.ptp(edge) > 0.05  # coloured, not only darker


def test_tarnish_colours_follow_the_film_thickness():
    lab = reg.LAB["daguerreotype"]
    f = lab.tarnish_factor(np.array([0.0, 0.25, 0.85]))
    np.testing.assert_allclose(f[0], [1.0, 1.0, 1.0])
    assert f[1, 0] > f[1, 2]  # thin film: blue goes first, yellow-brown
    assert f[2, 2] > f[2, 0]  # thicker film: blue comes back


def test_every_control_acts_on_a_small_image():
    ramp = np.repeat(np.tile(np.linspace(0.0, 1.0, W), H)[:, None], 3, axis=1)
    base = _plate(ramp)
    assert np.abs(_plate(ramp, tarnish=1.0) - base).mean() > 1e-3
