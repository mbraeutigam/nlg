"""Lab test of the alternative print (modules/alt_print/lab.py, via the generated registry nlglab.gen.modules)."""

import colorsys

import numpy as np

from nlglab.gen import modules as reg

LUMA = np.array([0.2126, 0.7152, 0.0722])


def _ctx(n):
    return {"px": np.zeros((n, 2), np.float32)}


def _gray(levels):
    return np.repeat(np.asarray(levels, np.float64)[:, None], 3, axis=1)


def _run(c, **u):
    return reg.LAB["alt_print"].print_color(c, _ctx(len(c)), dict({"amount": 1.0, "kind": 0.0, "contrast": 1.0}, **u))


def _hue(rgb):
    return colorsys.rgb_to_hsv(*rgb)[0] * 360.0


def test_off_is_identity():
    c = np.array([[0.0, 0.0, 0.0], [0.3, 0.2, 0.1], [1.0, 1.0, 1.0]], np.float32)
    assert reg.LAB["alt_print"].print_color(c, _ctx(3), {"amount": 0.0, "kind": 3.0, "contrast": 1.0}) is c
    assert np.array_equal(reg.apply_hook("print.color", c, _ctx(3), {}), c)


def test_dmax_low_and_paper_warm():
    lab = reg.LAB["alt_print"]
    d = -np.log10((lab.METAL @ LUMA) / (lab.PAPER @ LUMA))
    assert np.all((d[:6] > 1.25) & (d[:6] < 1.75))  # low Dmax of a matte print in the paper fibres
    assert 1.75 < d[6] < 2.0  # albumen: silver in a glossy layer on the paper, higher Dmax
    assert 0.8 < d[7] < 1.2  # lumen: thin printed-out silver, no developer
    assert np.all(lab.PAPER[:, 0] > lab.PAPER[:, 2])  # paper slightly warm (no optical brightener)
    assert lab.PAPER[6, 0] - lab.PAPER[6, 2] > 0.15  # yellowed albumen
    for kind in range(len(lab.KINDS)):
        out = _run(_gray([1.0, 2.0]), kind=float(kind))
        np.testing.assert_allclose(out, np.repeat(lab.PAPER[kind][None], 2, axis=0), rtol=1e-12)


def test_monochrome_from_luminance_and_long_scale():
    rng = np.random.default_rng(5)
    c = rng.uniform(0.0, 1.0, (64, 3))
    np.testing.assert_allclose(_run(c, kind=2.0), _run(_gray(c @ LUMA), kind=2.0), rtol=1e-12)
    lab = reg.LAB["alt_print"]
    levels = 10.0 ** np.linspace(-4.0, 0.0, 60)
    for kind in range(len(lab.KINDS)):
        y = _run(_gray(levels), kind=float(kind)) @ LUMA
        assert np.all(np.diff(y) > 0.0)  # every tone separated, no clipped shadows
        assert y.min() > lab.METAL[kind] @ LUMA
    # soft shoulder: the density gain per decade of input falls toward the shadows
    d = -np.log10(_run(_gray([1.0, 0.1, 0.01, 0.001])) @ LUMA)
    assert np.all(np.diff(np.diff(d)) < 0.0)
    # long scale: middle grey stays clearly lighter than half the Dmax (in density)
    dmax = -np.log10((lab.METAL[0] @ LUMA) / (lab.PAPER[0] @ LUMA))
    d_mid = -np.log10((_run(_gray([0.18])) @ LUMA)[0] / (lab.PAPER[0] @ LUMA))
    assert 0.2 * dmax < d_mid < 0.6 * dmax


def test_colors_by_kind():
    dark = {k: _run(_gray([0.003]), kind=float(i))[0] for i, k in enumerate(reg.LAB["alt_print"].KINDS)}
    pt = dark["platinum"]
    assert pt[2] >= pt[1] >= pt[0] and pt[2] / pt[0] < 1.4  # neutral to cool black
    pd = dark["palladium"]
    assert pd[0] > pd[1] > pd[2]  # warm brown-black
    assert pd[0] / pt[0] > 1.5
    salt = dark["salt"]
    assert salt[0] / salt[1] > dark["vandyke"][0] / dark["vandyke"][1] * 0.9 and salt[0] > 2.0 * salt[2]  # red-brown
    assert 10.0 < _hue(dark["vandyke"]) < 40.0 and 10.0 < _hue(dark["kallitype"]) < 40.0  # browns
    ch = dark["chrysotype"]
    assert ch[1] < ch[0] and ch[1] < ch[2]  # purple to magenta: green absorbed by the gold
    assert 270.0 < _hue(ch) < 330.0
    al = dark["albumen"]
    assert al[0] > al[2] > al[1]  # purple-brown: gold toning of the red-brown printed-out silver
    assert _hue(al) > 330.0 or _hue(al) < 10.0
    lu = dark["lumen"]
    assert lu[0] > lu[2] > lu[1] and 300.0 < _hue(lu) < 350.0  # purple in the shadows
    light = _run(_gray([0.6]), kind=7.0)[0]
    assert light[0] > light[2] > light[1] and light[1] > 0.5  # pink in the light tones


def test_fractional_kind_mixes_neighbours_and_contrast():
    lab = reg.LAB["alt_print"]
    paper, lg, d = lab.colors(2.5)
    p2, l2, s2 = lab.colors(2.0)
    p3, l3, s3 = lab.colors(3.0)
    np.testing.assert_allclose(paper, 0.5 * (p2 + p3), rtol=1e-12)
    np.testing.assert_allclose(lg, 0.5 * (l2 + l3), rtol=1e-12)
    assert abs(d - 0.5 * (s2 + s3)) < 1e-12
    np.testing.assert_allclose(lab.colors(9.0)[0], lab.PAPER[-1], rtol=1e-12)  # clamped to the last process
    mid = _gray([0.18])
    assert (_run(mid, contrast=2.0) @ LUMA)[0] < 0.7 * (_run(mid, contrast=0.5) @ LUMA)[0]
    c = np.array([[0.4, 0.3, 0.2]])
    np.testing.assert_allclose(_run(c, amount=0.5), 0.5 * (c + _run(c)), rtol=1e-12)
