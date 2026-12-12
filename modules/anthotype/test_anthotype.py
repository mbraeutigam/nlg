"""Lab test of the anthotype (modules/anthotype/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

LUMA = np.array([0.2126, 0.7152, 0.0722])


def _ctx(n):
    return {"px": np.zeros((n, 2), np.float32)}


def _gray(levels):
    return np.repeat(np.asarray(levels, np.float64)[:, None], 3, axis=1)


def _run(c, **u):
    return reg.LAB["anthotype"].print_color(c, _ctx(len(c)), dict({"amount": 1.0, "kind": 0.0, "sun": 4.0}, **u))


def test_off_is_identity():
    c = np.array([[0.0, 0.0, 0.0], [0.3, 0.2, 0.1], [1.0, 1.0, 1.0]], np.float32)
    assert reg.LAB["anthotype"].print_color(c, _ctx(3), {"amount": 0.0, "kind": 1.0, "sun": 4.0}) is c
    assert np.array_equal(reg.apply_hook("print.color", c, _ctx(3), {}), c)


def test_positive_pastel_and_low_contrast():
    lab = reg.LAB["anthotype"]
    for kind in range(len(lab.KINDS)):
        y = _run(_gray([0.0, 0.02, 0.18, 0.5, 1.0]), kind=float(kind), sun=6.0) @ LUMA
        assert np.all(np.diff(y) > 0.0)  # positive: lighter input, lighter print
        np.testing.assert_allclose(y[0], lab.DYE[kind] @ LUMA, rtol=1e-12)  # black: the full dye layer
        assert y[-1] > 0.9 * (lab.PAPER[kind] @ LUMA)  # white: the dye bleached nearly away
        d = np.log10((lab.PAPER[kind] @ LUMA) / (lab.DYE[kind] @ LUMA))
        if lab.KINDS[kind] != "diazo":
            assert d < 0.9  # low Dmax of a plant dye: pastel
        else:
            assert 1.0 < d < 1.3  # the azo dye of the diazo copy is denser


def test_sun_bleaches_the_midtones():
    mid = _gray([0.18])
    y = [(_run(mid, sun=s) @ LUMA)[0] for s in (1.0, 4.0, 12.0)]
    assert y[0] < y[1] < y[2]
    s = np.exp(-4.0 * 0.18)  # surviving dye of middle grey
    lab = reg.LAB["anthotype"]
    np.testing.assert_allclose(_run(mid)[0], lab.PAPER[0] * (lab.DYE[0] / lab.PAPER[0]) ** s, rtol=1e-12)


def test_colors_by_kind_and_monochrome():
    dark = {k: _run(_gray([0.05]), kind=float(i))[0] for i, k in enumerate(reg.LAB["anthotype"].KINDS)}
    b = dark["beetroot"]
    assert b[0] > b[2] > b[1]  # magenta-red: betanin absorbs green
    t = dark["turmeric"]
    assert t[0] > t[1] > 3.0 * t[2]  # yellow: curcumin absorbs blue
    s = dark["spinach"]
    assert s[1] > s[0] > s[2]  # olive green: chlorophyll absorbs blue and red
    v = dark["blueberry"]
    assert v[2] > v[0] > v[1]  # violet: anthocyanin absorbs green-yellow
    z = dark["diazo"]
    assert z[2] > 2.0 * z[0] and z[0] > z[1]  # blue-violet azo dye
    rng = np.random.default_rng(3)
    c = rng.uniform(0.0, 1.0, (32, 3))
    np.testing.assert_allclose(_run(c, kind=1.0), _run(_gray(c @ LUMA), kind=1.0), rtol=1e-12)


def test_fractional_kind_and_amount():
    lab = reg.LAB["anthotype"]
    p, lg = lab.colors(1.5)
    p1, l1 = lab.colors(1.0)
    p2, l2 = lab.colors(2.0)
    np.testing.assert_allclose(p, 0.5 * (p1 + p2), rtol=1e-12)
    np.testing.assert_allclose(lg, 0.5 * (l1 + l2), rtol=1e-12)
    np.testing.assert_allclose(lab.colors(9.0)[1], np.log2(lab.DYE[-1] / lab.PAPER[-1]), rtol=1e-12)  # clamped
    c = np.array([[0.4, 0.3, 0.2]])
    np.testing.assert_allclose(_run(c, amount=0.5), 0.5 * (c + _run(c)), rtol=1e-12)
