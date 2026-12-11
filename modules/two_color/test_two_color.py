"""Lab test of the two-color film (modules/two_color/lab.py, via the generated registry nlglab.gen.modules)."""

import colorsys

import numpy as np

from nlglab.gen import modules as reg


def _ctx(n):
    return {"px": np.zeros((n, 2), np.float32)}


def _run(c, **u):
    c = np.asarray(c, np.float64)
    return reg.LAB["two_color"].print_color(c, _ctx(len(c)), dict({"amount": 1.0, "balance": 0.0}, **u))


def _hue(rgb):
    return colorsys.rgb_to_hsv(*rgb)[0] * 360.0


def test_off_is_identity():
    c = np.array([[0.0, 0.0, 0.0], [0.3, 0.2, 0.1], [1.0, 1.0, 1.0]], np.float32)
    assert reg.LAB["two_color"].print_color(c, _ctx(3), {"amount": 0.0, "balance": 0.5}) is c
    assert np.array_equal(reg.apply_hook("print.color", c, _ctx(3), {}), c)


def test_dyes_complementary_grays_stay():
    lab = reg.LAB["two_color"]
    np.testing.assert_allclose(lab.K_RO + lab.K_BG, 1.0, rtol=1e-12)
    g = np.repeat(10.0 ** np.linspace(-3.0, 0.0, 7)[:, None], 3, axis=1)
    np.testing.assert_allclose(_run(g), g, rtol=1e-9)


def test_two_records_only():
    # green and blue fall into one record: the output does not separate them
    a = _run([[0.4, 0.5, 0.1]])[0]
    b = _run([[0.4, 0.1, 1.03333333]])[0]  # same blue-green record 0.7 · g + 0.3 · b = 0.38
    np.testing.assert_allclose(a, b, rtol=1e-6)


def test_typical_colors():
    red = _run([[0.5, 0.04, 0.04]])[0]
    assert red[0] > 4.0 * red[1] and red[0] > 4.0 * red[2]  # red stays red
    sky = _run([[0.15, 0.3, 0.7]])[0]
    assert 150.0 < _hue(sky) < 200.0  # blue sky turns cyan-green
    skin = _run([[0.6, 0.38, 0.28]])[0]
    assert skin[0] > skin[1] > 0.6 * skin[0] and (_hue(skin) < 30.0 or _hue(skin) > 330.0)  # orange-pink
    yellow = _run([[0.8, 0.7, 0.05]])[0]
    assert abs(yellow[1] - yellow[2]) < 0.1 * yellow[1]  # no yellow: green and blue print alike


def test_balance_and_amount():
    g = np.array([[0.18, 0.18, 0.18]])
    warm, cool = _run(g, balance=1.0)[0], _run(g, balance=-1.0)[0]
    assert warm[0] > warm[2] and cool[2] > cool[0]
    c = np.array([[0.4, 0.3, 0.2]])
    np.testing.assert_allclose(_run(c, amount=0.5), 0.5 * (c + _run(c)), rtol=1e-6)
