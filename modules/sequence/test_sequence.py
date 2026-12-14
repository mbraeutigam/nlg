"""Lab test of the frame sequence (modules/sequence/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np
import pytest

from nlglab.gen import modules as reg
from nlglab.modkit import pixel_grid

LAB = reg.LAB["sequence"]
H, W = 60, 90


def _u(**kw):
    u = {"interval_s": 0.1, "kind": 0.0, "slit": 0.5, "reverse": 0.0, "width": W, "height": H, "manifest": {}}
    return dict(u, **kw)


def _flat(*levels, h=H, w=W):
    return [np.full((h, w, 3), v) for v in levels]


def _random(seed=3):
    return np.random.default_rng(seed).random((H, W, 3)) + 0.01


def test_off_cases():
    a, b = _flat(0.2, 0.4)
    assert LAB.fold_burst(a, [b], _u(interval_s=0.0)) is None
    assert LAB.fold_burst(a, [], _u()) is None
    assert LAB.fold_burst(a, [b], _u(viewfinder=True)) is None
    multi = {"modules": {"multi_exposure": {"selected": True}}}
    assert LAB.fold_burst(a, [b], _u(manifest=multi)) is None
    ctx = {"p": pixel_grid(H, W)[0], "px": pixel_grid(H, W)[1]}
    for kind in (0.0, 1.0, 2.0):  # single frame: a still scene
        assert LAB.scene_light(a, ctx, _u(kind=kind, scene=a)) is a
    for kind in (0.0, 1.0, 2.0, 3.0):  # only the photo booth has its own paper
        assert LAB.exposure_light(a, ctx, _u(kind=kind)) is a
        assert LAB.print_color(a, ctx, _u(kind=kind)) is a


@pytest.mark.parametrize("slit", [0.0, 0.3, 1.0])
def test_shutter_keeps_a_still_scene(slit):
    s = _random()
    np.testing.assert_allclose(LAB.fold_burst(s, [s] * 6, _u(slit=slit)), s, rtol=1e-6)


def test_shutter_bands_run_from_top_to_bottom():
    out = LAB.fold_burst(*(lambda f: (f[0], f[1:]))(_flat(1.0, 2.0, 3.0)), _u(slit=0.0))[:, 5, 0]
    assert out[5] == 1.0 and out[30] == 2.0 and out[55] == 3.0
    assert np.all(np.diff(out) >= 0)
    rev = LAB.fold_burst(*(lambda f: (f[0], f[1:]))(_flat(1.0, 2.0, 3.0)), _u(slit=0.0, reverse=1.0))[:, 5, 0]
    np.testing.assert_allclose(rev, out[::-1])


@pytest.mark.parametrize("o", [1, 3, 6, 8])
def test_axes_follow_orientation_and_crop(o):
    """The fold of the turned scene is the turned fold of the upright scene (EXIF 3: 180°, 6: 90° clockwise to
    upright, 8: 90° counterclockwise)."""
    turn = {1: 0, 3: 2, 6: 1, 8: 3}[o]  # np.rot90 steps from upright to the stored image
    for kind in (0.0, 1.0, 3.0, 4.0):
        up = [_random(k) for k in range(4)]
        ref = LAB.fold_burst(up[0], up[1:], _u(kind=kind))
        raw = [np.rot90(f, turn) for f in up]
        h, w = raw[0].shape[:2]
        out = LAB.fold_burst(raw[0], raw[1:], _u(kind=kind, orientation=o, width=w, height=h))
        np.testing.assert_allclose(np.rot90(out, -turn), ref, atol=1e-5)


def test_slit_camera_compresses_time_to_place():
    """A bar that moves left by one strip per frame comes out once, 1 / slit times as wide. The still background becomes
    the strip in front of the slit."""
    n, w, h = 6, 120, 8
    strip = w / n * 0.5  # slit 0.5
    frames = []
    for k in range(n):
        f = np.full((h, w, 3), 0.1)
        x = int(w / 2 + (2.5 - k) * strip)  # passes the slit (center) at k = 2.5
        f[:, x - 3 : x + 3] = 1.0
        frames.append(f)
    u = _u(kind=1.0, slit=0.5, width=w, height=h)
    row = LAB.fold_burst(frames[0], frames[1:], u)[4, :, 0]
    bar = np.flatnonzero(row > 0.5)
    assert 11 <= len(bar) <= 13 and bar[-1] - bar[0] == len(bar) - 1
    # background with a ramp: only values of the strip in front of the slit are left
    ramp = np.broadcast_to(np.linspace(0, 1, w)[None, :, None], (h, w, 3)).copy()
    still = LAB.fold_burst(ramp, [ramp] * (n - 1), u)
    assert still.min() > 0.5 - 1.1 * strip / w - 0.05 and still.max() < 0.5 + 1.1 * strip / w + 0.05


def test_phases_add_light_once():
    base = np.full((H, W, 3), 0.05)
    frames = [base.copy() for _ in range(4)]
    for k, f in enumerate(frames):
        f[20:30, 10 + 20 * k : 16 + 20 * k] = 0.8
    out = LAB.fold_burst(frames[0], frames[1:], _u(kind=2.0))
    for k in range(4):
        np.testing.assert_allclose(out[25, 12 + 20 * k], 0.8, rtol=1e-6)
    np.testing.assert_allclose(out[5], 0.05, rtol=1e-6)  # still background: once
    rng = np.random.default_rng(1)  # noise of 5 % does not add up
    noisy = [base * (1 + 0.05 * rng.standard_normal((H, W, 1))) for _ in range(5)]
    np.testing.assert_allclose(LAB.fold_burst(noisy[0], noisy[1:], _u(kind=2.0)), noisy[0], rtol=1e-6)
    dark = [np.full((H, W, 3), 0.5) for _ in range(3)]  # a dark subject leaves no trace beyond frame 1
    dark[1][:10] = 0.01
    np.testing.assert_allclose(LAB.fold_burst(dark[0], dark[1:], _u(kind=2.0)), 0.5, rtol=1e-6)


def test_lens_grid_reading_order_and_gap():
    f = _flat(0.1, 0.2, 0.3, 0.4)
    out = LAB.fold_burst(f[0], f[1:], _u(kind=3.0))[..., 0]
    np.testing.assert_allclose([out[15, 20], out[15, 70], out[45, 20], out[45, 70]], [0.1, 0.2, 0.3, 0.4], rtol=1e-6)
    short = LAB.fold_burst(f[0], f[1:2], _u(kind=3.0))[..., 0]  # two frames: they repeat
    np.testing.assert_allclose([short[45, 20], short[45, 70]], [0.1, 0.2], rtol=1e-6)
    big = _flat(1.0, 1.0, h=600, w=900)
    out = LAB.fold_burst(big[0], big[1:], _u(kind=3.0, width=900, height=600))[..., 0]
    assert out[300, 200] == 0.0 and out[150, 450] == 0.0  # unexposed gap


def test_booth_strip_runs_along_the_long_side():
    f = _flat(0.1, 0.2, 0.3, 0.4, h=400, w=300)
    out = LAB.fold_burst(f[0], f[1:], _u(kind=4.0, width=300, height=400))[..., 0]
    np.testing.assert_allclose(out[[50, 150, 250, 350], 150], [0.1, 0.2, 0.3, 0.4], rtol=1e-6)
    assert out[50, 150 - 70] == 0.0 and out[50, 150 - 55] > 0.0  # cell 5:4: 125 px wide


@pytest.mark.parametrize("portrait", [True, False])
@pytest.mark.parametrize("zoom", [1.0, 2.0])
def test_booth_fills_the_strip_format(portrait, zoom):
    """Crop in the format of the strip (PhotoFrame.STRIP): nothing unexposed at its edge, only the 3 gaps between the frames.
    Every frame shows the scene over its whole short side (divided by the zoom), not the narrow crop."""
    h, w = (1200, 900) if portrait else (900, 1200)
    ramp = np.linspace(1, 2, 900)
    s = np.broadcast_to((ramp[None, :] if portrait else ramp[:, None])[..., None], (h, w, 3)).copy()
    long, short = 1200 / zoom, 1200 / zoom / LAB.STRIP_ASPECT
    u = _u(kind=4.0, width=w, height=h, frame_w=(short if portrait else long) / w, frame_h=(long if portrait else short) / h)
    out = LAB.fold_burst(s, [s] * 3, u)[..., 0]
    out = out if portrait else out.T
    y0, x0, n, m = round(600 - long / 2), round(450 - short / 2), round(long), round(short)
    strip = out[y0 : y0 + n, x0 : x0 + m]
    assert min(strip[[0, -1]].min(), strip[:20].min()) > 0.99  # full coverage up to the edge
    dark = np.flatnonzero(strip[:, m // 2] < 0.99)
    assert len(np.flatnonzero(np.diff(dark) > 1)) == 2  # three gaps
    assert abs(len(dark) - 3 * LAB.GAP * short) <= 6
    half = 0.5 / zoom
    np.testing.assert_allclose(strip[20, [2, m // 2, -3]], [1.5 - half, 1.5, 1.5 + half], atol=0.03)


def test_single_frame_fills_the_cells():
    s = _random()
    p, px = pixel_grid(H, W)
    for kind in (3.0, 4.0):
        one = LAB.scene_light(s, {"p": p, "px": px}, _u(kind=kind, scene=s))
        np.testing.assert_allclose(one, LAB.fold_burst(s, [s] * 3, _u(kind=kind)), atol=1e-5)


def test_paper():
    c = np.array([[0.0, 0, 0], [0.18, 0.18, 0.18], [1.0, 1, 1]])
    out = LAB.print_color(c, {}, _u(kind=4.0))
    np.testing.assert_allclose(out[1, 0], 0.18, atol=1e-4)
    assert out[0, 0] == pytest.approx(LAB.PAPER_MIN) and 0.7 < out[2, 0] < LAB.PAPER_MAX
    y = np.array([0.18, 0.18 * 1.01])
    r = LAB.print_color(np.repeat(y[:, None], 3, 1), {}, _u(kind=4.0))[:, 0]
    assert np.log(r[1] / r[0]) / np.log(1.01) == pytest.approx(1.5, abs=0.05)
    red = np.array([[[0.4124, 0.2126, 0.0193]]])  # red light hardly exposes the paper
    assert LAB.exposure_light(red, {}, _u(kind=4.0))[0, 0, 1] < 0.03


def test_parity_info():
    assert LAB.parity_info("sequence_slit", {}) == {"burst_frames": 3}
    assert LAB.parity_info("sequence_single", {}) == {}
    assert LAB.parity_info("lateral_ca_photo_booth", {}) == {}  # case with lateral CA: one frame


def test_paper_exposes_longer_in_low_light():
    """Only kind 4 with the control and missing light; the other kinds have no paper."""
    xyz = _random()
    p, px = pixel_grid(H, W)
    run = lambda **kw: reg.LAB["sequence"].exposure_light(xyz, {"p": p, "px": px}, _u(interval_s=1.0, **kw))  # noqa: E731
    booth = run(kind=4)
    dim = {"dim_ev": {"sequence": 2.3}}
    np.testing.assert_allclose(run(kind=4, auto_exposure=1.0, **dim), booth * 2.0, rtol=1e-6)  # 1.25 * (2.3 - 1.5) = 1 EV
    assert np.array_equal(run(kind=4, auto_exposure=0.0, **dim), booth)
    assert np.array_equal(run(kind=4, auto_exposure=1.0), booth)  # not measured
    assert np.array_equal(run(kind=4, auto_exposure=1.0, dim_ev={"collodion": 3.0}), booth)  # light for the wet plate
    assert run(kind=3, auto_exposure=1.0, **dim) is xyz
