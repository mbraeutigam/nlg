"""Lab test of the halftone print (modules/halftone/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 120, 160


def _px(h=H, w=W):
    yy, xx = np.mgrid[0:h, 0:w]
    return np.stack([xx.ravel() + 0.5, yy.ravel() + 0.5], axis=1)


def _run(c, **u):
    base = {"amount": 1.0, "kind": 0.0, "lpi": 0.0, "dot_gain": 0.0, "register_um": 0.0, "um_per_px": 2.0}
    c = np.asarray(c, np.float64)
    if c.ndim == 1:
        c = np.tile(c, (H * W, 1))
    return reg.LAB["halftone"].aging_color(c, {"px": _px()}, dict(base, **u))


def _lum(x):
    return x @ np.array([0.2126, 0.7152, 0.0722])


def test_off_is_identity():
    c = np.full((H * W, 3), 0.3, np.float32)
    assert reg.LAB["halftone"].aging_color(c, {"px": _px()}, {"amount": 0.0, "kind": 3.0, "um_per_px": 5.0}) is c
    assert np.array_equal(reg.apply_hook("aging.color", c, {"px": _px()}, {"um_per_px": 5.0, "width": W, "height": H}), c)


def _avg(c, kind):
    """Murray-Davies mean of the print of a flat colour c (independent overlap of the inks)."""
    lab = reg.LAB["halftone"]
    p = lab.pack({"kind": float(kind), "dot_gain": 0.0})
    a = lab.coverages(np.asarray(c, np.float64)[None, :], kind, p["paper"])[0]
    return p["paper"] * np.prod(1.0 - a[:, None] * (1.0 - p["ink"]), axis=0)


def test_dots_keep_the_mean_tone():
    lab = reg.LAB["halftone"]
    for kind in (0, 1, 3, 4):
        paper = lab.PAPER[kind]
        for level in (0.1, 0.3, 0.6):
            c = level * paper
            o = _run(c, kind=float(kind))
            assert abs(_lum(o).mean() - _lum(_avg(c, kind))) < 0.06 * _lum(paper), (kind, level)
            if kind in (1, 3, 4):  # single ink: Murray-Davies 1 − a (1 − ink)
                k = lab.pack({"kind": float(kind)})["ink"][3][0]
                np.testing.assert_allclose(_lum(_avg(c, kind)), _lum(paper) * (1.0 - (1.0 - level) * (1.0 - k)),
                                           rtol=1e-6)


def test_screen_is_resolved_and_binary():
    o = _run(0.4 * reg.LAB["halftone"].PAPER[1], kind=1.0)
    y = _lum(o) / _lum(reg.LAB["halftone"].PAPER[1])
    k = reg.LAB["halftone"].pack({"kind": 1.0})["ink"][3][0]
    assert (y > 0.98).mean() > 0.3 and (y < k + 0.02).mean() > 0.3  # paper and ink, few edge pixels


def test_white_is_paper_and_lpi():
    lab = reg.LAB["halftone"]
    o = _run([1.0, 1.0, 1.0], kind=1.0)
    np.testing.assert_allclose(o, np.tile(lab.PAPER[1], (H * W, 1)), atol=1e-12)
    assert abs(lab.pack({"kind": 0.0})["cell"] - 25400.0 / 150.0 / 7.0) < 1e-9
    assert abs(lab.pack({"kind": 0.0, "lpi": 10.0})["cell"] - 25400.0 / 40.0 / 7.0) < 1e-9  # at least 40 lpi
    assert abs(lab.pack({"kind": 1.0, "lpi": 120.0})["cell"] - 25400.0 / 120.0 / 7.0) < 1e-9
    # dot gain grows with the ruling
    assert abs(lab.pack({"kind": 0.0, "lpi": 200.0, "dot_gain": 0.15})["gain"] - 0.2) < 1e-12
    assert lab.pack({"kind": 5.0, "lpi": 200.0, "dot_gain": 0.3})["gain"] == 0.5


def test_magazine_rosette_has_four_inks_and_keeps_colors():
    lab = reg.LAB["halftone"]
    red = np.array([0.6, 0.08, 0.06])
    o = _run(red).mean(axis=0)
    assert o[0] > 3.0 * o[1] and o[0] > 3.0 * o[2]
    grey = _run(0.18 * lab.PAPER[0])
    m = grey.mean(axis=0)
    assert np.abs(m / m.mean() - 1.0).max() < 0.25  # grey: mean near neutral
    assert np.std(grey[:, 0] - grey[:, 2]) > 0.005  # four screens at different angles


def test_dot_gain_darkens_midtones():
    c = 0.5 * reg.LAB["halftone"].PAPER[1]
    assert _lum(_run(c, kind=1.0, dot_gain=0.3)).mean() < _lum(_run(c, kind=1.0)).mean() - 0.05


def test_pattern_is_continuous_in_the_tone():
    # no jump of the dot pattern at 50 % (dot → hole) and in the mezzotint threshold near paper white
    lab = reg.LAB["halftone"]
    for kind in (1, 3):
        paper = lab.PAPER[kind]
        prev = None
        for t in np.linspace(0.3, 0.7, 81) if kind == 1 else np.linspace(0.9, 1.0, 81):
            o = _run(t * paper, kind=float(kind))
            if prev is not None:
                assert np.abs(o - prev).max() < 0.1, (kind, t)
            prev = o


def test_register_moves_screens_and_comic_tints():
    lab = reg.LAB["halftone"]
    c = np.array([0.336, 0.4, 0.306])  # CMY 0.6, 0.5, 0.55 on the comic paper: inside the 50 % tint
    a = _run(c, kind=5.0)
    b = _run(c, kind=5.0, register_um=150.0)
    assert not np.allclose(a, b)
    # comic: flat tints, so neighbouring flat inputs of slightly different color print the same
    np.testing.assert_allclose(_run(c, kind=5.0), _run(c * 1.02, kind=5.0), atol=1e-9)
    # solid black in the darkest parts
    np.testing.assert_allclose(_run([0.0, 0.0, 0.0], kind=5.0)[0],
                               lab.PAPER[5] * np.prod(lab.pack({"kind": 5.0})["ink"], axis=0), rtol=1e-9)


def test_duotone_is_warm_and_mezzotint_is_random():
    d = _run(0.25 * reg.LAB["halftone"].PAPER[2], kind=2.0).mean(axis=0)
    assert d[0] > d[1] > d[2]
    m = _run(0.4 * reg.LAB["halftone"].PAPER[3], kind=3.0, lpi=60.0).reshape(H, W, 3)[..., 1]
    # no periodic screen: the autocorrelation at one cell (8.6 px at 60 lpi) is low
    cell = int(round(reg.LAB["halftone"].pack({"kind": 3.0, "lpi": 60.0})["cell"] / 2.0))
    x = m - m.mean()
    assert abs((x[:, cell:] * x[:, :-cell]).mean() / x.var()) < 0.3


def test_small_images_keep_three_px_per_cell():
    lab = reg.LAB["halftone"]
    c = np.tile(0.4 * lab.PAPER[1], (H * W, 1))
    u = {"amount": 1.0, "kind": 1.0, "lpi": 0.0, "dot_gain": 0.0, "register_um": 0.0}
    small = lab.aging_color(c, {"px": _px()}, dict(u, um_per_px=50.0))  # 0.3 px per cell
    assert small[:, 1].std() > 0.1  # screen still visible
    np.testing.assert_allclose(small, lab.aging_color(c, {"px": _px()}, dict(u, um_per_px=200.0)))  # both 3 px
    assert abs(_lum(small).mean() - _lum(_avg(c[0], 1))) < 0.05
