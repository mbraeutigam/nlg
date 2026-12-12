"""Lab test of the mordançage (modules/mordancage/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H, UPP = 180, 120, 200.0  # 36 mm × 24 mm frame, 200 µm per pixel
LUMA = np.array([0.2126, 0.7152, 0.0722])


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _run(scene, **u):
    """Scene → scene.light → print.color with the scene itself as the print."""
    p, px = _grid()
    u = dict({"amount": 1.0, "lift": 0.5, "shift_mm": 1.0, "veil_mm": 2.0, "um_per_px": UPP, "width": W, "height": H,
              "scene": scene, "state": {}, "frame": 0}, **u)
    lab = reg.LAB["mordancage"]
    assert lab.scene_light(scene, {"p": p, "px": px}, u) is scene
    return lab.print_color(scene.reshape(-1, 3), {"px": px.reshape(-1, 2)}, u).reshape(H, W, 3)


def _half():
    s = np.full((H, W, 3), 0.7)
    s[:, : W // 2] = 0.015  # dark left half, light right half
    return s


def test_off_is_identity():
    c = np.full((4, 3), 0.3)
    u = {"amount": 0.0, "lift": 0.5, "shift_mm": 1.0, "veil_mm": 2.0, "um_per_px": UPP, "width": 2, "height": 2}
    assert reg.LAB["mordancage"].print_color(c, {"px": np.zeros((4, 2))}, u) is c
    assert np.array_equal(reg.apply_hook("print.color", c, {"px": np.zeros((4, 2))}, {}), c)


def test_veils_leave_light_tears_and_darken_the_light_side():
    y = _run(_half()) @ LUMA
    e = W // 2
    assert y[:, e - 6 : e].max() > 0.5 and y[:, e : e + 6].min() < 0.1  # tears in the dark, veils over the light
    flat = _run(_half(), shift_mm=0.0) @ LUMA
    assert flat[:, :e].max() < 0.05 and flat[:, e:].min() > 0.5  # without drift nothing tears
    np.testing.assert_allclose(y[:, e + 20 :], flat[:, e + 20 :], rtol=1e-9)  # light areas hold no veil
    assert np.ptp(np.argmax(y > 0.4, axis=1)) > 3  # ragged, not a straight line


def test_lift_reaches_into_the_midtones():
    s = np.full((H, W, 3), 0.7)
    s[:, : W // 2] = 0.15  # midtone, density 0.8
    tear = lambda lift: np.mean((_run(s, lift=lift) @ LUMA)[:, W // 2 - 6 : W // 2])
    assert tear(1.0) > 1.2 * tear(0.0)


def test_veil_size_warm_black_and_amount():
    s = _half()
    assert not np.allclose(_run(s, veil_mm=2.0), _run(s, veil_mm=5.0))
    dark = _run(s)[60, 10]
    assert dark[0] > dark[1] > dark[2]  # warm black
    np.testing.assert_allclose(_run(s, amount=0.5), 0.5 * (s + _run(s)), rtol=1e-9)
