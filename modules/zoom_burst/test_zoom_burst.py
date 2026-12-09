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


def _left_far_right_near():
    depth = np.zeros((H, W), np.float32)
    depth[:, W // 2:] = 1.0  # right half near (z = 1), left half far (z = 0)
    return depth


def test_dolly_streaks_near_objects_more_than_far_ones():
    lab = reg.LAB["zoom_burst"]
    p, px = _grid()
    scene = _points((60, 50), (140, 50))  # both 40 px from the center, far on the left, near on the right
    u = _u(scene, amount=0.5, dolly=1.0, depth=_left_far_right_near())
    row = lab.scene_light(scene, {"p": p, "px": px}, u)[50, :, 1]
    near = np.count_nonzero(row[102:] > 1e-3)
    far = np.count_nonzero(row[:99] > 1e-3)
    assert near >= 35  # full streak from 40 to 80 px
    assert far <= 2  # dolly 1: far objects (z = 0) keep their scale, the point stays sharp
    np.testing.assert_allclose(row[60], 100.0, rtol=1e-6)
    # half dolly: the far streak gets (1 − dolly) = half the scale change, shorter than the near one
    half = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=0.5, dolly=0.5, depth=_left_far_right_near()))
    far_half = np.count_nonzero(half[50, :99, 1] > 1e-3)
    assert 8 <= far_half < near
    # without dolly the depth map changes nothing: both streaks are equally long
    same = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=0.5, depth=_left_far_right_near()))[50, :, 1]
    assert abs(np.count_nonzero(same[102:] > 1e-3) - np.count_nonzero(same[:99] > 1e-3)) <= 1


def test_dolly_without_depth_map_is_uniform():
    lab = reg.LAB["zoom_burst"]
    p, px = _grid()
    scene = _points((60, 50), (140, 50))
    for vf in (False, True):
        out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=0.4, dolly=1.0, viewfinder=vf))
        plain = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=0.4, viewfinder=vf))
        np.testing.assert_array_equal(out, plain)


def test_protect_keeps_the_center_and_fades_to_the_corner():
    lab = reg.LAB["zoom_burst"]
    p, px = _grid()
    # points on the ray right of the center: 10 px (r ≈ 0.09, inside the protected zone) and 35 px (r ≈ 0.31)
    scene = _points((110, 50), (135, 50))
    off = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=0.3))[..., 1]
    on = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=0.3, protect=0.2))[..., 1]
    # inside the zone no streak: the 10 px point stays as it is
    np.testing.assert_allclose(on[50, 105:125], scene[50, 105:125, 1], atol=1e-4)
    assert off[50, 112:115].max() > 1.0
    # beyond the zone the streak grows with r: without protection 35 / 0.7 → up to x ≈ 150, with it much shorter
    lit_off = np.nonzero(off[50, 137:] > 1e-3)[0].max() + 137
    lit_on = np.nonzero(on[50, 137:] > 1e-3)[0]
    assert lit_off >= 148 and (lit_on.size == 0 or lit_on.max() + 137 < 142)


def test_protect_weight_moves_the_start_of_the_ramp():
    w = reg.LAB["zoom_burst"].protect_weight
    c, frame, a = np.array([0.5, 0.5]), np.array([1.0, 1.0]), np.array([1.0, 1.0])
    r = np.linspace(0.0, 1.0, 101)
    p = c + np.stack([r * 0.5, r * 0.5], axis=-1)  # along the diagonal: r = 1 at the corner
    np.testing.assert_allclose(w(p, c, frame, 0.0, a), 1.0)  # off
    for pr in (0.2, 0.6):
        out = w(p, c, frame, pr, a)
        assert np.all(out[r <= pr] == 0.0)  # 0 % up to the set distance
        np.testing.assert_allclose(out[-1], 1.0)  # 100 % at the corner
        assert np.all(np.diff(out) >= 0.0)
    # a larger setting starts the ramp later
    assert w(p, c, frame, 0.6, a)[70] < w(p, c, frame, 0.2, a)[70]
