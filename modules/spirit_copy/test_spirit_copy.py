"""Lab test of the spirit duplicator copy (modules/spirit_copy/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H, UPP = 360, 240, 100.0  # 36 mm × 24 mm frame, 100 µm per pixel
LUMA = np.array([0.2126, 0.7152, 0.0722])


def _px():
    yy, xx = np.mgrid[0:H, 0:W]
    return np.stack([xx.ravel() + 0.5, yy.ravel() + 0.5], axis=-1)


def _run(y, **u):
    c = np.full((W * H, 3), y)
    u = dict({"amount": 1.0, "run": 0.0, "fade": 0.0, "um_per_px": UPP, "width": W, "height": H}, **u)
    return reg.LAB["spirit_copy"].aging_color(c, {"px": _px()}, u).reshape(H, W, 3)


def test_off_is_identity():
    c = np.full((4, 3), 0.3)
    lab = reg.LAB["spirit_copy"]
    u = {"amount": 0.0, "run": 0.3, "fade": 0.5, "um_per_px": UPP, "width": 2, "height": 2}
    assert lab.aging_color(c, {"px": np.zeros((4, 2))}, u) is c
    assert np.array_equal(reg.apply_hook("aging.color", c, {"px": np.zeros((4, 2))}, {}), c)


def test_violet_ink_on_light_ground():
    lab = reg.LAB["spirit_copy"]
    light = _run(0.8).mean(axis=(0, 1))
    assert np.all(light < lab.PAPER) and np.all(light > 0.9 * lab.PAPER)  # light ground with a faint tint
    dark = _run(0.01).mean(axis=(0, 1))
    assert dark[2] > dark[0] > dark[1] and dark[2] > 2.0 * dark[1]  # violet: the dye absorbs green and yellow
    assert dark @ LUMA < 0.25 * (lab.PAPER @ LUMA)


def test_run_pales_and_clouds_the_copy():
    first = _run(0.01)[..., 1]
    late = _run(0.01, run=1.0)[..., 1]
    assert late.mean() > first.mean() + 0.1  # paler late in the run
    assert late.std() > first.std()  # cloudier


def test_fade_along_the_sheet():
    o = _run(0.01, fade=1.0)[..., 1].mean(axis=1)
    assert o[-10:].mean() > o[:10].mean() + 0.05  # the end of the sheet (bottom) gets less dye
    np.testing.assert_allclose(_run(0.01, fade=0.0)[..., 1].mean(axis=1)[[5, -5]].std(), 0.0, atol=0.03)


def test_fade_follows_the_orientation():
    """The sheet starts at the top of the upright photo: the left (6), right (8) or bottom edge (3) of the image."""
    o = {k: _run(0.01, fade=1.0, orientation=k)[..., 1] for k in (1, 3, 6, 8)}
    top = {1: o[1][:10], 3: o[3][-10:], 6: o[6][:, :10], 8: o[8][:, -10:]}
    end = {1: o[1][-10:], 3: o[3][:10], 6: o[6][:, -10:], 8: o[8][:, :10]}
    for k in o:
        assert end[k].mean() > top[k].mean() + 0.05, k
    assert np.array_equal(o[1], _run(0.01, fade=1.0)[..., 1])  # 1 = without the input


def test_amount():
    c = np.full((W * H, 3), 0.1)
    u = {"amount": 0.5, "run": 0.3, "fade": 0.5, "um_per_px": UPP, "width": W, "height": H}
    lab = reg.LAB["spirit_copy"]
    full = lab.aging_color(c, {"px": _px()}, dict(u, amount=1.0))
    np.testing.assert_allclose(lab.aging_color(c, {"px": _px()}, u), 0.5 * (c + full), rtol=1e-12)
