"""Lab test of the anamorphic streak (modules/anamorphic/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 200, 60
DARK = 0.01


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _u(scene, **over):
    u = {"amount": 0.0, "length": 0.4, "hue": 220.0, "saturation": 0.8, "width": W, "height": H, "scene": scene}
    u.update(over)
    return u


def _lamp_scene(y=1000.0):
    # dark scene with one bright lamp of 6 × 4 px in the middle
    s = np.full((H, W, 3), DARK, np.float32)
    s[H // 2 - 2 : H // 2 + 2, W // 2 - 3 : W // 2 + 3] = y
    return s


def test_off_is_identity():
    p, px = _grid()
    scene = _lamp_scene()
    out = reg.LAB["anamorphic"].scene_light(scene, {"p": p, "px": px}, _u(scene))
    assert np.array_equal(out, scene)
    s = {"width": W, "height": H, "scene": scene}
    assert np.array_equal(reg.apply_hook("scene.light", scene, {"p": p, "px": px}, s), scene)


def test_streak_is_a_horizontal_blue_line():
    lab = reg.LAB["anamorphic"]
    p, px = _grid()
    scene = _lamp_scene()
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=1.0))
    add = (out - scene) @ lab.XYZ_TO_SRGB.T
    row = add[H // 2, :]
    # left and right of the lamp the row gets light (mean over 20 px, the taps are dithered per pixel)
    for x0 in (W // 2 - 40, W // 2 + 20):
        assert row[x0 : x0 + 20, 1].mean() > 0.05
    # above and below the lamp nothing but the streak of the dark background (DARK · 0.08 · tint)
    assert np.abs(add[5]).max() < 0.08 * DARK * 3.0
    # blue (hue 220)
    assert row[:, 2].sum() > 2.0 * row[:, 0].sum()


def test_longer_streak_reaches_further():
    lab = reg.LAB["anamorphic"]
    p, px = _grid()
    scene = _lamp_scene()
    far = slice(0, 40)  # 60 … 100 px left of the lamp
    short = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=1.0, length=0.1)) - scene
    long = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=1.0, length=0.6)) - scene
    assert long[H // 2, far, 1].sum() > 3.0 * short[H // 2, far, 1].sum()


def test_uniform_field_gains_the_share_of_the_light():
    # the weights sum to the integral of the kernel: a uniform field gains exactly 0.08 · amount · tint
    lab = reg.LAB["anamorphic"]
    p, px = _grid()
    scene = np.broadcast_to(np.ones(3) @ lab.SRGB_TO_XYZ.T, (H, W, 3)).astype(np.float32).copy()
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=0.5, saturation=0.0))
    add = (out - scene) @ lab.XYZ_TO_SRGB.T
    np.testing.assert_allclose(add, 0.04, rtol=1e-3)


def test_streak_light_is_linear_in_the_scene_light():
    lab = reg.LAB["anamorphic"]
    p, px = _grid()
    a = _lamp_scene()
    b = 2.0 * a
    da = lab.scene_light(a, {"p": p, "px": px}, _u(a, amount=1.0)) - a
    db = lab.scene_light(b, {"p": p, "px": px}, _u(b, amount=1.0)) - b
    np.testing.assert_allclose(db, 2.0 * da, rtol=1e-4, atol=1e-6)
