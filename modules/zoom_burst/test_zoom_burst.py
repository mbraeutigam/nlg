"""Lab test of the zoom burst (modules/zoom_burst/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 200, 100
CX, CY = 100.5 / W, 50.5 / H  # center on the pixel (100, 50)


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _u(scene, **over):
    u = {"amount": 0.0, "center_x": CX, "center_y": CY, "width": W, "height": H, "scene": scene}
    u.update(over)
    return u


def _points(*xy):
    s = np.zeros((H, W, 3), np.float32)
    for x, y in xy:
        s[y, x] = 100.0
    return s


def test_off_is_identity():
    p, px = _grid()
    scene = _points((140, 50))
    out = reg.LAB["zoom_burst"].scene_light(scene, {"p": p, "px": px}, _u(scene))
    assert np.array_equal(out, scene)
    s = {"width": W, "height": H, "scene": scene}
    assert np.array_equal(reg.apply_hook("scene.light", scene, {"p": p, "px": px}, s), scene)


def test_radial_streak_away_from_the_center():
    lab = reg.LAB["zoom_burst"]
    p, px = _grid()
    scene = _points((140, 50), (100, 50))
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=0.5))[..., 1]
    # the point in the center stays sharp: every sample falls on the center
    np.testing.assert_allclose(out[50, 100], 100.0, rtol=1e-6)
    # the point 40 px right of the center: magnification 1 … 0.5 → streak from 40 to 80 px, outwards only
    row = out[50]
    lit = np.nonzero(row[102:] > 1e-3)[0] + 102  # pixel 101 still sees the center point (bilinear)
    assert lit.min() == 140 and 178 <= lit.max() <= 181
    # radial: nothing across the ray (rows 49 and 51 still see row 50 through the bilinear sampling)
    assert np.all(out[48, 102:] == 0.0) and np.all(out[52, 102:] == 0.0)
    # farther out the streak gets fainter (the same light spread over a longer stretch per unit of time)
    assert row[140:160].mean() > row[160:181].mean() > 0.0


def test_center_in_the_image_crop_and_viewfinder():
    lab = reg.LAB["zoom_burst"]
    p, px = _grid()
    scene = _points((150, 50))
    # crop of half the width: center_x 0.99 of the crop is uv 0.5 + 0.49 · 0.5 = 0.745 of the scene (pixel 148.5)
    for vf in (False, True):
        u = _u(scene, amount=0.5, center_x=0.99, center_y=0.505, frame_w=0.5, viewfinder=vf)
        out = lab.scene_light(scene, {"p": p, "px": px}, u)[..., 1]
        lit = np.nonzero(out[50] > 1e-3)[0]
        assert lit.min() >= 149 and lit.max() <= 153  # short streak: the point lies near the center


def test_keeps_earlier_changes():
    lab = reg.LAB["zoom_burst"]
    p, px = _grid()
    scene = _points((140, 50))
    xyz = scene + np.float32(0.5)
    out = lab.scene_light(xyz, {"p": p, "px": px}, _u(scene, amount=0.3))
    ref = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=0.3))
    np.testing.assert_allclose(out, ref + 0.5, atol=1e-4)
