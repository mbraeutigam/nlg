"""Lab test of the texture screen (modules/texture_screen/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

UPP = 20.0  # µm per pixel


def _px(n=200):
    yy, xx = np.mgrid[0:n, 0:n]
    return np.stack([xx.ravel() + 0.5, yy.ravel() + 0.5], axis=-1)


def _run(px=None, ctx=None, **u):
    px = _px() if px is None else px
    u = dict({"amount": 1.0, "kind": 0.0, "pitch_mm": 0.3, "um_per_px": UPP}, **u)
    ev = np.zeros((len(px), 1), np.float32)
    return reg.LAB["texture_screen"].print_ev(ev, dict({"px": px}, **(ctx or {})), u)[:, 0]


def test_off_and_grey_reference_are_identity():
    ev = np.zeros((4, 1), np.float32)
    lab = reg.LAB["texture_screen"]
    u = {"amount": 0.0, "kind": 1.0, "pitch_mm": 0.3, "um_per_px": UPP}
    assert lab.print_ev(ev, {"px": np.zeros((4, 2))}, u) is ev
    assert lab.print_ev(ev, {"px": np.zeros((4, 2)), "grey_reference": True}, dict(u, amount=1.0)) is ev
    assert np.array_equal(reg.apply_hook("print.ev", ev, {"px": np.zeros((4, 2)), "grey_reference": False}, {}), ev)


def test_structures_have_about_zero_mean_and_their_amplitude():
    for k in (0.0, 1.0, 2.0):
        e = _run(kind=k)
        assert abs(e.mean()) < 0.06, (k, e.mean())  # the exposure is compensated
        assert 0.4 < e.max() - e.min() < 2.0, (k, e.max() - e.min())


def test_canvas_repeats_every_two_threads():
    e = _run(px=_px(), pitch_mm=0.2).reshape(200, 200)  # 10 px per thread, the weave repeats after 20 px
    np.testing.assert_allclose(e[:, :-20], e[:, 20:], atol=1e-9)
    assert np.abs(e[:, :-10] - e[:, 10:]).max() > 0.1  # over and under alternate


def test_kinds_differ_and_mix():
    a, b = _run(kind=0.0), _run(kind=1.0)
    assert np.abs(a - b).mean() > 0.05
    np.testing.assert_allclose(_run(kind=0.5), 0.5 * (a + b), atol=1e-6)
    np.testing.assert_allclose(_run(amount=0.5), 0.5 * a, atol=1e-6)


def test_fades_out_below_two_pixels_per_thread():
    assert np.all(_run(um_per_px=250.0) == 0.0)  # 0.3 mm = 1.2 px per thread: averaged out
    assert np.abs(_run(um_per_px=120.0)).max() > 0.01
