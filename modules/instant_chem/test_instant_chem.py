"""Lab test of the instant film chemistry (modules/instant_chem/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 200, 300
UM = 36000.0 / W


def _px(h=H, w=W):
    yy, xx = np.mgrid[0:h, 0:w]
    return np.stack([xx.ravel() + 0.5, yy.ravel() + 0.5], axis=1)


def _u(**over):
    u = {"amount": 0.0, "cast": 0.0, "um_per_px": UM, "width": W, "height": H}
    u.update(over)
    return u


def _run(c, **over):
    return reg.LAB["instant_chem"].aging_color(c, {"px": _px()}, _u(**over))


def test_off_is_identity():
    c = np.full((H * W, 3), 0.3, np.float32)
    assert _run(c) is c
    assert np.array_equal(reg.apply_hook("aging.color", c, {"px": _px()}, {"um_per_px": UM, "width": W, "height": H}), c)


def test_cast_cool_and_warm_keeps_luminance():
    lab = reg.LAB["instant_chem"]
    y = np.array([0.2126, 0.7152, 0.0722])
    for cast in (-1.0, 0.5, 1.0):
        g = lab.cast_gain(cast)
        np.testing.assert_allclose(g @ y, 1.0)
    cool, warm = lab.cast_gain(1.0), lab.cast_gain(-1.0)
    assert cool[0] < 1.0 < cool[1] < cool[2]  # cyan-green: less red
    assert warm[0] > 1.0 > warm[2]
    c = np.full((H * W, 3), 0.3, np.float32)
    out = _run(c, cast=1.0)
    np.testing.assert_allclose(out, np.broadcast_to(0.3 * cool, out.shape), rtol=1e-6)  # cast alone: uniform


def test_far_edge_and_corners_stay_undeveloped():
    c = np.full((H * W, 3), 0.05, np.float32)
    out = _run(c, amount=1.0).reshape(H, W, 3)
    blank = np.abs(out - [0.80, 0.80, 0.76]).max(axis=-1) < 0.1
    # landscape frame: pod on the right, far edge on the left
    assert blank[:, : W // 20].mean() > 0.5
    assert not blank[:, W // 2:].any()
    # corners at the far edge reach deeper than the middle of the far edge
    depth = blank.sum(axis=1)
    assert depth[:10].mean() > 2 * depth[H // 2 - 5: H // 2 + 5].mean()
    # blotchy, not a straight boundary: the depth varies along the edge
    assert depth[H // 4: 3 * H // 4].std() > 0.5


def test_roller_marks_are_bands_across_the_spread():
    c = np.full((H * W, 3), 0.3, np.float32)
    out = _run(c, amount=1.0).reshape(H, W, 3)[:, W // 2:, 1]  # developed half
    col = out.mean(axis=0)
    assert np.abs(out - col).max() < 1e-5  # constant across the spread direction (along a column)
    assert 0.003 < col.std() < 0.02  # faint
    assert col.max() - col.min() > 0.01


def test_portrait_frame_spreads_from_the_bottom():
    lab = reg.LAB["instant_chem"]
    c = np.full((H * W, 3), 0.05, np.float32)
    out = lab.aging_color(c, {"px": _px(W, H)}, _u(amount=1.0, width=H, height=W)).reshape(W, H, 3)
    blank = np.abs(out - [0.80, 0.80, 0.76]).max(axis=-1) < 0.1
    assert blank[: W // 20].mean() > 0.5 and not blank[W // 2:].any()
