"""Lab test of the opalotype (modules/opalotype/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 64, 96
LUMA = np.array([0.2126, 0.7152, 0.0722])


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _u(**over):
    u = {"amount": 1.0, "soft": 0.5, "spread_mm": 1.5, "width": W, "height": H, "state": {}, "frame": 1}
    u.update(over)
    return u


def _print(scene_y, **over):
    """scene.light on a grey scene with luminance scene_y (H, W), then print.color on the same luminance as output."""
    lab = reg.LAB["opalotype"]
    p, px = _grid()
    scene = np.repeat(scene_y[..., None], 3, axis=2)
    u = _u(scene=scene, **over)
    assert lab.scene_light(scene, {"p": p, "px": px}, u) is scene  # the light stays unchanged
    return lab.print_color(scene.reshape(-1, 3), {"px": px.reshape(-1, 2)}, u).reshape(H, W, 3)


def _square():
    s = np.full((H, W), 0.03)
    s[16:48, 32:64] = 0.8  # bright square on a dark ground
    return s


def test_off_is_identity():
    c = np.full((H * W, 3), 0.3, np.float32)
    _, px = _grid()
    assert reg.LAB["opalotype"].print_color(c, {"px": px.reshape(-1, 2)}, _u(amount=0.0)) is c
    assert np.array_equal(reg.apply_hook("print.color", c, {"px": px.reshape(-1, 2)}, {}), c)


def test_even_areas_keep_the_tone_on_creamy_glass():
    lab = reg.LAB["opalotype"]
    for y in (0.01, 0.18, 0.6, 1.0):
        out = _print(np.full((H, W), y))
        np.testing.assert_allclose(out[30, 40], lab.GLASS * y ** lab.TONE, rtol=1e-9)  # t · t = Y without edges
    white = _print(np.full((H, W), 1.0))[0, 0]
    assert white[0] > white[1] > white[2] and white[0] - white[2] > 0.05  # creamy white of the opal glass
    black = _print(np.full((H, W), 0.0))[0, 0]
    assert black @ LUMA > 0.005  # Dmax limited (density 1 per pass)


def test_sideways_spread_softens_edges():
    sharp = _print(_square(), soft=0.0)
    soft = _print(_square())
    np.testing.assert_allclose(sharp[30, 10], soft[30, 10], rtol=1e-9)  # far from the edge: unchanged
    assert soft[30, 30, 1] > 1.3 * sharp[30, 30, 1]  # the dark ground next to the square gains light
    assert soft[30, 33, 1] < 0.95 * sharp[30, 33, 1]  # the square loses light at its edge
    wide = _print(_square(), spread_mm=0.5)
    assert wide[30, 28, 1] < soft[30, 28, 1]  # a smaller spread reaches less far from the edge
    more = _print(_square(), soft=1.0)
    assert more[30, 30, 1] > soft[30, 30, 1]


def test_monochrome_and_amount():
    lab = reg.LAB["opalotype"]
    c = np.array([[0.4, 0.3, 0.2], [0.1, 0.5, 0.9]])
    u = {"amount": 1.0, "soft": 0.5}
    g = np.repeat((c @ LUMA)[:, None], 3, axis=1)
    np.testing.assert_allclose(lab.print_color(c, {}, u), lab.print_color(g, {}, u), rtol=1e-12)
    half = lab.print_color(c, {}, {"amount": 0.5, "soft": 0.5})
    np.testing.assert_allclose(half, 0.5 * (c + lab.print_color(c, {}, u)), rtol=1e-12)
