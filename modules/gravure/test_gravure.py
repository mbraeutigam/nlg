"""Lab test of the gravure (modules/gravure/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 128, 192


def _px():
    yy, xx = np.mgrid[0:H, 0:W]
    return np.stack([xx + 0.5, yy + 0.5], axis=-1).reshape(-1, 2)


def _u(**over):
    u = {"amount": 1.0, "kind": 0.0, "grain_um": 20.0, "warmth": 0.5, "plate_mark": 0.5,
         "um_per_px": 36000.0 / W, "width": W, "height": H}
    u.update(over)
    return u


def _ramp():
    y = np.tile(np.linspace(0.0, 1.0, W) ** 2.2, H)
    return np.repeat(y[:, None], 3, axis=1)


def _print(c, **over):
    return reg.LAB["gravure"].print_color(c, {"px": _px()}, _u(**over))


def test_off_is_identity():
    c = np.full((H * W, 3), 0.3, np.float32)
    assert reg.LAB["gravure"].print_color(c, {"px": _px()}, _u(amount=0.0)) is c
    assert np.array_equal(reg.apply_hook("print.color", c, {"px": _px()},
                                         {"um_per_px": 300.0, "width": W, "height": H}), c)


def test_long_scale_with_deep_shadows():
    lab = reg.LAB["gravure"]
    out = _print(_ramp(), plate_mark=0.0).reshape(H, W, 3)
    row = out[H // 2] @ lab.LUM
    assert np.all(np.diff(row) >= -1e-9)
    p = lab.pack(_u())
    # black (Y clamped to 1e-4, x = 4) lies on the shoulder: D = Dmax tanh(4 / Dmax), above 1.8
    d0 = p["dmax"] * np.tanh(4.0 / p["dmax"])
    np.testing.assert_allclose(row[0], lab.PAPER @ lab.LUM * 10 ** -d0, rtol=0.05)  # per-channel ink: not exactly the luminance
    assert d0 > 1.8
    assert p["dmax"] > 1.8  # velvety shadows of the photogravure
    np.testing.assert_allclose(out[H // 2, -1], lab.PAPER, atol=1e-6)


def test_plate_mark():
    lab = reg.LAB["gravure"]
    grey = np.full((H * W, 3), 0.2)
    out = _print(grey, plate_mark=1.0).reshape(H, W, 3)
    margin_px = 1500.0 / (36000.0 / W)
    np.testing.assert_allclose(out[H // 2, 0], lab.PAPER, rtol=0.05)  # bare paper outside the plate
    edge = int(margin_px)
    assert out[H // 2, edge] @ lab.LUM < out[H // 2, edge + 6] @ lab.LUM  # shadow line at the plate edge
    none = _print(grey, plate_mark=0.0).reshape(H, W, 3)
    assert np.allclose(none[H // 2, 0], none[H // 2, W // 2])


def test_grain_per_kind_on_small_pixels():
    for kind, grain in ((0.0, 20.0), (1.0, 40.0), (2.0, 40.0)):
        out = _print(np.full((H * W, 3), 0.1), kind=kind, grain_um=grain, um_per_px=8.0, plate_mark=0.0)
        assert out.std(axis=0).max() > 0.005, kind
        # the grain fades out when the cells are below a pixel
        flat = _print(np.full((H * W, 3), 0.1), kind=kind, grain_um=grain, plate_mark=0.0)
        assert flat.std(axis=0).max() < 1e-9, kind


def test_warmth_and_kinds():
    lab = reg.LAB["gravure"]
    mid = np.full((H * W, 3), 0.1)
    cool = _print(mid, warmth=0.0, plate_mark=0.0).mean(axis=0)
    warm = _print(mid, warmth=1.0, plate_mark=0.0).mean(axis=0)
    assert warm[0] / warm[2] > 1.2 * cool[0] / cool[2]
    green = _print(mid, kind=2.0, warmth=0.0, plate_mark=0.0).mean(axis=0)
    assert green[1] > green[0] and green[1] > green[2]
    for k in range(3):
        assert abs(lab.pack(_u(kind=float(k)))["s"] @ lab.LUM - 3.32192809) < 1e-6


def test_every_control_acts_on_a_small_image():
    base = _print(_ramp())
    for name, value in (("kind", 2.0), ("grain_um", 40.0), ("warmth", 1.0), ("plate_mark", 1.0)):
        assert np.abs(_print(_ramp(), **{name: value}) - base).mean() > 1e-3, name
