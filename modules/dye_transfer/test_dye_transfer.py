"""Lab test of the dye transfer (modules/dye_transfer/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg


def _run(c, **u):
    c = np.atleast_2d(np.asarray(c, np.float64))
    u = dict({"amount": 1.0, "contrast": 1.0, "saturation": 1.5}, **u)
    return reg.LAB["dye_transfer"].print_color(c, {"px": np.zeros((len(c), 2))}, u)


def _spread(c):
    return c.max(axis=-1) / c.min(axis=-1)


def test_off_is_identity():
    c = np.full((4, 3), 0.3)
    u = {"amount": 0.0, "contrast": 1.0, "saturation": 1.5}
    assert reg.LAB["dye_transfer"].print_color(c, {"px": np.zeros((4, 2))}, u) is c
    assert np.array_equal(reg.apply_hook("print.color", c, {"px": np.zeros((4, 2))}, {}), c)


def test_greys_stay_grey():
    lab = reg.LAB["dye_transfer"]
    np.testing.assert_allclose(lab.DYES.sum(axis=0), 1.0, atol=1e-12)
    g = _run([[0.5] * 3, [0.18] * 3, [0.02] * 3], contrast=1.6, saturation=2.5) / lab.PAPER
    np.testing.assert_allclose(g, g[:, :1] * np.ones(3), rtol=1e-9)


def test_saturated_colours_and_deep_shadows():
    skin = [0.45, 0.25, 0.18]
    assert _spread(_run(skin))[0] > 1.2 * _spread(np.array([skin]))[0]
    assert _spread(_run(skin, saturation=2.5))[0] > _spread(_run(skin))[0] > _spread(_run(skin, saturation=1.0))[0]
    assert _run([0.01] * 3, contrast=1.6)[0, 1] < 0.3 * _run([0.01] * 3)[0, 1]
    np.testing.assert_allclose(_run([0.18] * 3, contrast=1.6), _run([0.18] * 3), rtol=2e-3)  # pivot


def test_amount_mixes():
    c = np.array([[0.4, 0.2, 0.1]])
    np.testing.assert_allclose(_run(c, amount=0.5), 0.5 * (c + _run(c)), rtol=1e-12)
