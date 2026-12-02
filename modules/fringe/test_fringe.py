"""Lab test of the color fringing (modules/fringe/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 160, 40
D65 = np.array([0.9505, 1.0, 1.089])
EDGE = 120  # backlight from this column on


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _scene():
    # dark area (Y 0.03) on the left, bright backlight (Y 8) on the right, like the device test lens_fringe
    scene = np.broadcast_to(D65 * 0.03, (H, W, 3)).astype(np.float32).copy()
    scene[:, EDGE:] = D65 * 8.0
    return scene


def _u(scene, **over):
    u = {"strength": 0.0, "width_um": 20.0, "threshold_ev": 2.5, "mode": 0.0, "hue": 285.0, "width": W, "height": H,
         "scene": scene}
    u.update(over)
    return u


def test_dark_side_of_highlight_is_tinted():
    lab = reg.LAB["fringe"]
    p, px = _grid()
    scene = _scene()
    # Width 4 px: fraction of the long side 4 / W, i.e. 4 / W · 36000 µm
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, strength=1.0, width_um=4.0 / W * 36000.0))
    rgb_in = scene @ lab.XYZ_TO_SRGB.T
    rgb_out = out @ lab.XYZ_TO_SRGB.T
    y = H // 2
    bg = lambda c: c[..., 2] / c[..., 1]  # noqa: E731
    # directly next to the edge: fringe full (ring 1 samples 2 px further right in the backlight), color hue_y1(285°)
    col = lab.hue_y1(285.0)
    np.testing.assert_allclose(rgb_out[y, EDGE - 1], rgb_in[y, EDGE - 1] * col, rtol=1e-3, atol=1e-5)
    assert bg(rgb_out[y, EDGE - 1]) > 1.1 * bg(rgb_in[y, EDGE - 1])  # more blue against green: violet
    # far away and on the bright side unchanged
    np.testing.assert_allclose(out[y, 20], scene[y, 20], rtol=1e-3)
    np.testing.assert_allclose(out[y, EDGE + 10], scene[y, EDGE + 10], rtol=1e-3)


def test_off_is_identity():
    lab = reg.LAB["fringe"]
    p, px = _grid()
    scene = _scene()
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, strength=0.0, mode=1.0))
    assert np.array_equal(out, scene)
    # likewise via the dispatcher with the defaults (fringe.strength = 0)
    s = {"width": W, "height": H, "scene": scene}
    assert np.array_equal(reg.apply_hook("scene.light", scene, {"p": p, "px": px}, s), scene)
