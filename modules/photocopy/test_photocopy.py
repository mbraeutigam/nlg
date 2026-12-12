"""Lab test of the photocopy (modules/photocopy/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H, UPP = 360, 240, 100.0  # 36 mm × 24 mm frame, 100 µm per pixel
LUMA = np.array([0.2126, 0.7152, 0.0722])


def _px():
    yy, xx = np.mgrid[0:H, 0:W]
    return np.stack([xx.ravel() + 0.5, yy.ravel() + 0.5], axis=-1)


def _run(y, **u):
    c = np.full((W * H, 3), y) if np.isscalar(y) else np.repeat(np.asarray(y, np.float64).reshape(-1, 1), 3, axis=1)
    u = dict({"amount": 1.0, "contrast": 2.0, "streaks": 0.0, "um_per_px": UPP, "width": W, "height": H}, **u)
    return reg.LAB["photocopy"].aging_color(c, {"px": _px()}, u).reshape(H, W, 3)


def test_off_is_identity():
    c = np.full((4, 3), 0.3)
    lab = reg.LAB["photocopy"]
    u = {"amount": 0.0, "contrast": 2.0, "streaks": 0.3, "um_per_px": UPP, "width": 2, "height": 2}
    assert lab.aging_color(c, {"px": np.zeros((4, 2))}, u) is c
    assert np.array_equal(reg.apply_hook("aging.color", c, {"px": np.zeros((4, 2))}, {}), c)


def test_hard_contrast_white_light_tones_black_shadows():
    lab = reg.LAB["photocopy"]
    assert np.all(_run(0.5)[..., 1] == lab.PAPER)  # light tones: the bias keeps the toner off
    assert np.mean(_run(0.01)[..., 1]) < 0.06  # shadows: nearly full toner
    mid = np.mean(_run(0.12)[..., 1])
    assert 0.1 < mid < 0.6
    assert np.mean(_run(0.12, contrast=4.0)[..., 1]) < 0.6 * mid  # harder: midtones go black
    o = _run(0.12)
    assert np.all(o[..., 0] == o[..., 1]) and np.all(o[..., 1] == o[..., 2])  # monochrome


def test_toner_grain_in_the_midtones():
    lab = reg.LAB["photocopy"]
    u = {"amount": 1.0, "contrast": 1.0, "streaks": 0.0}
    fine = lab.aging_color(np.full((W * H, 3), 0.2), {"px": _px()}, dict(u, um_per_px=10.0))[:, 1]
    assert fine.std() > 0.03  # uneven toner in the midtones
    coarse = lab.aging_color(np.full((W * H, 3), 0.2), {"px": _px()}, dict(u, um_per_px=400.0))[:, 1]
    assert coarse.std() < 0.3 * fine.std()  # grains average out in a large pixel


def test_streaks_run_along_the_feed():
    lab = reg.LAB["photocopy"]
    o = _run(0.9, streaks=1.0)[..., 1]
    np.testing.assert_allclose(o, np.repeat(o[:1], H, axis=0), atol=0.06)  # nearly constant along y (grain only)
    cols = o.mean(axis=0)
    assert cols.min() < lab.PAPER - 0.1 and cols.max() > lab.PAPER - 0.1  # grey lines on white paper
    assert np.mean(_run(0.9, streaks=0.3)[..., 1]) > np.mean(o)


def test_amount():
    c = np.full((W * H, 3), 0.4)
    c[:, 0] = 0.6
    u = {"amount": 0.5, "contrast": 2.0, "streaks": 0.3, "um_per_px": UPP}
    lab = reg.LAB["photocopy"]
    full = lab.aging_color(c, {"px": _px()}, dict(u, amount=1.0))
    np.testing.assert_allclose(lab.aging_color(c, {"px": _px()}, u), 0.5 * (c + full), rtol=1e-12)
