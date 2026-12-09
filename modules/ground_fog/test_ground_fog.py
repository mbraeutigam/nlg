"""Lab test of the ground fog (modules/ground_fog/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 40, 100


def _grid(w=W, h=H):
    yy, xx = np.mgrid[0:h, 0:w]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [w, h], px


def _u(**over):
    u = {"density": 0.0, "thickness": 0.5, "horizon": 0.45, "brightness": 2.0, "width": W, "height": H}
    u.update(over)
    return u


def _fog(out, ev=2.0):
    """Share of airlight 1 − T from the Y of an output over a black scene."""
    return out[..., 1] / reg.LAB["ground_fog"].airlight(ev)[1]


def test_off_is_identity():
    p, px = _grid()
    scene = np.full((H, W, 3), 0.18, np.float32)
    out = reg.LAB["ground_fog"].scene_light(scene, {"p": p, "px": px}, _u())
    assert np.array_equal(out, scene)
    s = {"width": W, "height": H, "scene": scene}
    assert np.array_equal(reg.apply_hook("scene.light", scene, {"p": p, "px": px}, s), scene)


def test_optical_depth_is_the_integral_through_the_height_fog():
    lab = reg.LAB["ground_fog"]
    yh, thickness, beta = 0.4, 0.5, 0.7
    hc = lab.camera_height(yh)
    for y, d in ((0.1, 8.0), (0.38, 3.0), (0.4, 5.0), (0.45, 2.0), (0.4 + 1e-5, 4.0), (0.9, 1.1), (0.7, 6.0)):
        a = yh - y
        end = min(d, hc / -a) if a < 0 else d  # the ray ends on the ground at the latest
        s = np.linspace(0.0, end, 200001)
        rho = beta * np.exp(-np.maximum(hc + a * s, 0.0) / (thickness * hc))
        ref = np.sum((rho[1:] + rho[:-1]) * 0.5 * np.diff(s))
        got = lab.optical_depth(np.array([y]), np.array([d]), yh, thickness, beta)[0]
        np.testing.assert_allclose(got, ref, rtol=1e-6)


def test_white_layer_on_the_ground_with_a_soft_top():
    lab = reg.LAB["ground_fog"]
    p, px = _grid()
    black = np.zeros((H, W, 3), np.float32)
    g = _fog(lab.scene_light(black, {"p": p, "px": px}, _u(density=0.6)))[:, W // 2]
    peak = int(np.argmax(g))
    assert 0.45 < (peak + 0.5) / H < 0.6  # densest on the distant ground just below the horizon
    assert g[peak] > 0.4  # a dense layer
    assert np.all(np.diff(g[:peak + 1]) > 0) and np.all(np.diff(g[peak:]) < 0)  # falls off towards both edges
    assert np.max(np.abs(np.diff(g))) < 0.1 * g.max()  # soft: no jump between neighbouring rows
    assert g[2] < 0.15 * g[peak]  # the sky well above the layer stays almost clear
    assert g[-1] < 0.6 * g[peak]  # the near ground at the bottom edge sees little fog
    # unlike the haze the fog is white: the same transmission in all channels
    out = lab.scene_light(np.full((H, W, 3), 0.3, np.float32), {"p": p, "px": px}, _u(density=0.6, brightness=-3.0))
    t = (out - lab.airlight(-3.0)) / (0.3 - lab.airlight(-3.0))
    np.testing.assert_allclose(t[..., 0], t[..., 2], atol=1e-5)


def test_haze_falls_off_slower_above_the_horizon():
    p, px = _grid()
    black = np.zeros((H, W, 3), np.float32)
    fog = _fog(reg.LAB["ground_fog"].scene_light(black, {"p": p, "px": px}, _u(density=0.6)))[:, W // 2]
    u = {"density": 0.1, "horizon": 0.45, "blue": 0.0, "airlight": 2.0}
    hz = reg.LAB["haze"].scene_light(black, {"p": p, "px": px}, u)[..., 1][:, W // 2]
    assert fog[10] / fog.max() < 0.5 * hz[10] / hz.max()


def test_thicker_layer_reaches_higher():
    lab = reg.LAB["ground_fog"]
    p, px = _grid()
    black = np.zeros((H, W, 3), np.float32)
    top = [_fog(lab.scene_light(black, {"p": p, "px": px}, _u(density=0.5, thickness=h)))[10, W // 2]
           for h in (0.2, 0.5, 1.0, 2.0)]
    assert np.all(np.diff(top) > 0)


def test_objects_in_the_fog_fade_at_their_bottom():
    lab = reg.LAB["ground_fog"]
    p, px = _grid()
    black = np.zeros((H, W, 3), np.float32)
    depth = np.zeros((H, W), np.float32)  # sky
    depth[20:60, :] = 0.2  # an object at distance 5 from 0.2 to 0.6 of the height, standing on the ground near y_h
    g = _fog(lab.scene_light(black, {"p": p, "px": px}, _u(density=0.6, horizon=0.6, depth=depth)))[20:60, W // 2]
    assert np.all(np.diff(g) > 0)  # more fog towards the bottom of the object
    assert g[-1] > 3.0 * g[0]
    # a near object (distance 1.25) at the same rows sees much less fog at its bottom (above the layer both stay clear)
    depth[20:60, :] = 0.8
    near = _fog(lab.scene_light(black, {"p": p, "px": px}, _u(density=0.6, horizon=0.6, depth=depth)))[20:60, W // 2]
    assert near[-1] < 0.4 * g[-1] and np.all(near <= g)


def test_depth_of_the_flat_ground_matches_the_fallback():
    lab = reg.LAB["ground_fog"]
    p, px = _grid()
    black = np.zeros((H, W, 3), np.float32)
    yh = 0.45
    d = lab.distance(p[..., 1], yh)
    rows = p[:, 0, 1] > yh  # the ground; above it the fallback is a backdrop and the depth map the sky
    out = lab.scene_light(black, {"p": p, "px": px}, _u(density=0.6, horizon=yh, depth=(1.0 / d).astype(np.float32)))
    ref = lab.scene_light(black, {"p": p, "px": px}, _u(density=0.6, horizon=yh))
    np.testing.assert_allclose(out[rows], ref[rows], rtol=2e-3)


def test_follows_the_upright_photo():
    lab = reg.LAB["ground_fog"]
    n = 60
    p, px = _grid(n, n)
    black = np.zeros((n, n, 3), np.float32)
    up = _fog(lab.scene_light(black, {"p": p, "px": px}, _u(density=0.6, horizon=0.3)))
    # orientation 6: the top of the photo is at the left of the image, so the rows of the upright photo are the columns
    side = _fog(lab.scene_light(black, {"p": p, "px": px}, _u(density=0.6, horizon=0.3, orientation=6)))
    np.testing.assert_allclose(side, up.T, rtol=1e-9, atol=1e-12)
    # orientation 3: upside down
    flip = _fog(lab.scene_light(black, {"p": p, "px": px}, _u(density=0.6, horizon=0.3, orientation=3)))
    np.testing.assert_allclose(flip, up[::-1], rtol=1e-9, atol=1e-12)


def test_airlight_has_the_color_of_the_scene_light():
    lab = reg.LAB["ground_fog"]
    p, px = _grid()
    white = np.array([1.1, 1.0, 0.4])  # warm scene light
    a = lab.airlight(2.0, white)
    np.testing.assert_allclose(a, 0.72 * white, rtol=1e-12)
    # a scene of the color of the airlight stays unchanged; the viewfinder uses D65
    scene = np.broadcast_to(a, (H, W, 3)).astype(np.float32)
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(density=1.0, scene_white=white))
    np.testing.assert_allclose(out, scene, rtol=1e-5)
    vf = lab.scene_light(scene, {"p": p, "px": px}, _u(density=1.0, scene_white=white, viewfinder=True))
    assert not np.allclose(vf, scene, rtol=1e-3)
