"""Lab test of the atmospheric haze (modules/haze/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 40, 100


def _grid(w=W, h=H):
    yy, xx = np.mgrid[0:h, 0:w]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [w, h], px


def _u(**over):
    u = {"density": 0.0, "horizon": 0.45, "blue": 1.5, "airlight": 1.5, "width": W, "height": H}
    u.update(over)
    return u


def _grey(y=0.18, w=W, h=H):
    lab = reg.LAB["haze"]
    return np.full((h, w, 3), y, np.float32) @ lab.SRGB_TO_XYZ.T.astype(np.float32)


def _green(out):
    return (out @ reg.LAB["haze"].XYZ_TO_SRGB.T)[..., 1]


def test_off_is_identity():
    p, px = _grid()
    scene = _grey()
    out = reg.LAB["haze"].scene_light(scene, {"p": p, "px": px}, _u())
    assert np.array_equal(out, scene)
    s = {"width": W, "height": H, "scene": scene}
    assert np.array_equal(reg.apply_hook("scene.light", scene, {"p": p, "px": px}, s), scene)


def test_haze_band_is_densest_at_the_horizon_without_an_edge():
    lab = reg.LAB["haze"]
    p, px = _grid()
    scene = np.zeros((H, W, 3), np.float32)  # black scene: only airlight · (1 − T) remains
    g = _green(lab.scene_light(scene, {"p": p, "px": px}, _u(density=0.1, horizon=0.4, blue=0.0)))[:, W // 2]
    top = int(np.argmax(g))
    assert abs((top + 0.5) / H - 0.4) < 0.011  # largest distance at the horizon
    assert np.all(np.diff(g[top:]) < 0) and np.all(np.diff(g[:top + 1]) > 0)  # falls off towards both edges
    assert np.max(np.abs(np.diff(g))) < 0.05 * g.max()  # soft band: no jump between neighbouring rows
    a = lab.airlight(1.5)[1]
    y = (np.arange(H) + 0.5) / H
    d = lab.distance(y, 0.4)
    np.testing.assert_allclose(g, a * (1.0 - np.exp(-0.1 * d)), rtol=1e-4)
    # distance: 1 at the bottom edge (within the band width), (1 − y_h) / SOFT at the horizon, smaller above it
    assert abs(lab.distance(np.array([1.0]), 0.4)[0] - 0.6 / np.hypot(0.6, lab.SOFT)) < 1e-12
    assert lab.distance(np.array([0.4]), 0.4)[0] == 0.6 / lab.SOFT
    assert lab.distance(np.array([0.0]), 0.4)[0] > lab.distance(np.array([1.0]), 0.4)[0]  # UP_FALLOFF < 1


def test_transmission_of_the_scene_light():
    lab = reg.LAB["haze"]
    p, px = _grid()
    u = _u(density=0.05, horizon=0.3, blue=0.0)
    lit = lab.scene_light(_grey(1.0), {"p": p, "px": px}, u) @ lab.XYZ_TO_SRGB.T
    dark = lab.scene_light(_grey(0.0), {"p": p, "px": px}, u) @ lab.XYZ_TO_SRGB.T
    # L = L0 · T + A · (1 − T): the difference of two scenes is L0 · T
    t = (lit - dark)[..., 1]
    d = lab.distance((np.arange(H) + 0.5) / H, 0.3)
    np.testing.assert_allclose(t[:, 0], np.exp(-0.05 * d), rtol=1e-3, atol=1e-4)


def test_distance_turns_blue():
    lab = reg.LAB["haze"]
    p, px = _grid()
    scene = np.zeros((H, W, 3), np.float32)
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(density=0.05, horizon=0.0, blue=4.0)) @ lab.XYZ_TO_SRGB.T
    a = lab.airlight(1.5)
    rel = out[H - 1, W // 2] / a  # near: blue scatters more than red (Rayleigh λ^−4)
    assert rel[2] > 1.5 * rel[0]
    grey = lab.scene_light(scene, {"p": p, "px": px}, _u(density=0.05, horizon=0.0, blue=0.0)) @ lab.XYZ_TO_SRGB.T
    rel0 = grey[H - 1, W // 2] / a  # k = 0: the same transmission in all channels
    np.testing.assert_allclose(rel0, rel0[1], rtol=1e-4)  # 4-decimal matrices and float32


def test_airlight_brightness_in_ev_and_color_of_the_scene_light():
    lab = reg.LAB["haze"]
    p, px = _grid()
    scene = np.zeros((H, W, 3), np.float32)
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(density=0.5, horizon=0.5, airlight=1.0, blue=0.0))
    # at the horizon T = exp(−0.5 · 5): the light approaches the airlight, Y = 0.18 · 2^1
    row = H // 2
    t = np.exp(-0.5 * lab.distance(np.array([(row + 0.5) / H]), 0.5)[0])
    np.testing.assert_allclose(out[row, :, 1], 0.36 * (1.0 - t), rtol=1e-3)
    # the airlight has the chromaticity of the scene light (default D65 = neutral in linear sRGB)
    np.testing.assert_allclose(lab.airlight(0.0), 0.18, rtol=2e-3)
    warm = np.array([1.0568, 1.0, 0.4447])  # about 3200 K
    u = _u(density=0.5, horizon=0.5, airlight=1.0, blue=0.0, scene_white=tuple(warm))
    xyz = lab.scene_light(scene, {"p": p, "px": px}, u)[row, W // 2]
    np.testing.assert_allclose(xyz / xyz[1], warm, rtol=1e-3)
    # the viewfinder gets the camera image already white-balanced: D65 there
    xyz = lab.scene_light(scene, {"p": p, "px": px}, dict(u, viewfinder=True))[row, W // 2]
    np.testing.assert_allclose(xyz / xyz[1], lab.D65_WHITE, rtol=1e-3)


def test_up_direction_follows_the_exif_orientation():
    """The film pass runs on the unrotated image: with orientation 6 (turned 90° clockwise for display) the top of the
    photo is at the left of the image, with 8 at the right, with 3 at the bottom. The haze band follows the horizon of
    the upright photo."""
    lab = reg.LAB["haze"]
    w, h = 80, 60
    p, px = _grid(w, h)
    scene = np.zeros((h, w, 3), np.float32)
    base = dict(_u(density=0.2, horizon=0.3, blue=0.0), width=w, height=h)
    up = _green(lab.scene_light(scene, {"p": p, "px": px}, base))
    for o, upright in ((3, lambda a: a[::-1, ::-1]), (6, lambda a: np.rot90(a, -1)), (8, lambda a: np.rot90(a, 1))):
        g = upright(_green(lab.scene_light(scene, {"p": p, "px": px}, dict(base, orientation=o))))
        col = g[:, g.shape[1] // 2]  # along the upright vertical
        top = (int(np.argmax(col)) + 0.5) / g.shape[0]
        assert abs(top - 0.3) < 1.0 / g.shape[0] + 1e-9, (o, top)
        assert np.allclose(g, g[:, :1], atol=1e-6), o  # constant along the upright horizontal
    assert np.allclose(up, up[:, :1], atol=1e-6)
    # the crop: frame_w applies to the upright vertical of orientation 6 (the long side of the sensor image)
    cx, cy, c = lab.up_axis(6, 0.5, 1.0)
    assert (cx, cy) == (2.0, 0.0) and c == 0.5 - 1.0


def test_depth_map_replaces_the_horizon():
    """With a depth map the distance comes from the depth (1 / max(z, DEPTH_MIN)), not from the horizon: a near object
    in the middle of the frame stays clear, the sky (depth 0) gets the most haze; the horizon no longer matters."""
    lab = reg.LAB["haze"]
    p, px = _grid()
    depth = np.zeros((H, W), np.float32)  # sky everywhere …
    depth[40:60, 10:30] = 1.0  # … except a near object at the horizon height
    scene = _grey(0.05)
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(density=0.2, depth=depth))
    g = _green(out)
    near, sky = g[50, 20], g[5, 20]
    assert near < sky  # the airlight is brighter than the scene: more haze = brighter
    t_near = np.exp(-lab.extinction(0.2, 1.5)[1] * 1.0)
    a = lab.airlight(1.5)[1]
    assert abs(near - (0.05 * t_near + a * (1 - t_near))) < 2e-3
    other = lab.scene_light(scene, {"p": p, "px": px}, _u(density=0.2, depth=depth, horizon=0.9))
    assert np.allclose(other, out)


def test_without_depth_map_the_horizon_applies():
    """No depth map (None) is the horizon model; the scene_depth helper returns −1 there."""
    from nlglab import scene_depth
    lab = reg.LAB["haze"]
    p, px = _grid()
    scene = _grey(0.05)
    a = lab.scene_light(scene, {"p": p, "px": px}, _u(density=0.2))
    b = lab.scene_light(scene, {"p": p, "px": px}, _u(density=0.2, depth=None))
    assert np.array_equal(a, b)
    assert np.all(scene_depth.sample(None, p) == scene_depth.NO_DEPTH)
