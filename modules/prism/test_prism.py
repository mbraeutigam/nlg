"""Lab test of the prism filter (modules/prism/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 120, 60


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _u(scene, **over):
    u = {"amount": 0.0, "offset": 0.08, "angle": 0.0, "coverage": 0.5, "dispersion": 0.5, "width": W, "height": H,
         "scene": scene}
    u.update(over)
    return u


def _point_scene():
    # dark scene with one white point light in the middle
    s = np.full((H, W, 3), 0.01, np.float32)
    s[H // 2, W // 2] = 50.0
    return s


def test_off_is_identity():
    p, px = _grid()
    scene = _point_scene()
    out = reg.LAB["prism"].scene_light(scene, {"p": p, "px": px}, _u(scene))
    assert np.array_equal(out, scene)
    s = {"width": W, "height": H, "scene": scene}
    assert np.array_equal(reg.apply_hook("scene.light", scene, {"p": p, "px": px}, s), scene)


def test_copy_appears_behind_the_facet_with_rainbow():
    lab = reg.LAB["prism"]
    p, px = _grid()
    scene = _point_scene()
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=1.0, offset=0.2, coverage=1.0, dispersion=1.0))
    rgb = out @ lab.XYZ_TO_SRGB.T
    row = rgb[H // 2]
    # the copy lies 0.2 · 120 = 24 px to the right; red is deflected less (18 px), blue more (30 px)
    assert row[W // 2 + 18, 0] > 10 * row[W // 2 + 18, 2]
    assert row[W // 2 + 30, 2] > 3 * row[W // 2 + 30, 0]  # violet keeps a little red
    # the direct image keeps half its light behind the facet
    np.testing.assert_allclose(rgb[H // 2, W // 2].sum(), 0.5 * (scene[H // 2, W // 2] @ lab.XYZ_TO_SRGB.T).sum(), rtol=0.05)


def test_white_stays_white():
    lab = reg.LAB["prism"]
    p, px = _grid()
    scene = np.ones((H, W, 3), np.float32) @ lab.SRGB_TO_XYZ.T.astype(np.float32)
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=1.0, coverage=1.0, dispersion=1.0))
    np.testing.assert_allclose(out, scene, rtol=1e-3, atol=1e-3)
