"""Lab test of the highlights (modules/highlights/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

LUMA = np.array([0.2126, 0.7152, 0.0722], np.float32)


def _grey(y) -> np.ndarray:
    return np.repeat(np.asarray(y, np.float32)[:, None], 3, axis=1)


def _ctx(n: int) -> dict:
    return {"px": np.zeros((n, 2), np.float32)}


def test_off_is_identity():
    lab = reg.LAB["highlights"]
    c = _grey([0.05, 0.18, 0.5, 0.9, 1.0])
    assert lab.print_color(c, _ctx(len(c)), {"amount": 0.0}) is c
    # via the dispatcher with defaults (amount 0); old name only in RETIRED_NAMES
    assert np.array_equal(reg.apply_hook("print.color", c, _ctx(len(c)), {}), c)
    assert reg.RETIRED_NAMES["highlights"] == ("highlights.amount",)


def test_grey_and_white_fixed():
    c = _grey([0.18, 0.5, 1.0])
    for amount in (2.0, -2.0):
        out = reg.apply_hook("print.color", c, _ctx(len(c)), {"highlights.amount": amount})
        np.testing.assert_allclose(out[0], c[0], atol=1e-7)  # middle gray stays
        np.testing.assert_allclose(out[2], c[2], atol=1e-7)  # white stays
        # in between brighter (+) or darker (−): Y' = Y + k·t·(1 − t)·0.82, k = 0.3·amount
        t = (0.5 - 0.18) / 0.82
        np.testing.assert_allclose(out[1] @ LUMA, 0.5 + 0.3 * amount * t * (1 - t) * 0.82, rtol=1e-5)
