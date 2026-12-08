"""Lab test of the lith print (modules/lith/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg


def _ctx(n):
    return {"px": np.zeros((n, 2), np.float32)}


def _gray(levels):
    return np.repeat(np.asarray(levels, np.float64)[:, None], 3, axis=1)


def _run(c, **u):
    return reg.LAB["lith"].print_color(c, _ctx(len(c)), dict({"amount": 1.0, "contrast": 1.0, "warmth": 0.7}, **u))


def test_off_is_identity():
    c = np.array([[0.0, 0.0, 0.0], [0.3, 0.2, 0.1], [1.0, 1.0, 1.0]], np.float32)
    assert reg.LAB["lith"].print_color(c, _ctx(3), {"amount": 0.0, "contrast": 1.0, "warmth": 0.7}) is c
    assert np.array_equal(reg.apply_hook("print.color", c, _ctx(3), {}), c)


def test_hard_shadows_soft_highlights():
    levels = np.array([0.02, 0.05, 0.18, 0.5, 0.8])
    out = _run(_gray(levels), warmth=0.0)
    np.testing.assert_allclose(out[:, 0], out[:, 1])  # neutral without warmth
    y = out[:, 1]
    assert y[0] < 0.1 * levels[0] and y[1] < 0.25 * levels[1]  # shadows much denser
    assert y[3] > levels[3] and y[4] > levels[4]  # highlights lifted (soft)
    # contrast in log space: steeper in the shadows than in the highlights
    slope = np.diff(np.log10(y)) / np.diff(np.log10(levels))
    assert slope[0] > 1.5 and slope[-1] < 1.0
    # contrast 0: tones unchanged
    np.testing.assert_allclose(_run(_gray(levels), contrast=0.0, warmth=0.0)[:, 1], levels, rtol=1e-9)


def test_warm_highlights_neutral_shadows():
    out = _run(_gray([0.7, 0.01]), warmth=1.0)
    hi, lo = out[0] / out[0, 1], out[1] / out[1, 1]
    assert hi[0] - hi[2] > 0.3  # peach: red over blue
    assert 0.0 < lo[0] - lo[2] < hi[0] - hi[2]  # shadows: only slightly brown
