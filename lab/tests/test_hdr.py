"""HDR capture (docs/16 §7): normalization, highlights, shadows, ghosts, camera shake, series with short frames."""

from __future__ import annotations

import numpy as np

from nlglab.sources import hdr, merge

NOISE = (2e-4, 2e-6)  # S, O like a small sensor at medium ISO
H, W = 160, 224


def _radiance(seed=3, shift=(0, 0)):
    """Room (2^-5), midtones (2^-2) and window (2^1.5 of the white value), with structure for the alignment."""
    from scipy.ndimage import gaussian_filter

    rng = np.random.default_rng(seed)
    big_h, big_w = H + 24, W + 24
    tex = np.ones((big_h, big_w))  # not periodic (otherwise the alignment locks onto a wrong period)
    for sigma, amp in ((10, 0.25), (3, 0.12), (1.2, 0.05)):
        tex += amp * gaussian_filter(rng.normal(0, 1, (big_h, big_w)), sigma) * sigma
    yy, xx = np.mgrid[0:big_h, 0:big_w]
    tex += 0.2 * ((xx - 0.6 * yy) > 60)
    # like an interior scene with a window: dark room, midtones, window above the white value (soft transitions)
    stops = np.where(xx < 92, -5.0, np.where(xx < 164, -2.0, 1.5))
    stops = gaussian_filter(stops, 2.0)
    big = 2.0 ** stops * np.clip(tex, 0.5, 1.6)
    dy, dx = shift
    return big[12 + dy : 12 + dy + H, 12 + dx : 12 + dx + W]


def _inner(a):
    return a[32:-32, 32:-32]


def test_normalization_recovers_radiance_without_noise():
    rad = _radiance()
    exps = [1.0, 0.25, 1.0 / 16]
    frames = [np.clip(rad * e, 0.0, 1.0) for e in exps]
    res = hdr.bracket_merge(frames, exps, 0, (0.0, 1e-10))
    ok = ~res.clipped & (rad / 16 < hdr.SAT * 0.9)
    rel = np.abs(res.cfa - rad) / rad
    assert _inner(rel)[_inner(ok)].max() < 1e-6
    assert (res.shifts == 0).all()


def test_highlights_beyond_white_are_recovered():
    rng = np.random.default_rng(5)
    rad = _radiance()
    exps = [1.0, 1.0 / 8]  # reference and −3 EV
    frames = [hdr.sensor_frame(rad, e, NOISE, rng) for e in exps]
    res = hdr.bracket_merge(frames, exps, 0, NOISE)
    hi = _inner((rad > 1.2) & (rad < 7.0))
    rel = (_inner(res.cfa) - _inner(rad)) / _inner(rad)
    assert np.abs(rel[hi]).mean() < 0.03
    assert abs(rel[hi].mean()) < 0.01
    # without an exposure bracket these highlights would be clipped at 1.0
    assert _inner(frames[0])[hi].max() <= 1.0


def test_longer_frame_lowers_shadow_noise():
    rng = np.random.default_rng(6)
    rad = _radiance()
    single = hdr.sensor_frame(rad, 1.0, NOISE, rng)
    exps = [1.0, 4.0]  # reference and +2 EV
    frames = [single, hdr.sensor_frame(rad, 4.0, NOISE, rng)]
    res = hdr.bracket_merge(frames, exps, 0, NOISE)
    dark = _inner((rad > 2 ** -6) & (rad < 2 ** -4))
    err_single = np.sqrt(np.mean(((_inner(single) - _inner(rad)) / _inner(rad))[dark] ** 2))
    err_hdr = np.sqrt(np.mean(((_inner(res.cfa) - _inner(rad)) / _inner(rad))[dark] ** 2))
    assert err_hdr < 0.6 * err_single
    assert res.n_eff > 1.5


def test_motion_in_one_bracket_frame_leaves_no_ghost():
    rng = np.random.default_rng(7)
    rad = _radiance()
    exps = [1.0, 0.25, 4.0]
    frames = [hdr.sensor_frame(rad, e, NOISE, rng) for e in exps]
    moved = rad.copy()
    moved[64:100, 40:80] = 0.15  # bright object in the dark part, only in the long frame (not blown out there)
    frames[2] = hdr.sensor_frame(moved, 4.0, NOISE, rng)
    res = hdr.bracket_merge(frames, exps, 0, NOISE)
    region = (slice(68, 96), slice(44, 76))
    rel = np.abs(res.cfa[region] - rad[region]) / rad[region]
    assert rel.mean() < 0.15  # without ghost suppression: off by a factor > 10
    assert res.ghost[2].min() < 0.1


def test_shake_between_exposures_is_aligned():
    rng = np.random.default_rng(8)
    rad = _radiance()
    shifted = _radiance(shift=(2, -4))  # second image shaken by (2, −4)
    exps = [1.0, 0.25]
    frames = [hdr.sensor_frame(rad, 1.0, NOISE, rng), hdr.sensor_frame(shifted, 0.25, NOISE, rng)]
    res = hdr.bracket_merge(frames, exps, 0, NOISE)
    inner = res.shifts[1, 1:-1, 1:-1].reshape(-1, 2)
    assert (inner == [-2, 4]).all(axis=1).mean() > 0.8  # also in the window, where the reference is blown out
    hi = _inner((rad > 1.2) & (rad < 3.5))
    rel = (_inner(res.cfa) - _inner(rad)) / _inner(rad)
    assert np.abs(rel[hi]).mean() < 0.04


def test_series_plus_short_frames_keeps_midtones_and_recovers_highlights():
    rng = np.random.default_rng(9)
    rad = _radiance()
    series = [hdr.sensor_frame(rad, 1.0, NOISE, rng) for _ in range(4)]
    short = [hdr.sensor_frame(rad, 1.0 / 8, NOISE, rng)]
    res, lres = hdr.series_plus_short(series, short, [1.0 / 8], 0, NOISE)
    mid = _inner(merge.quads(lres.cfa).repeat(2, 0).repeat(2, 1) < 0.5)
    assert np.abs(_inner(res.cfa) - _inner(lres.cfa))[mid].max() < 1e-9  # midtones = series
    hi = _inner((rad > 1.2) & (rad < 7.0))
    rel = (_inner(res.cfa) - _inner(rad)) / _inner(rad)
    assert np.abs(rel[hi]).mean() < 0.03


def test_underexposed_series_is_scaled_back():
    rng = np.random.default_rng(10)
    rad = _radiance()
    frames = [hdr.sensor_frame(rad, 0.5, NOISE, rng) for _ in range(4)]  # k = 1 EV tighter
    res = hdr.series_underexposed(frames, 0, NOISE, 1.0)
    mid = _inner((rad > 0.1) & (rad < 1.6))
    assert abs(np.mean((_inner(res.cfa) - _inner(rad))[mid] / _inner(rad)[mid])) < 0.01
    stops = hdr.noise_by_stop(_inner(res.cfa), _inner(rad), mid)
    assert stops and max(stops.values()) < 0.1


def test_short_frames_shifted_leave_no_clipped_seam_at_edges():
    # Shaken short frames: the weight "only near the white value of the reference" must apply at the position of the
    # reference where the shifted frame flows in, otherwise all frames are missing at edges (blown-out fringe)
    rng = np.random.default_rng(11)
    for dx in (6, -6):
        rad = _radiance()
        ref = hdr.sensor_frame(rad, 1.0, NOISE, rng)
        short = hdr.sensor_frame(_radiance(shift=(0, dx)), 1.0 / 8, NOISE, rng)
        res = hdr.bracket_merge([ref, short], [1.0, 1.0 / 8], 0, [NOISE, NOISE], blend_ref=True)
        assert np.median(res.shifts[1][..., 1]) == -dx  # alignment found the camera shake
        ok = _inner(rad * 1.0 / 8 < hdr.SAT * 0.9)
        assert _inner(res.clipped)[ok].sum() == 0
