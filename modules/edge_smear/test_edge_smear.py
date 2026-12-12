"""Lab test of the vaseline edge (modules/edge_smear/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 96, 64


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _run(scene, **u):
    p, px = _grid()
    u = dict({"amount": 1.0, "clear": 0.3, "length_mm": 3.0, "angle": 0.0, "color": 0.0, "hue": 30.0,
              "width": W, "height": H, "scene": scene}, **u)
    return reg.LAB["edge_smear"].scene_light(scene.copy(), {"p": p, "px": px}, u)


def _dots():
    s = np.full((H, W, 3), 0.05)
    s[32, 48] = 5.0  # point at the centre
    s[32, 8] = 5.0  # point at the left edge (radial direction horizontal)
    return s


def test_off_is_identity():
    s = _dots()
    p, px = _grid()
    lab = reg.LAB["edge_smear"]
    u = {"amount": 0.0, "clear": 0.3, "length_mm": 1.0, "angle": 0.0, "color": 0.5, "hue": 30.0, "width": W,
         "height": H, "scene": s}
    assert lab.scene_light(s, {"p": p, "px": px}, u) is s
    assert np.array_equal(reg.apply_hook("scene.light", s, {"p": p, "px": px}, {"width": W, "height": H, "scene": s}), s)


def test_centre_clear_edge_smeared():
    s = _dots()
    out = _run(s)
    np.testing.assert_array_equal(out[26:39, 40:57], s[26:39, 40:57])  # clear centre unchanged
    assert out[32, 8, 1] < 0.6 * s[32, 8, 1]  # the edge point spreads
    assert out[32, 5, 1] > 0.06 and out[32, 11, 1] > 0.06  # along the radial line …
    assert out[29, 8, 1] < 0.051 and out[35, 8, 1] < 0.051  # … not across it
    np.testing.assert_allclose(out[..., 1].sum(), s[..., 1].sum(), rtol=0.03)  # the light is moved, not made


def test_angle_turns_streaks_around_the_centre():
    out = _run(_dots(), angle=90.0)
    assert out[29, 8, 1] > 0.06 and out[35, 8, 1] > 0.06  # across the radial line
    assert out[32, 5, 1] < 0.051


def test_length_and_amount():
    s = _dots()
    short = _run(s, length_mm=0.5)
    assert short[32, 8, 1] > _run(s)[32, 8, 1]
    half = _run(s, amount=0.5)
    np.testing.assert_allclose(half[32, 8], 0.5 * (s[32, 8] + _run(s)[32, 8]), rtol=1e-9)


def test_tinted_edge():
    s = np.full((H, W, 3), 0.3)
    from nlglab.scene_sample import XYZ_TO_SRGB
    rgb = _run(s, color=1.0, hue=0.0) @ XYZ_TO_SRGB.T
    base = s[0, 0] @ XYZ_TO_SRGB.T
    assert rgb[2, 2, 0] > 0.95 * base[0] and rgb[2, 2, 1] < 0.5 * base[1]  # red glass at the edge
    np.testing.assert_allclose(rgb[32, 48], base, rtol=1e-9)  # clear centre
