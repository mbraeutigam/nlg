"""Lab test of the solarization (modules/solarization/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

LOG10_2 = np.log10(2.0)
H_WHITE = 2.5
MID = np.log10(0.18 * H_WHITE)  # film middle grey at EV 0 (log10 H)
W = reg.LAB["solarization"].W


def _ctx(log_h):
    h, w = log_h.shape[:2]
    yy, xx = np.mgrid[0:h, 0:w]
    return {"px": np.stack([xx + 0.5, yy + 0.5], axis=-1)}


def _ramp(stops):
    """log10 H of a ramp of exposures (stops over middle grey), the same in all layers, shape (1, n, 3)."""
    x = MID + np.asarray(stops, np.float64) * LOG10_2
    return np.repeat(x[None, :, None], 3, axis=2).astype(np.float32)


def _s(**over):
    s = {"manifest": {"exposure": {"hWhite": H_WHITE}}, "exposure_offset": np.log10(H_WHITE)}
    s.update({f"solarization.{k}": v for k, v in over.items()})
    return s


def _run(log_h, **over):
    return reg.apply_hook("exposure.logh", log_h, _ctx(log_h), _s(**over))


def test_off_is_identity():
    log_h = _ramp(np.linspace(-4.0, 12.0, 33))
    u = {"amount": 0.0, "threshold": 4.0, "manifest": {"exposure": {"hWhite": H_WHITE}}}
    assert reg.LAB["solarization"].exposure_logh(log_h, _ctx(log_h), u) is log_h
    # via the dispatcher with defaults (amount 0)
    assert np.array_equal(reg.apply_hook("exposure.logh", log_h, _ctx(log_h), _s()), log_h)


def test_below_turnover_unchanged():
    # everything below t − w (one stop under the turnover) is bit-identical
    stops = np.linspace(-6.0, 4.0 - 1.0 - 1e-3, 40)
    log_h = _ramp(stops)
    out = _run(log_h, amount=1.0, threshold=4.0)
    assert np.array_equal(out, log_h)


def test_reversal_beyond_turnover():
    stops = np.linspace(0.0, 14.0, 141)
    out = _run(_ramp(stops), amount=1.0, threshold=6.0)[0, :, 1].astype(np.float64)
    t = MID + 6.0 * LOG10_2
    # maximum at the turnover, never above it
    assert out.max() <= t + 1e-5
    assert abs(stops[np.argmax(out)] - 6.0) < 0.15
    # monotonic: rising below, falling above the turnover
    up, down = stops < 6.0, stops > 6.0
    assert np.all(np.diff(out[up]) > 0.0) and np.all(np.diff(out[down]) < 0.0)
    # amount 1 beyond t + w: mirror image about t
    far = stops >= 7.0 + 1e-3
    np.testing.assert_allclose(out[far], t - (stops[far] - 6.0) * LOG10_2, atol=1e-5)
    # smooth: no jump between neighbouring stops
    assert np.max(np.abs(np.diff(out))) < 0.1 * LOG10_2 + 1e-5


def test_amount_blends_toward_plateau_and_reversal():
    stops = np.array([3.0, 8.0, 10.0, 12.0])
    t = MID + 3.0 * LOG10_2
    half = _run(_ramp(stops), amount=0.5, threshold=3.0)[0, 1:, 0]
    np.testing.assert_allclose(half, t, atol=1e-5)  # amount 0.5: flat plateau above t + w
    weak = _run(_ramp(stops), amount=0.25, threshold=3.0)[0, 1:, 0]
    assert np.all(np.diff(weak) > 0.0)  # weak: only compressed, still rising
    strong = _run(_ramp(stops), amount=1.0, threshold=3.0)[0, 1:, 0]
    assert np.all(np.diff(strong) < 0.0)


def test_threshold_follows_film_not_exposure_correction():
    # The turnover is relative to the film middle grey at EV 0: exposure_offset (with EV) does not move it.
    log_h = _ramp([8.0])
    a = _run(log_h, amount=1.0, threshold=6.0)
    s = _s(amount=1.0, threshold=6.0)
    s["exposure_offset"] = np.log10(H_WHITE) + 2.0 * LOG10_2
    np.testing.assert_array_equal(reg.apply_hook("exposure.logh", log_h, _ctx(log_h), s), a)
    # another film speed (h_white) moves it
    s["manifest"] = {"exposure": {"hWhite": H_WHITE * 4.0}}
    b = reg.apply_hook("exposure.logh", log_h, _ctx(log_h), s)
    assert not np.allclose(a, b)


def test_acts_on_each_layer():
    # only the layer above the turnover reverses; the others stay unchanged
    t_stops = 5.0
    for layer in range(3):
        log_h = np.full((1, 1, 3), MID, np.float32)
        log_h[0, 0, layer] = MID + 9.0 * LOG10_2
        out = _run(log_h, amount=1.0, threshold=t_stops)
        others = [k for k in range(3) if k != layer]
        np.testing.assert_array_equal(out[0, 0, others], log_h[0, 0, others])
        np.testing.assert_allclose(out[0, 0, layer], MID + (t_stops - 4.0) * LOG10_2, atol=1e-5)


def test_print_darkens_again_through_film_curve():
    """Through the whole chain (film curve, print): above the turnover a brighter scene gives a darker output."""
    from nlglab import LAB_ROOT
    from nlglab.presets import PresetLibrary
    from nlglab.preview import PreviewRenderer, bake
    from nlglab.spectral import illuminant, white_xyz

    stops = np.linspace(-2.0, 10.0, 49)
    ill = illuminant("D55")
    wxyz = white_xyz(ill)
    scene = (0.18 * 2.0 ** stops)[None, :, None] * (wxyz / wxyz[1])[None, None, :]
    scene = np.repeat(scene, 2, axis=0).astype(np.float32)
    tables = bake(PresetLibrary(LAB_ROOT), "warm400", illuminant="D55", width_px=scene.shape[1],
                  height_px=scene.shape[0])
    off = {"grain.strength": 0.0, "halation.strength": 0.0, "adjacency.strength": 0.0}
    r = PreviewRenderer(tables)
    base = r.render(scene, settings=off)
    sol = r.render(scene, settings=dict(off, **{"solarization.amount": 1.0, "solarization.threshold": 3.0}))
    luma = np.array([0.2126, 0.7152, 0.0722])
    y0 = np.asarray(base)[0] @ luma
    y1 = np.asarray(sol)[0] @ luma
    below = stops < 3.0 - 1.0 - 1e-6
    np.testing.assert_allclose(y1[below], y0[below], rtol=1e-6, atol=1e-7)
    peak = np.argmax(y1)
    assert 1.5 < stops[peak] < 4.5  # brightest near the turnover
    assert y1[-1] < 0.8 * y1[peak]  # far above: darker again
    assert np.all(np.diff(y1[stops > 4.5]) <= 1e-6)  # falls with rising exposure
