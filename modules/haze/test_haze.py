"""Lab test of the atmospheric haze (modules/haze/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 40, 100


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _u(**over):
    u = {"density": 0.0, "horizon": 0.45, "blue": 1.5, "airlight": 2.0, "width": W, "height": H}
    u.update(over)
    return u


def _grey(y=0.18):
    lab = reg.LAB["haze"]
    return np.full((H, W, 3), y, np.float32) @ lab.SRGB_TO_XYZ.T.astype(np.float32)


def test_off_is_identity():
    p, px = _grid()
    scene = _grey()
    out = reg.LAB["haze"].scene_light(scene, {"p": p, "px": px}, _u())
    assert np.array_equal(out, scene)
    s = {"width": W, "height": H, "scene": scene}
    assert np.array_equal(reg.apply_hook("scene.light", scene, {"p": p, "px": px}, s), scene)


def test_koschmieder_haze_grows_towards_the_horizon():
    lab = reg.LAB["haze"]
    p, px = _grid()
    scene = np.zeros((H, W, 3), np.float32)  # black scene: only airlight · (1 − T) remains
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(density=0.1, horizon=0.4, blue=0.0)) @ lab.XYZ_TO_SRGB.T
    g = out[:, W // 2, 1]
    a = lab.airlight(2.0)[1]
    # sky (above the horizon) at the largest distance: 1 − exp(−0.1 · 40)
    np.testing.assert_allclose(g[10], a * (1.0 - np.exp(-0.1 * lab.D_MAX)), rtol=1e-4)
    # below the horizon the haze decreases monotonically towards the bottom edge, where d = 1
    below = g[41:]
    assert np.all(np.diff(below) < 0)
    y_last = (H - 0.5) / H
    np.testing.assert_allclose(g[-1], a * (1.0 - np.exp(-0.1 * 0.6 / (y_last - 0.4))), rtol=1e-4)


def test_transmission_of_the_scene_light():
    lab = reg.LAB["haze"]
    p, px = _grid()
    u = _u(density=0.05, horizon=0.3, blue=0.0)
    lit = lab.scene_light(_grey(1.0), {"p": p, "px": px}, u) @ lab.XYZ_TO_SRGB.T
    dark = lab.scene_light(_grey(0.0), {"p": p, "px": px}, u) @ lab.XYZ_TO_SRGB.T
    # L = L0 · T + A · (1 − T): the difference of two scenes is L0 · T
    t = (lit - dark)[..., 1]
    y = (np.arange(H) + 0.5) / H
    d = np.where(y > 0.3, np.minimum(0.7 / np.maximum(y - 0.3, 1e-9), lab.D_MAX), lab.D_MAX)
    np.testing.assert_allclose(t[:, 0], np.exp(-0.05 * d), rtol=1e-3, atol=1e-4)


def test_distance_turns_blue():
    lab = reg.LAB["haze"]
    p, px = _grid()
    scene = np.zeros((H, W, 3), np.float32)
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(density=0.05, horizon=0.0, blue=4.0)) @ lab.XYZ_TO_SRGB.T
    a = lab.airlight(2.0)
    rel = out[H - 1, W // 2] / a  # near: blue scatters more than red (Rayleigh λ^−4)
    assert rel[2] > 1.5 * rel[0]
    grey = lab.scene_light(scene, {"p": p, "px": px}, _u(density=0.05, horizon=0.0, blue=0.0)) @ lab.XYZ_TO_SRGB.T
    rel0 = grey[H - 1, W // 2] / a  # k = 0: the same transmission in all channels
    np.testing.assert_allclose(rel0, rel0[1], rtol=1e-4)  # 4-decimal matrices and float32


def test_airlight_brightness_in_ev():
    lab = reg.LAB["haze"]
    p, px = _grid()
    scene = np.zeros((H, W, 3), np.float32)
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(density=0.5, horizon=1.0, airlight=1.0))
    # whole frame is sky, T = exp(−20): the light is the airlight, Y = 0.18 · 2^1
    np.testing.assert_allclose(out[..., 1], 0.36, rtol=1e-3)
