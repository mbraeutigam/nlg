"""Lab test of the cyanotype (modules/cyanotype/lab.py, via the generated registry nlglab.gen.modules)."""

import colorsys

import numpy as np

from nlglab.gen import modules as reg

LUMA = np.array([0.2126, 0.7152, 0.0722])


def _ctx(n):
    return {"px": np.zeros((n, 2), np.float32)}


def _gray(levels):
    return np.repeat(np.asarray(levels, np.float64)[:, None], 3, axis=1)


def _run(c, **u):
    return reg.LAB["cyanotype"].print_color(c, _ctx(len(c)), dict({"amount": 1.0, "contrast": 1.0, "tea": 0.0}, **u))


def _hsv(c):
    return np.array([colorsys.rgb_to_hsv(*x) for x in c])


def test_off_is_identity():
    c = np.array([[0.0, 0.0, 0.0], [0.3, 0.2, 0.1], [1.0, 1.0, 1.0]], np.float32)
    assert reg.LAB["cyanotype"].print_color(c, _ctx(3), {"amount": 0.0, "contrast": 1.0, "tea": 0.0}) is c
    assert np.array_equal(reg.apply_hook("print.color", c, _ctx(3), {}), c)


def test_monochrome_blue_from_luminance():
    # only the luminance counts: colors of equal Y give the same print
    rng = np.random.default_rng(3)
    c = rng.uniform(0.0, 1.0, (64, 3))
    gray = _gray(c @ LUMA)
    np.testing.assert_allclose(_run(c), _run(gray), rtol=1e-12)
    # hue stays in the cyan-blue for every tone off the paper, saturation falls toward the paper
    levels = 10.0 ** np.linspace(-4.0, -0.3, 30)
    hsv = _hsv(_run(_gray(levels)))
    assert np.all((hsv[:, 0] * 360.0 > 200.0) & (hsv[:, 0] * 360.0 < 230.0))
    assert np.all(np.diff(hsv[:, 1]) < 0.0)  # brighter input → less saturated (toward white)
    out = _run(_gray(levels))
    assert np.all(out[:, 2] > out[:, 1]) and np.all(out[:, 1] > out[:, 0])  # blue > green > red


def test_dark_dense_blue_bright_paper():
    lab = reg.LAB["cyanotype"]
    out = _run(_gray([1e-5, 1.0, 3.0]))
    np.testing.assert_allclose(out[1], lab.PAPER, rtol=1e-12)  # white and above: bare paper
    np.testing.assert_allclose(out[2], lab.PAPER, rtol=1e-12)
    # black: close to Dmax (shoulder: s = 1 − exp(−4/1.4) ≈ 0.94), deep blue
    dmax = lab.BLUE @ LUMA
    assert dmax < out[0] @ LUMA < 1.5 * dmax
    assert out[0, 2] > 3.0 * out[0, 0]
    # tone scale rises monotonically and stays within paper … Dmax
    levels = 10.0 ** np.linspace(-5.0, 0.5, 60)
    y = _run(_gray(levels)) @ LUMA
    assert np.all(np.diff(y) >= 0.0) and y.min() > dmax and y.max() <= lab.PAPER @ LUMA + 1e-12


def test_contrast_shoulder_and_amount():
    mid = _gray([0.18])
    y_soft = (_run(mid, contrast=0.5) @ LUMA)[0]
    y_hard = (_run(mid, contrast=2.0) @ LUMA)[0]
    assert y_hard < 0.5 * y_soft  # higher contrast: denser midtones
    # shoulder: the density gain per decade of input falls toward the shadows
    d = -np.log10(_run(_gray([1.0, 0.1, 0.01, 0.001])) @ LUMA)
    assert np.all(np.diff(np.diff(d)) < 0.0)
    # amount mixes linearly with the input
    c = np.array([[0.4, 0.3, 0.2]])
    np.testing.assert_allclose(_run(c, amount=0.5), 0.5 * (c + _run(c)), rtol=1e-12)


def test_tea_toning_purple_brown_and_cream_paper():
    out = _run(_gray([0.02, 1.0]), tea=1.0)
    dark, paper = out
    assert paper[0] > paper[1] > paper[2]  # cream
    assert dark[0] > dark[1] and dark[2] > dark[1]  # purple-brown: green lowest
    blue = _run(_gray([0.02]))[0]
    assert dark[2] / dark[0] < 0.5 * blue[2] / blue[0]  # much less blue than the untoned print
