"""Lab test of matte (modules/matte/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg


def _ctx(n: int) -> dict:
    return {"px": np.zeros((n, 2), np.float32)}


def test_off_is_identity():
    lab = reg.LAB["matte"]
    c = np.array([[0.0, 0.0, 0.0], [0.3, 0.2, 0.1], [1.0, 1.0, 1.0]], np.float32)
    assert lab.print_color(c, _ctx(len(c)), {"amount": 0.0}) is c
    assert lab.print_color(c, _ctx(len(c)), {"amount": -1.0}) is c  # clamped below 0: off
    assert np.array_equal(reg.apply_hook("print.color", c, _ctx(len(c)), {}), c)
    assert reg.RETIRED_NAMES["matte"] == ("matte.amount",)


def test_black_lifted_white_kept():
    c = np.array([[0.0, 0.0, 0.0], [0.3, 0.2, 0.1], [1.0, 1.0, 1.0]], np.float32)
    out = reg.apply_hook("print.color", c, _ctx(len(c)), {"matte.amount": 1.0})
    np.testing.assert_allclose(out[0], 0.04, atol=1e-7)  # black at 0.04
    np.testing.assert_allclose(out[2], 1.0, atol=1e-7)  # white stays
    np.testing.assert_allclose(out[1], 0.04 + 0.96 * c[1], atol=1e-7)
    half = reg.apply_hook("print.color", c, _ctx(len(c)), {"matte.amount": 0.5})
    np.testing.assert_allclose(half[0], 0.02, atol=1e-7)
