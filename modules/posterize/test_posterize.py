"""Lab test of the tone separation (modules/posterize/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg


def _ctx(n):
    return {"px": np.zeros((n, 2), np.float32)}


def _run(c, **u):
    c = np.asarray(c, np.float64)
    return reg.LAB["posterize"].print_color(c, _ctx(len(c)), dict({"amount": 1.0, "tones": 3.0, "soft": 0.0}, **u))


def _ramp(n=400):
    y = 10.0 ** np.linspace(-2.5, 0.0, n)
    return np.repeat(y[:, None], 3, axis=1)


def test_off_is_identity():
    c = np.array([[0.0, 0.0, 0.0], [0.3, 0.2, 0.1], [1.0, 1.0, 1.0]], np.float32)
    assert reg.LAB["posterize"].print_color(c, _ctx(3), {"amount": 0.0, "tones": 2.0, "soft": 0.5}) is c
    assert np.array_equal(reg.apply_hook("print.color", c, _ctx(3), {}), c)


def test_flat_tones():
    lab = reg.LAB["posterize"]
    for n in (2, 3, 4):
        p = lab.pack({"tones": float(n), "soft": 0.0})
        # between two thresholds (and beyond the outer ones) the print holds one flat tone: density j · L
        edges = np.concatenate([[0.0], p["t"], [2.5]])
        x = 0.5 * (edges[:-1] + edges[1:])
        x[0], x[-1] = 0.02, 2.4
        out = _run(np.repeat(10.0 ** -x[:, None], 3, axis=1), tones=float(n))[:, 1]
        np.testing.assert_allclose(-np.log10(out), np.arange(n) * 1.8 / (n - 1), atol=0.12)
        flat = _run(np.repeat(10.0 ** -(x[:, None] + 0.02), 3, axis=1), tones=float(n))[:, 1]
        assert np.all(np.abs(np.log10(flat / out)) < 0.12)  # nearly flat inside a tone


def test_middle_grey_is_the_edge_of_pure_line_film():
    out = _run([[0.4] * 3, [0.08] * 3], tones=2.0)
    assert out[0, 0] > 0.9 and out[1, 0] < 0.03  # threshold at density 0.75 (Y 0.18)


def test_soft_widens_the_steps_and_keeps_order():
    r = _ramp()
    hard, soft = _run(r)[:, 0], _run(r, soft=1.0)[:, 0]
    assert np.all(np.diff(hard) >= -1e-12) and np.all(np.diff(soft) >= -1e-12)  # monotonic
    mid = lambda o: np.sum((o > 0.02) & (o < 0.9) & (np.abs(np.log10(o) + 0.9) > 0.1))
    assert mid(soft) > 2 * mid(hard)  # more intermediate values between the flat tones


def test_colour_records_separate_and_grey_stays_grey():
    out = _run([[0.5, 0.08, 0.02]])[0]
    assert out[0] > 0.9 and out[2] < 0.03  # red record light, blue record dark: flat red-orange
    g = _run(_ramp(50))
    np.testing.assert_allclose(g[:, 0], g[:, 2], rtol=1e-12)


def test_amount_mixes():
    c = np.array([[0.4, 0.3, 0.2]])
    np.testing.assert_allclose(_run(c, amount=0.5), 0.5 * (c + _run(c)), rtol=1e-9)
