"""Lab test of the wet-plate collodion (modules/collodion/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 120, 80


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _u(**over):
    u = {"amount": 0.0, "ortho": 0.0, "edge": 0.0, "frame_w": 1.0, "frame_h": 1.0, "width": W, "height": H}
    u.update(over)
    return u


def _xyz(rgb):
    lab = reg.LAB["collodion"]
    return np.asarray(rgb, np.float64) @ lab.SRGB_TO_XYZ.T


def test_off_is_identity():
    p, px = _grid()
    xyz = np.full((H, W, 3), 0.3, np.float32)
    assert reg.LAB["collodion"].exposure_light(xyz, {"p": p, "px": px}, _u(edge=1.0)) is xyz
    s = {"width": W, "height": H}
    assert np.array_equal(reg.apply_hook("exposure.light", xyz, {"p": p, "px": px}, s), xyz)


def test_red_dark_blue_bright_output_neutral():
    lab = reg.LAB["collodion"]
    p = np.full((3, 2), 0.5)
    ctx = {"p": p, "px": p * [W, H]}
    # red, blue and gray light of the same luminance Y = 0.2
    rgb = np.array([[0.2 / 0.2126, 0.0, 0.0], [0.0, 0.0, 0.2 / 0.0722], [0.2, 0.2, 0.2]])
    out = lab.exposure_light(_xyz(rgb), ctx, _u(amount=1.0))
    y = out[:, 1]
    assert y[0] < 0.01 * y[2]  # red: almost no exposure
    assert y[1] > 5.0 * y[2]  # blue: far more than gray
    np.testing.assert_allclose(y[2], 0.2, rtol=1e-3)  # neutral gray stays
    # output is neutral light (D65 white): chromaticity equal for all three
    np.testing.assert_allclose(out / out[:, 1:2], np.tile(lab.WHITE, (3, 1)), rtol=1e-9)


def test_ortho_sees_green():
    lab = reg.LAB["collodion"]
    p = np.full((1, 2), 0.5)
    ctx = {"p": p, "px": p * [W, H]}
    green = _xyz([[0.0, 0.2 / 0.7152, 0.0]])
    blue_only = lab.exposure_light(green, ctx, _u(amount=1.0, ortho=0.0))[0, 1]
    ortho = lab.exposure_light(green, ctx, _u(amount=1.0, ortho=1.0))[0, 1]
    assert ortho > 3.0 * blue_only
    for o in (0.0, 0.5, 1.0):
        np.testing.assert_allclose(lab.weights(o).sum(), 1.0)


def test_plate_edge_dark_and_wavy():
    lab = reg.LAB["collodion"]
    p, px = _grid()
    xyz = np.broadcast_to(_xyz([0.5, 0.5, 0.5]), (H, W, 3)).copy()
    out = lab.exposure_light(xyz, {"p": p, "px": px}, _u(amount=1.0, edge=1.0))
    np.testing.assert_allclose(out[H // 2, W // 2], xyz[H // 2, W // 2], rtol=1e-3)  # center unchanged
    ratio = out[..., 1] / xyz[..., 1]
    assert ratio[0].max() < 0.2 and ratio[:, 0].max() < 0.2  # border: little exposure
    # wavy: the width of the dark border changes along the edge
    width = (ratio[:, : W // 2] < 0.5).sum(axis=1)[H // 4 : 3 * H // 4]
    assert width.max() > width.min() + 1
