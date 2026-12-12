"""Lab test of the instant image transfer (modules/image_transfer/lab.py, via the registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg
from nlglab.scene_sample import SRGB_TO_XYZ

W, H, UPP = 180, 120, 200.0  # 36 mm × 24 mm frame, 200 µm per pixel


def _run(rgb, **u):
    """rgb (H, W, 3) as scene (in XYZ) and as output."""
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    scene = rgb @ SRGB_TO_XYZ.T
    u = dict({"amount": 1.0, "bleed": 0.0, "dropout": 0.0, "um_per_px": UPP, "width": W, "height": H, "scene": scene,
              "state": {}, "frame": 0}, **u)
    lab = reg.LAB["image_transfer"]
    assert lab.scene_light(scene, {"p": px / [W, H], "px": px}, u) is scene
    return lab.aging_color(rgb.reshape(-1, 3), {"px": px.reshape(-1, 2)}, u).reshape(H, W, 3)


def _edge():
    s = np.full((H, W, 3), 0.6)
    s[:, : W // 2] = [0.5, 0.05, 0.05]  # red half, light grey half
    return s


def test_off_is_identity():
    c = np.full((4, 3), 0.3)
    u = {"amount": 0.0, "bleed": 0.5, "dropout": 0.4, "um_per_px": UPP, "width": 2, "height": 2}
    assert reg.LAB["image_transfer"].aging_color(c, {"px": np.zeros((4, 2))}, u) is c
    assert np.array_equal(reg.apply_hook("aging.color", c, {"px": np.zeros((4, 2))}, {}), c)


def test_lower_density_and_weak_yellow():
    lab = reg.LAB["image_transfer"]
    black = _run(np.full((H, W, 3), 0.005)).reshape(-1, 3).mean(axis=0)
    assert np.all(black > 0.01)  # blacks stay open
    assert black[2] / lab.PAPER[2] > black[1] / lab.PAPER[1]  # less yellow dye: cool shadows
    white = _run(np.ones((H, W, 3)))
    np.testing.assert_allclose(white, np.broadcast_to(lab.PAPER, white.shape), rtol=1e-6)


def test_colours_bleed_over_the_edge():
    sharp, soft = _run(_edge()), _run(_edge(), bleed=1.0)
    e = W // 2
    assert soft[60, e, 1] < 0.9 * sharp[60, e, 1]  # red dye runs into the light half
    assert soft[60, e - 1, 1] > 1.1 * sharp[60, e - 1, 1]
    np.testing.assert_allclose(soft[:, e + 10 :], sharp[:, e + 10 :], rtol=1e-6)


def test_dropout_leaves_bare_paper():
    lab = reg.LAB["image_transfer"]
    c = np.full((H, W, 3), 0.1)
    bare = lambda d: np.mean(_run(c, dropout=d)[..., 1] > 0.95 * lab.PAPER[1])
    assert bare(0.0) == 0.0 and 0.005 < bare(0.4) < 0.2 and 0.4 < bare(1.0) < 0.95


def test_amount_mixes():
    s = _edge()
    np.testing.assert_allclose(_run(s, amount=0.5, dropout=0.5), 0.5 * (s + _run(s, dropout=0.5)), rtol=1e-9)
