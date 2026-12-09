"""Lab test of the radial distortion (modules/distortion/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np
import pytest

from nlglab.gen import modules as reg

W, H = 240, 160


def _grid(w=W, h=H):
    yy, xx = np.mgrid[0:h, 0:w]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [w, h], px


def _u(scene, **over):
    u = {"amount": 0.0, "width": scene.shape[1], "height": scene.shape[0], "scene": scene}
    u.update(over)
    return u


def _hline(y, w=W, h=H):
    s = np.zeros((h, w, 3), np.float32)
    s[y, :] = 10.0
    return s


def _row_of_line(img, x):
    """Centroid row of the line in column x."""
    col = img[:, x, 1].astype(np.float64)
    return float((col * np.arange(len(col))).sum() / col.sum())


def test_off_is_identity():
    p, px = _grid()
    scene = _hline(30)
    out = reg.LAB["distortion"].scene_light(scene, {"p": p, "px": px}, _u(scene))
    assert np.array_equal(out, scene)
    s = {"width": W, "height": H, "scene": scene}
    assert np.array_equal(reg.apply_hook("scene.light", scene, {"p": p, "px": px}, s), scene)


def test_inverse_solves_the_brown_conrady_model():
    lab = reg.LAB["distortion"]
    asp = np.array([1.0, H / W])
    p, _ = _grid()
    for k in (-0.25, -0.1, 0.1, 0.25):
        q = lab.source_position(p, k, asp)
        r = np.linalg.norm((q - 0.5) * asp, axis=-1) / np.linalg.norm(0.5 * asp)  # scene radius
        rho = np.linalg.norm((p - 0.5) * asp, axis=-1) / np.linalg.norm(0.5 * asp)  # output radius
        np.testing.assert_allclose(r * (1 + k * r * r), lab.fill_scale(k, asp) * rho, atol=1e-9)


@pytest.mark.parametrize("amount", [-1.0, -0.4, 0.4, 1.0])
def test_line_through_the_center_stays_straight(amount):
    lab = reg.LAB["distortion"]
    h = H + 1  # odd: the middle row lies on the center
    p, px = _grid(W, h)
    scene = _hline(h // 2, W, h)
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=amount))
    rows = [_row_of_line(out, x) for x in range(0, W, 7)]
    np.testing.assert_allclose(rows, h // 2, atol=1e-6)


def test_line_near_the_edge_bends_with_the_sign():
    lab = reg.LAB["distortion"]
    p, px = _grid()
    scene = _hline(140)  # 60 px below the center
    bend = {}
    for amount in (-1.0, 1.0):
        out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=amount))
        # distance from the center row at the middle column minus near the left edge (> 0: bulges outwards)
        bend[amount] = (_row_of_line(out, W // 2) - H / 2) - (_row_of_line(out, 25) - H / 2)
    assert bend[-1.0] > 3.0  # barrel: the line bulges outwards in the middle
    assert bend[1.0] < -3.0  # pincushion: its ends flare outwards, the middle stays nearer the center


@pytest.mark.parametrize("w,h", [(240, 160), (160, 240), (300, 169), (200, 200)])
@pytest.mark.parametrize("amount", [-1.0, -0.3, 0.3, 1.0])
def test_no_sample_outside_the_frame(w, h, amount):
    lab = reg.LAB["distortion"]
    asp = np.array([w, h]) / max(w, h)
    k = lab.K_MAX * amount
    # the outermost output positions: the whole border of the frame
    t = np.linspace(0.0, 1.0, 401)
    border = np.concatenate([np.stack([t, np.zeros_like(t)], -1), np.stack([t, np.ones_like(t)], -1),
                             np.stack([np.zeros_like(t), t], -1), np.stack([np.ones_like(t), t], -1)])
    q = lab.source_position(border, k, asp)
    assert q.min() >= -1e-9 and q.max() <= 1.0 + 1e-9
    # and the frame is filled tightly: some border point samples the edge of the scene
    assert np.abs(q - 0.5).max() > 0.5 - 1e-6


def test_barrel_magnifies_the_center_and_keeps_the_corner():
    lab = reg.LAB["distortion"]
    asp = np.array([1.0, H / W])
    q = lab.source_position(np.array([[0.5 + 0.01, 0.5], [0.0, 0.0], [1.0, 1.0]]), -0.25, asp)
    assert q[0, 0] - 0.5 == pytest.approx(0.01 * 0.75, rel=1e-3)  # center: scene enlarged by 1 / (1 + k)
    np.testing.assert_allclose(q[1:], [[0.0, 0.0], [1.0, 1.0]], atol=1e-9)


def test_keeps_earlier_changes_and_does_not_blur():
    lab = reg.LAB["distortion"]
    p, px = _grid()
    scene = _hline(140)
    xyz = scene + np.float32(0.5)
    out = lab.scene_light(xyz, {"p": p, "px": px}, _u(scene, amount=-0.6))
    ref = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=-0.6))
    np.testing.assert_allclose(out, ref + 0.5, atol=1e-4)
    # purely geometric: a 1 px line stays thin (bilinear, magnified by 1 / 0.85 at most: no more than 3 rows)
    col = ref[:, W // 2, 1]
    assert np.count_nonzero(col > 1e-3) <= 3
    assert col.sum() == pytest.approx(10.0, rel=0.35)
