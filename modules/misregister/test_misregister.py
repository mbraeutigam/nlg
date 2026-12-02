"""Lab test of the misregistration (modules/misregister/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 100, 50


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _scene():
    # Scene with vertical edges and color: red, green and blue shares differ per column
    rng = np.random.default_rng(3)
    cols = rng.random((W, 3)) * 2.0
    return np.broadcast_to(cols, (H, W, 3)).astype(np.float32).copy()


def _u(scene, **over):
    u = {"r_x_um": 0.0, "r_y_um": 0.0, "b_x_um": 0.0, "b_y_um": 0.0, "width": W, "height": H, "scene": scene}
    u.update(over)
    return u


def test_shift_moves_red_only():
    # 3 px to the right: offset in uv = r_x / 36000 / asp.x with asp.x = 1 (the width is the long side)
    lab = reg.LAB["misregister"]
    p, px = _grid()
    scene = _scene()
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, r_x_um=3.0 / W * 36000.0))
    rgb_in = scene @ lab.XYZ_TO_SRGB.T
    rgb_out = out @ lab.XYZ_TO_SRGB.T
    # Red at position x = red of the scene at x − 3 (at the left border the first column, like CLAMP_TO_EDGE)
    np.testing.assert_allclose(rgb_out[:, 3:, 0], rgb_in[:, :-3, 0], rtol=1e-3, atol=1e-3)
    np.testing.assert_allclose(rgb_out[:, :3, 0], rgb_in[:, :1, 0].repeat(3, axis=1), rtol=1e-3, atol=1e-3)
    # Green and blue unchanged
    np.testing.assert_allclose(rgb_out[..., 1:], rgb_in[..., 1:], rtol=1e-3, atol=1e-3)


def test_off_is_identity():
    lab = reg.LAB["misregister"]
    p, px = _grid()
    scene = _scene()
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene))
    assert np.array_equal(out, scene)
    # likewise via the dispatcher with the defaults (all offsets 0)
    s = {"width": W, "height": H, "scene": scene}
    assert np.array_equal(reg.apply_hook("scene.light", scene, {"p": p, "px": px}, s), scene)
