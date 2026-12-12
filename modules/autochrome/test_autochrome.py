"""Lab test of the Autochrome plate (modules/autochrome/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 200, 150


def _px():
    yy, xx = np.mgrid[0:H, 0:W]
    return np.stack([xx.ravel() + 0.5, yy.ravel() + 0.5], axis=1).astype(np.float32)


def _u(**over):
    u = {"amount": 1.0, "grain_um": 12.0, "um_per_px": 2.0}
    u.update(over)
    return u


def test_off_is_identity():
    c = np.full((W * H, 3), 0.4, np.float32)
    lab = reg.LAB["autochrome"]
    assert lab.print_color(c, {"px": _px()}, _u(amount=0.0)) is c
    assert np.array_equal(reg.apply_hook("print.color", c, {"px": _px()}, {"um_per_px": 2.0}), c)


def test_white_stays_white_on_average():
    lab = reg.LAB["autochrome"]
    white = np.ones((W * H, 3))
    np.testing.assert_allclose(lab.average(white), 1.0, rtol=1e-12)
    out = lab.print_color(white, {"px": _px()}, _u())  # 6 px per grain: full mosaic
    assert (out.max(axis=1) < 0.05).mean() > 0.03  # carbon black in the gaps
    assert out[:, 0].max() > 1.5 and out[:, 2].max() > 1.5  # colored grains
    # mean over ~13000 grains (3 px per grain, 600 × 400 px): white within the random share of the three colors
    yy, xx = np.mgrid[0:400, 0:600]
    px = np.stack([xx.ravel() + 0.5, yy.ravel() + 0.5], axis=1).astype(np.float32)
    out = lab.print_color(np.ones((len(px), 3)), {"px": px}, _u(um_per_px=4.0))
    np.testing.assert_allclose(out.mean(axis=0), 1.0, atol=0.03)


def test_mosaic_three_colors_equal_numbers():
    k, cov = reg.LAB["autochrome"].grain_cells(_px() * np.float32(2.0), 12.0)
    share = np.bincount(k, minlength=3) / len(k)
    np.testing.assert_allclose(share, 1.0 / 3.0, atol=0.05)
    assert 0.7 < cov.mean() < 0.9


def test_pastel_average():
    lab = reg.LAB["autochrome"]
    red = np.array([[0.8, 0.05, 0.05]])
    avg = lab.average(red)[0]
    assert avg[1] > 2.0 * red[0, 1] and avg[2] > 2.0 * red[0, 2]  # less saturated
    assert avg[0] > avg[1] > avg[2]  # still red


def test_small_grains_and_viewfinder_use_average():
    lab = reg.LAB["autochrome"]
    rng = np.random.default_rng(1)
    c = rng.uniform(0.0, 1.0, (W * H, 3))
    avg = lab.average(c)
    small = lab.print_color(c, {"px": _px()}, _u(grain_um=12.0, um_per_px=10.0))  # 1.2 px per grain
    np.testing.assert_allclose(small, avg, rtol=1e-12)
    vf = lab.print_color(c, {"px": _px()}, _u(viewfinder=True))
    np.testing.assert_allclose(vf, avg, rtol=1e-12)
    # Gray reference of the strength (MOD-05): average, no mosaic
    ref = lab.print_color(c, {"px": _px(), "grey_reference": True}, _u())
    np.testing.assert_allclose(ref, avg, rtol=1e-12)


# --- kind 1, 2: regular screen plates (réseau) -------------------------------------------------------------------

def test_kind_zero_is_the_grain_mosaic():
    lab = reg.LAB["autochrome"]
    c = np.random.default_rng(2).uniform(0.0, 1.0, (W * H, 3))
    assert np.array_equal(lab.print_color(c, {"px": _px()}, _u()), lab.print_color(c, {"px": _px()}, _u(kind=0.0)))


def test_screens_cover_a_third_each_without_gaps():
    lab = reg.LAB["autochrome"]
    for kind in (1, 2):
        k = lab.screen_cells(_px() * np.float32(2.0), 4.0, kind)  # about 25 periods in the window
        np.testing.assert_allclose(np.bincount(k, minlength=3) / len(k), 1.0 / 3.0, atol=0.02)
        # no carbon black: white gives one of the three filter colours everywhere, averaging to white
        out = lab.print_color(np.ones((W * H, 3)), {"px": _px()}, _u(kind=float(kind), grain_um=4.0, um_per_px=1.0))
        assert out.max(axis=1).min() > 0.5
        np.testing.assert_allclose(out.mean(axis=0), 1.0, atol=0.03)


def test_line_screen_is_regular_at_45_degrees():
    lab = reg.LAB["autochrome"]
    um = _px() * np.float32(2.0)
    k = lab.screen_cells(um, 12.0, 1).reshape(H, W)
    assert not np.array_equal(k[:, 1:], k[:, :-1])  # not constant along x
    # constant along the direction (1, -1): moving one pixel right and one up keeps x + y
    assert (k[1:, :-1] == k[:-1, 1:]).mean() > 0.99
    # line width 12 µm across the lines: a row of 400 µm crosses 400 · cos 45° / 12 ≈ 23.6 lines
    changes = (np.diff(k, axis=1) != 0).sum(axis=1)
    assert 22 <= changes.min() and changes.max() <= 25


def test_grid_screen_has_red_lines_and_alternating_squares():
    lab = reg.LAB["autochrome"]
    um = _px() * np.float32(2.0)
    k = lab.screen_cells(um, 12.0, 2).reshape(H, W)
    # period 36 µm = 18 px across the lines: 6 px red line, then 12 px of green and blue squares (phase 0.618 cells
    # = 7.4 µm shifts the pattern; take the first red line that starts after a green/blue row)
    red = np.flatnonzero((k == 0).all(axis=1))
    r0 = red[np.flatnonzero(np.diff(red) > 1)[0] + 1]
    assert np.array_equal(red[(red >= r0) & (red < r0 + 18)], np.arange(r0, r0 + 6)) and (k[r0 + 18] == 0).all()
    gb = k[r0 + 6:r0 + 18]
    assert set(np.unique(gb)) == {1, 2}
    # squares of 24 µm (12 px): the colour changes every 12 px along the row, the same in all 12 rows
    assert (gb == gb[0]).all()
    change = np.flatnonzero(np.diff(gb[0]) != 0)
    assert np.all(np.diff(change) == 12)


def test_screen_changes_the_image_and_viewfinder_stays_average():
    lab = reg.LAB["autochrome"]
    c = np.random.default_rng(3).uniform(0.0, 1.0, (W * H, 3))
    a = lab.print_color(c, {"px": _px()}, _u())
    for kind in (1.0, 2.0):
        b = lab.print_color(c, {"px": _px()}, _u(kind=kind))
        assert np.abs(a - b).mean() > 0.05
        vf = lab.print_color(c, {"px": _px()}, _u(kind=kind, viewfinder=True))
        np.testing.assert_allclose(vf, lab.average(c), rtol=1e-12)
