"""Lab test of the gum print (modules/gum_print/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 128, 192


def _px():
    yy, xx = np.mgrid[0:H, 0:W]
    return np.stack([xx + 0.5, yy + 0.5], axis=-1).reshape(-1, 2)


def _u(**over):
    u = {"amount": 1.0, "kind": 0.0, "coats": 2.0, "pigment": 20.0, "brush": 0.5, "angle_deg": 30.0,
         "um_per_px": 36000.0 / W, "width": W, "height": H}
    u.update(over)
    return u


def _ramp():
    y = np.tile(np.linspace(0.0, 1.0, W), H)
    return np.repeat(y[:, None], 3, axis=1)


def _print(c, **over):
    return reg.LAB["gum_print"].print_color(c, {"px": _px()}, _u(**over))


def test_off_is_identity():
    c = np.full((H * W, 3), 0.3, np.float32)
    assert reg.LAB["gum_print"].print_color(c, {"px": _px()}, _u(amount=0.0)) is c
    assert np.array_equal(reg.apply_hook("print.color", c, {"px": _px()},
                                         {"um_per_px": 300.0, "width": W, "height": H}), c)


def test_short_scale_with_steps():
    lab = reg.LAB["gum_print"]
    out = _print(_ramp(), brush=0.0).reshape(H, W, 3)
    row = out[H // 2] @ lab.LUM
    # highlights are bare paper, shadows carry both coats, the scale falls monotonically
    np.testing.assert_allclose(out[H // 2, -1], lab.PAPER, atol=1e-6)
    assert row[0] < 0.1 * row[-1]
    assert np.all(np.diff(row) >= -1e-9)
    # without brush marks every row is the same
    assert np.allclose(out[0], out[-1])


def test_pigment_hue():
    lab = reg.LAB["gum_print"]
    mid = np.full((H * W, 3), 0.05)
    red = _print(mid, pigment=0.0, brush=0.0).mean(axis=0)
    blue = _print(mid, pigment=240.0, brush=0.0).mean(axis=0)
    assert red[0] > 1.5 * red[2] and blue[2] > 1.5 * blue[0]
    assert np.all(lab.pack(_u(pigment=360.0))["lt"] == lab.pack(_u(pigment=0.0))["lt"])


def test_every_control_acts_on_a_small_image():
    base = _print(_ramp())
    for name, value in (("kind", 1.0), ("coats", 3.0), ("pigment", 200.0), ("brush", 1.0), ("angle_deg", 120.0)):
        assert np.abs(_print(_ramp(), **{name: value}) - base).mean() > 1e-3, name


def test_brush_marks_follow_the_angle():
    lab = reg.LAB["gum_print"]
    grey = np.full((H * W, 3), 0.18)
    for angle, axis in ((0.0, 1), (90.0, 0)):
        img = _print(grey, brush=1.0, angle_deg=angle).reshape(H, W, 3) @ lab.LUM
        # along the strokes the image changes less than across them
        along = np.abs(np.diff(img, axis=axis)).mean()
        across = np.abs(np.diff(img, axis=1 - axis)).mean()
        assert along < 0.5 * across, angle


def test_bromoil_is_one_continuous_layer():
    lab = reg.LAB["gum_print"]
    p = lab.pack(_u(kind=1.0, coats=3.0))
    assert p["bromoil"] and p["n"] == 1
    out = _print(_ramp(), kind=1.0, brush=0.0, um_per_px=5.0).reshape(H, W, 3) @ lab.LUM
    # ink grain at 5 µm per pixel: neighbouring pixels differ in the midtones
    assert np.abs(np.diff(out[:, W // 2])).mean() > 1e-3


def test_carbon_is_continuous_deep_and_smooth():
    lab = reg.LAB["gum_print"]
    p = lab.pack(_u(kind=2.0, coats=3.0, brush=1.0))
    assert p["carbon"] and not p["bromoil"] and p["n"] == 1 and p["brush"] == 0.0
    assert not lab.pack(_u(kind=1.5))["carbon"] and lab.pack(_u(kind=1.5))["bromoil"]
    out = _print(_ramp(), kind=2.0, brush=1.0).reshape(H, W, 3)
    row = out[H // 2] @ lab.LUM
    assert np.allclose(out[0], out[-1])  # smooth transfer: no brush marks
    d = np.diff(row[W // 8:])
    assert np.all(d > 0.0)  # continuous tones (no steps)
    gum = _print(_ramp(), brush=0.0).reshape(H, W, 3)[H // 2] @ lab.LUM
    black = _print(np.full((H * W, 3), 1e-4), kind=2.0).mean(axis=0) @ lab.LUM
    deeper = _print(np.full((H * W, 3), 1e-4), kind=2.0, coats=3.0).mean(axis=0) @ lab.LUM
    assert deeper < 0.5 * black  # multiple carbon: further tissues deepen the shadows
    assert -np.log10(black / (lab.PAPER @ lab.LUM)) > 2.0 > -np.log10(gum.min() / (lab.PAPER @ lab.LUM))  # deep blacks
