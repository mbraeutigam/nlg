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


# --- kind 1 to 3: fisheye, circular fisheye, swing-lens cylinder ---------------------------------------------------

def _border(n=401):
    t = np.linspace(0.0, 1.0, n)
    return np.concatenate([np.stack([t, np.zeros_like(t)], -1), np.stack([t, np.ones_like(t)], -1),
                           np.stack([np.zeros_like(t), t], -1), np.stack([np.ones_like(t), t], -1)])


def test_kind_zero_is_the_radial_lens():
    p, px = _grid()
    scene = _hline(140)
    lab = reg.LAB["distortion"]
    a = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=-0.6))
    b = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=-0.6, kind=0.0))
    assert np.array_equal(a, b)


@pytest.mark.parametrize("w,h", [(240, 160), (160, 240), (200, 200)])
@pytest.mark.parametrize("kind", [1, 3])
@pytest.mark.parametrize("amount", [0.2, 0.6, 1.0])
def test_wide_kinds_fill_the_frame(w, h, kind, amount):
    lab = reg.LAB["distortion"]
    asp = np.array([w, h]) / max(w, h)
    q, cov = lab.wide_source(_border(), kind, lab.field_angle(amount), asp)
    assert (cov == 1.0).all()
    assert q.min() >= -1e-6 and q.max() <= 1.0 + 1e-6
    assert np.abs(q - 0.5).max() > 0.5 - 1e-5  # tight: some border point samples the scene edge


def test_fisheye_is_equisolid_and_keeps_the_corner():
    lab = reg.LAB["distortion"]
    asp = np.array([1.0, H / W])
    th = lab.field_angle(0.7)
    big_r = np.linalg.norm(0.5 * asp)
    fs = big_r / np.tan(th)
    p = np.stack([np.linspace(0.5, 1.0, 50), np.linspace(0.5, 1.0, 50)], -1)[1:]
    q, _ = lab.wide_source(p, 1, th, asp)
    rho = np.linalg.norm((p - 0.5) * asp, axis=-1) / big_r  # output radius, corner = 1
    theta = np.arctan(np.linalg.norm((q - 0.5) * asp, axis=-1) / fs)  # angle of the scene point
    np.testing.assert_allclose(np.sin(theta / 2) / np.sin(th / 2), rho, atol=1e-9)
    np.testing.assert_allclose(q[-1], [1.0, 1.0], atol=1e-9)


def test_circular_fisheye_is_black_outside_the_circle():
    lab = reg.LAB["distortion"]
    p, px = _grid()
    scene = np.ones((H, W, 3), np.float32)
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=0.6, kind=2.0))
    r = np.linalg.norm((p - 0.5) * [1.0, H / W], axis=-1) / (0.5 * H / W)
    assert np.all(out[r > 1.0 + 2.0 / (0.5 * H)] == 0.0)  # beyond the edge ramp of one scene pixel
    np.testing.assert_allclose(out[r < 0.98], 1.0, atol=1e-5)
    # the middle of the long edge (circle edge) samples the scene edge
    q, cov = lab.wide_source(np.array([[0.5, 0.0], [0.5, 1.0]]), 2, lab.field_angle(0.6), np.array([1.0, H / W]))
    assert (cov == 1.0).all()
    np.testing.assert_allclose(q, [[0.5, 0.0], [0.5, 1.0]], atol=1e-9)


@pytest.mark.parametrize("w,h", [(240, 160), (160, 240)])
def test_cylinder_keeps_verticals_and_bends_horizontals(w, h):
    lab = reg.LAB["distortion"]
    wide = w >= h
    p, px = _grid(w, h)
    # a line across the long axis (vertical for landscape) stays a straight line across
    s = np.zeros((h, w, 3), np.float32)
    if wide:
        s[:, 40] = 10.0
    else:
        s[40, :] = 10.0
    out = lab.scene_light(s, {"p": p, "px": px}, _u(s, amount=0.8, kind=3.0))
    prof = out[..., 1]
    if not wide:
        prof = prof.T
    cols = [float((prof[y] * np.arange(prof.shape[1])).sum() / prof[y].sum()) for y in range(5, prof.shape[0] - 5, 9)]
    assert np.ptp(cols) < 1e-6
    # a line along the long axis, off the centre, bends towards the centre at the ends
    s = np.zeros((h, w, 3), np.float32)
    if wide:
        s[h // 4, :] = 10.0
    else:
        s[:, w // 4] = 10.0
    out = lab.scene_light(s, {"p": p, "px": px}, _u(s, amount=0.8, kind=3.0))
    prof = out[..., 1] if wide else out[..., 1].T
    n = prof.shape[1]

    def row(x):
        c = prof[:, x].astype(np.float64)
        return float((c * np.arange(len(c))).sum() / c.sum())
    mid, end = row(n // 2), row(n // 10)
    assert abs(mid - prof.shape[0] / 2) > abs(end - prof.shape[0] / 2) + 2.0  # the ends move towards the centre line


def test_cylinder_corner_samples_the_scene_edge():
    lab = reg.LAB["distortion"]
    asp = np.array([1.0, H / W])
    for amount in (0.3, 1.0):
        q, _ = lab.wide_source(np.array([[1.0, 1.0], [1.0, 0.5]]), 3, lab.field_angle(amount), asp)
        assert q[0, 1] == pytest.approx(1.0, abs=1e-6)  # corner: top/bottom edge of the scene
        assert 0.5 < q[1, 0] < 1.0  # middle of the short edge: inside the scene


def test_shift_corrects_a_tilted_camera():
    """Pinhole camera with focal length f (long side = 1), tilted up by a: a vertical edge of a building has a constant
    world X / Z. With s = tan a / f every vertical of the output samples such an edge."""
    lab = reg.LAB["distortion"]
    asp = np.array([1.0, H / W])
    f, a = 0.72, np.radians(20.0)
    p, _ = _grid()
    q = lab.shift_source(p, lab.shift_vector(np.tan(a) / f / lab.SHIFT_MAX, 0.0), asp)
    d = (q - 0.5) * asp  # y down: ray (x, −y, f)
    ratio = d[..., 0] / (f * np.cos(a) + d[..., 1] * np.sin(a))
    np.testing.assert_allclose(ratio, np.broadcast_to(ratio[:1], ratio.shape), atol=1e-7)
    assert lab.SHIFT_MAX == pytest.approx(np.tan(np.radians(30.0)) / 0.72, rel=5e-3)


@pytest.mark.parametrize("sv,sh", [(1.0, 0.0), (-1.0, 0.0), (0.0, 1.0), (0.4, -0.7), (1.0, 1.0)])
@pytest.mark.parametrize("w,h", [(240, 160), (160, 240), (200, 200)])
@pytest.mark.parametrize("o", [1, 3, 6, 8])
def test_shift_fills_the_frame(sv, sh, w, h, o):
    lab = reg.LAB["distortion"]
    asp = np.array([w, h]) / max(w, h)
    edge = np.linspace(0.0, 1.0, 101)
    p = np.stack(np.meshgrid(edge, edge), -1)
    q = lab.shift_source(p, lab.shift_vector(sv, sh, o), asp)
    assert q.min() > -1e-12 and q.max() < 1 + 1e-12
    corners = q[[0, 0, -1, -1], [0, -1, 0, -1]]
    assert np.abs(corners - np.round(corners)).max(axis=1).min() < 1e-12  # one corner samples a scene corner: no waste
    for k in (-0.25, 0.25):  # after the lens
        q = lab.shift_source(lab.source_position(p, k, asp), lab.shift_vector(sv, sh, o), asp)
        assert q.min() > -1e-9 and q.max() < 1 + 1e-9


@pytest.mark.parametrize("o,turn", [(1, 0), (3, 2), (6, -1), (8, 1)])
def test_shift_follows_the_orientation_of_the_photo(o, turn):
    """The same upright scene in any hold: the turned result is the same; vertical means vertical in the photo."""
    rng = np.random.default_rng(1)
    up = rng.random((60, 90, 3)).astype(np.float32)
    u = {"amount": -0.5, "shift_v": 0.7, "shift_h": -0.3}

    def run(scene, orientation):
        p, px = _grid(scene.shape[1], scene.shape[0])
        return reg.LAB["distortion"].scene_light(scene, {"p": p, "px": px}, _u(scene, orientation=orientation, **u))

    sensor = np.ascontiguousarray(np.rot90(up, -turn))  # np.rot90(sensor, turn) is the upright photo
    np.testing.assert_allclose(np.rot90(run(sensor, o), turn), run(up, 1), atol=2e-5)


def test_shift_acts_alone_and_widens_the_top():
    lab = reg.LAB["distortion"]
    p, px = _grid()
    scene = np.random.default_rng(2).random((H, W, 3)).astype(np.float32)
    ctx = {"p": p, "px": px}
    assert np.array_equal(lab.scene_light(scene, ctx, _u(scene, shift_v=0.0, shift_h=0.0)), scene)
    alone = lab.scene_light(scene, ctx, _u(scene, shift_v=0.5))
    assert not np.array_equal(alone, scene)
    # without amount the kind has no effect
    assert np.array_equal(lab.scene_light(scene, ctx, _u(scene, shift_v=0.5, kind=2.0)), alone)
    q = lab.shift_source(p, lab.shift_vector(0.5, 0.0), np.array([1.0, H / W]))
    assert np.ptp(q[0, :, 0]) < np.ptp(q[-1, :, 0])  # the top row shows a narrower part of the scene
