"""Lab test of the motion blur (modules/motion_blur/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 200, 60


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _u(scene, **over):
    u = {"length": 0.0, "angle": 0.0, "flash": 0.0, "width": W, "height": H, "scene": scene}
    u.update(over)
    return u


def _point_scene():
    s = np.zeros((H, W, 3), np.float32)
    s[H // 2, W // 2] = 100.0
    return s


def test_off_is_identity():
    p, px = _grid()
    scene = _point_scene()
    out = reg.LAB["motion_blur"].scene_light(scene, {"p": p, "px": px}, _u(scene))
    assert np.array_equal(out, scene)
    s = {"width": W, "height": H, "scene": scene}
    assert np.array_equal(reg.apply_hook("scene.light", scene, {"p": p, "px": px}, s), scene)


def test_point_becomes_a_line_along_the_motion():
    lab = reg.LAB["motion_blur"]
    p, px = _grid()
    scene = _point_scene()
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, length=0.1))  # 0.1 · 200 = 20 px
    y = out[..., 1]
    np.testing.assert_allclose(y.sum(), scene[..., 1].sum(), rtol=1e-4)  # light is only moved
    row = y[H // 2]
    lit = np.nonzero(row > 1e-3)[0]
    assert 18 <= lit.size <= 22 and abs(lit.mean() - W // 2) <= 1.0  # centered on the point, about 20 px long
    assert np.all(y[H // 2 - 1] == 0.0) and np.all(y[H // 2 + 1] == 0.0)  # nothing across the motion
    # box blur: the line is evenly bright
    inner = row[W // 2 - 7:W // 2 + 8]
    assert inner.max() < 1.6 * inner.min()


def test_vertical_motion_and_viewfinder():
    lab = reg.LAB["motion_blur"]
    p, px = _grid()
    scene = _point_scene()
    for vf in (False, True):
        out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, length=0.1, angle=90.0, viewfinder=vf))
        y = out[..., 1]
        np.testing.assert_allclose(y.sum(), scene[..., 1].sum(), rtol=1e-4)
        assert np.all(y[:, W // 2 - 1] == 0.0) and np.count_nonzero(y[:, W // 2] > 1e-3) >= 15


def test_rear_flash_leaves_a_sharp_image_at_the_end_of_the_path():
    lab = reg.LAB["motion_blur"]
    p, px = _grid()
    scene = _point_scene()
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, length=0.1, flash=0.5))
    row = out[H // 2, :, 1]
    # the image moves to the right by 20 px; the flash at the end puts half the light 10 px right of the point
    assert row.argmax() == W // 2 + 10
    np.testing.assert_allclose(row[W // 2 + 10], 50.0 + 50.0 / 16 * 0.8, rtol=0.25)
    np.testing.assert_allclose(out[..., 1].sum(), scene[..., 1].sum(), rtol=1e-4)


def test_keeps_earlier_changes():
    lab = reg.LAB["motion_blur"]
    p, px = _grid()
    scene = _point_scene()
    xyz = scene + np.float32(0.25)  # light added by an earlier module
    out = lab.scene_light(xyz, {"p": p, "px": px}, _u(scene, length=0.05))
    ref = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, length=0.05))
    np.testing.assert_allclose(out, ref + 0.25, atol=1e-4)


def _two_points_scene():
    s = np.zeros((H, W, 3), np.float32)
    s[H // 4, W // 2] = 100.0  # top row: far (depth map rises from 0 at the top)
    s[3 * H // 4, W // 2] = 100.0  # bottom row: near
    return s


def _lit_length(row):
    return np.count_nonzero(row > 1e-3)


def test_parallax_blurs_near_objects_more_than_far_ones():
    lab = reg.LAB["motion_blur"]
    p, px = _grid()
    scene = _two_points_scene()
    depth = np.repeat(np.linspace(0.0, 1.0, H)[:, None], W, axis=1)  # 0 = far at the top, 1 = near at the bottom
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, length=0.1, parallax=1.0, depth=depth))
    far, near = _lit_length(out[H // 4, :, 1]), _lit_length(out[3 * H // 4, :, 1])
    assert near >= 2 * far and near >= 12
    # without parallax both blur by the same path
    same = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, length=0.1, parallax=0.0, depth=depth))
    assert abs(_lit_length(same[H // 4, :, 1]) - _lit_length(same[3 * H // 4, :, 1])) <= 1


def test_parallax_without_depth_map_is_uniform():
    lab = reg.LAB["motion_blur"]
    p, px = _grid()
    scene = _two_points_scene()
    u = _u(scene, length=0.1, parallax=1.0)
    out = lab.scene_light(scene, {"p": p, "px": px}, u)
    plain = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, length=0.1))
    np.testing.assert_array_equal(out, plain)
