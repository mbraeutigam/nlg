"""Lab test of the chromolithograph (modules/chromo_litho/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

N = 4096


def _px(n=N):
    i = np.arange(n)
    return np.stack([i % 64 + 0.5, i // 64 + 0.5], axis=-1)


def _run(c, **u):
    c = np.broadcast_to(np.asarray(c, np.float64), (N, 3)) if np.ndim(c) == 1 else np.asarray(c, np.float64)
    u = dict({"amount": 1.0, "tones": 2.0, "saturation": 2.0, "um_per_px": 187.5}, **u)
    return reg.LAB["chromo_litho"].print_color(c, {"px": _px(len(c))}, u)


def test_off_is_identity():
    c = np.full((4, 3), 0.3)
    u = {"amount": 0.0, "tones": 2.0, "saturation": 2.0, "um_per_px": 10.0}
    assert reg.LAB["chromo_litho"].print_color(c, {"px": np.zeros((4, 2))}, u) is c
    assert np.array_equal(reg.apply_hook("print.color", c, {"px": np.zeros((4, 2))}, {}), c)


def test_grey_prints_with_the_key_stone_only():
    lab = reg.LAB["chromo_litho"]
    np.testing.assert_allclose(_run([0.1] * 3), np.broadcast_to(lab.PAPER * 10.0 ** -lab.KEY, (N, 3)), rtol=1e-6)


def test_few_stones_give_flat_steps():
    a = np.linspace(0.0, 1.0, N)[:, None] * np.ones(3)
    for n in (1.0, 2.0, 4.0):
        steps = reg.LAB["chromo_litho"].stones(a, _px(), 187.5, n)
        flat = np.isin(steps, np.arange(n + 1.0) / n)
        assert len(np.unique(steps[flat])) == n + 1  # bare paper and one tone per stone
        assert flat.mean() > 0.6  # the rest lies on the short ramps between two stones


def test_colours_follow_the_subject_and_saturation():
    sky, brick = _run([0.15, 0.25, 0.6], tones=4.0)[0], _run([0.5, 0.15, 0.1], tones=4.0)[0]
    assert sky[2] > sky[0] and brick[0] > 2.0 * brick[1]
    weak, strong = (_run([0.5, 0.2, 0.15], tones=4.0, saturation=s).mean(axis=0) for s in (0.5, 4.0))
    assert strong[0] / strong[1] > 1.5 * weak[0] / weak[1]


def test_asphalt_grain_breaks_up_the_steps():
    c = [0.30, 0.24, 0.17]
    e = np.log10(np.dot(c, [0.2126, 0.7152, 0.0722]) / 0.17)
    s = np.log(4.0 / 3.0) / e  # yellow demand exactly between paper and the first of two stones
    fine = _run(c, saturation=float(s), um_per_px=10.0)[:, 2]
    flat = _run(c, saturation=float(s), um_per_px=1000.0)[:, 2]  # large pixel: the grain averages out
    assert 0.2 < np.mean(fine > fine.mean()) < 0.8 and fine.std() > 3.0 * flat.std()


def test_amount_mixes():
    c = np.tile([[0.4, 0.2, 0.1]], (N, 1))
    np.testing.assert_allclose(_run(c, amount=0.5), 0.5 * (c + _run(c)), rtol=1e-6)
