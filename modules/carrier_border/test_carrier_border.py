"""Lab test of the filed negative carrier (modules/carrier_border/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H, UPP = 360, 240, 100.0  # 36 mm × 24 mm frame, 100 µm per pixel


def _px():
    yy, xx = np.mgrid[0:H, 0:W]
    return np.stack([xx.ravel() + 0.5, yy.ravel() + 0.5], axis=-1)


def _run(c=None, **u):
    c = np.full((W * H, 3), 0.3) if c is None else c
    u = dict({"amount": 1.0, "width_mm": 1.2, "rough": 0.5, "um_per_px": UPP, "width": W, "height": H}, **u)
    return reg.LAB["carrier_border"].aging_color(c, {"px": _px()}, u).reshape(H, W, 3)


def test_off_is_identity():
    c = np.full((4, 3), 0.3)
    lab = reg.LAB["carrier_border"]
    u = {"amount": 0.0, "width_mm": 1.2, "rough": 0.5, "um_per_px": UPP, "width": 2, "height": 2}
    assert lab.aging_color(c, {"px": np.zeros((4, 2))}, u) is c
    assert np.array_equal(reg.apply_hook("aging.color", c, {"px": np.zeros((4, 2))}, {}), c)


def test_paper_black_border_and_image():
    o = _run(rough=0.0)[H // 2, :, 1]
    # straight edges: paper up to 0.35 W = 4.2 px, black up to W = 12 px, then the image
    np.testing.assert_allclose(o[:3], 0.88, atol=1e-9)
    np.testing.assert_allclose(o[6:11], 0.0126, atol=1e-9)
    np.testing.assert_allclose(o[13:W - 13], 0.3, atol=1e-9)
    np.testing.assert_allclose(o[-3:], 0.88, atol=1e-9)


def test_rough_edge_is_irregular_and_inner_edge_straight():
    o = _run(rough=1.0, width_mm=2.0)[..., 1]
    inner = o[:, 21:W - 21][30:H - 30]
    np.testing.assert_allclose(inner, 0.3, atol=1e-9)  # the film gate is straight
    filed = (o[30:H - 30, :20] > 0.5).sum(axis=1)  # paper pixels per row on the left: varies along the edge
    assert filed.max() - filed.min() >= 4


def test_crop_and_amount():
    o = _run(frame_w=0.8, rough=0.0)[H // 2, :, 1]
    np.testing.assert_allclose(o[36 + 6:36 + 11], 0.0126, atol=1e-9)  # border at the edge of the crop
    half = _run(amount=0.5, rough=0.0)[H // 2, 8, 1]
    np.testing.assert_allclose(half, 0.5 * (0.3 + 0.0126), atol=1e-9)
