"""Lab test of the lens ghosts (modules/lens_ghosts/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 160, 100
DARK = 0.01


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _u(scene, **over):
    u = {"amount": 0.0, "coating": 0.0, "blur": 0.5, "width": W, "height": H, "scene": scene}
    u.update(over)
    return u


def _lamp_scene(y=1000.0, x0=120, y0=30, size=4):
    # dark scene with one bright lamp off the image center
    s = np.full((H, W, 3), DARK, np.float32)
    s[y0 : y0 + size, x0 : x0 + size] = y
    return s


def test_off_is_identity():
    p, px = _grid()
    scene = _lamp_scene()
    out = reg.LAB["lens_ghosts"].scene_light(scene, {"p": p, "px": px}, _u(scene))
    assert np.array_equal(out, scene)
    s = {"width": W, "height": H, "scene": scene}
    assert np.array_equal(reg.apply_hook("scene.light", scene, {"p": p, "px": px}, s), scene)


def test_ghosts_lie_mirrored_about_the_center():
    lab = reg.LAB["lens_ghosts"]
    p, px = _grid()
    scene = _lamp_scene()
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=1.0, coating=1.0, blur=0.0))
    tint = lab.tints(1.0, 1.0)
    src = (np.array([122.0, 32.0]) / [W, H])  # center of the lamp in uv
    for k, m in enumerate(lab.M):
        g = 0.5 + m * (src - 0.5)  # ghost k: c + m (s − c)
        x, y = int(g[0] * W), int(g[1] * H)
        add = (out[y, x] - scene[y, x]) @ lab.XYZ_TO_SRGB.T
        # 5 % of the lamp per ghost with bare glass (ghosts 3 and 4 are smaller than one pixel of the lamp: at least part)
        assert add.max() > 0.3 * tint[k].max() * 1000.0, (k, add)
    # far from every ghost only the weak veil of the dark background is added (as without the lamp)
    dark = np.full_like(scene, DARK)
    veil = lab.scene_light(dark, {"p": p, "px": px}, _u(dark, amount=1.0, coating=1.0, blur=0.0))
    np.testing.assert_allclose(out[95, 5], veil[95, 5], rtol=1e-6)


def test_ghost_light_is_linear_in_the_scene_light():
    lab = reg.LAB["lens_ghosts"]
    p, px = _grid()
    # no threshold: twice the scene light gives twice the ghost light, also from the dark background
    a = _lamp_scene(1000.0)
    b = 2.0 * a
    da = lab.scene_light(a, {"p": p, "px": px}, _u(a, amount=1.0)) - a
    db = lab.scene_light(b, {"p": p, "px": px}, _u(b, amount=1.0)) - b
    assert da.max() > 1e-2
    np.testing.assert_allclose(db, 2.0 * da, rtol=1e-4, atol=1e-6)


def test_coating_tints_and_weakens_the_ghosts():
    lab = reg.LAB["lens_ghosts"]
    coated, bare = lab.tints(1.0, 0.0), lab.tints(1.0, 1.0)
    # bare glass: 5 % of the light per ghost, neutral
    np.testing.assert_allclose(bare, 0.05, rtol=1e-6)
    # modern coating: far weaker (at most a tenth) and tinted
    assert coated.max() < 0.1 * bare.min()
    g0, g1 = coated[0], coated[1]
    assert g0[1] < 0.5 * min(g0[0], g0[2])  # ghost 1 magenta (green reflected least)
    assert g1[1] > max(g1[0], g1[2])  # ghost 2 green


def test_uniform_field_gets_the_sum_of_the_ghosts():
    # veiling glare: inside the area that all ghosts cover, a uniform field gains Σ tint_k (disk taps average)
    lab = reg.LAB["lens_ghosts"]
    p, px = _grid()
    rgb = np.array([1.0, 1.0, 1.0])
    scene = np.broadcast_to(rgb @ lab.SRGB_TO_XYZ.T, (H, W, 3)).astype(np.float32).copy()
    out = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=1.0, coating=0.5, blur=0.0))
    add = (out[H // 2, W // 2] - scene[H // 2, W // 2]) @ lab.XYZ_TO_SRGB.T
    np.testing.assert_allclose(add, lab.tints(1.0, 0.5).sum(axis=0), rtol=1e-3)
