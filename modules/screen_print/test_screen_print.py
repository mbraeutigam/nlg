"""Lab test of the screen print (modules/screen_print/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 60, 480


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _u(**over):
    u = {"amount": 1.0, "inks": 2.0, "hue_first": 45.0, "hue_second": 205.0, "hue_third": 350.0, "register_um": 0.0,
         "softness": 0.02, "um_per_px": 36000.0 / W, "width": W, "height": H, "state": {}, "frame": 1}
    u.update(over)
    return u


def _print(scene_y, out, **over):
    """scene.light on a grey scene with luminance scene_y (H, W), then aging.color on the output out (H, W, 3)."""
    lab = reg.LAB["screen_print"]
    p, px = _grid()
    scene = np.repeat(scene_y[..., None], 3, axis=2)
    u = _u(scene=scene, **over)
    assert lab.scene_light(scene, {"p": p, "px": px}, u) is scene  # the light stays unchanged
    return lab.aging_color(out.reshape(-1, 3), {"px": px.reshape(-1, 2)}, u).reshape(H, W, 3)


def test_off_is_identity():
    c = np.full((H * W, 3), 0.3, np.float32)
    _, px = _grid()
    assert reg.LAB["screen_print"].aging_color(c, {"px": px.reshape(-1, 2)}, _u(amount=0.0)) is c
    assert np.array_equal(reg.apply_hook("aging.color", c, {"px": px.reshape(-1, 2)},
                                         {"um_per_px": 300.0, "width": W, "height": H}), c)


def test_tone_steps_and_inks():
    lab = reg.LAB["screen_print"]
    pk = lab.pack(_u())
    ramp = np.linspace(0.0, 1.0, W)[None, :].repeat(H, axis=0)
    out = _print(ramp, np.repeat(ramp[..., None], 3, axis=2))
    row = out[H // 2]
    # highlights: paper; midtones: ink 1; shadows: ink 2 on top (nearly opaque)
    np.testing.assert_allclose(row[-1], lab.PAPER, atol=1e-9)
    mid = row[int(0.25 * W)]  # Y 0.25: L* 57, between the thresholds 0.33 and 0.67
    assert np.abs(mid - pk["ink"][0]).max() < 0.15 * pk["ink"][0].max() + 0.02
    dark = row[2]
    assert np.abs(dark - pk["ink"][1]).max() < 0.15  # ink 2 is nearly opaque: a little of ink 1 shows
    # hard steps: almost every pixel is close to paper, ink 1 or ink 2 over ink 1 (only edges and mottle in between)
    levels = np.array([lab.PAPER, row[int(0.25 * W)], row[2]])
    near = np.abs(row[:, None, :] - levels[None]).max(axis=2).min(axis=1) < 0.06
    assert near.mean() > 0.9
    # the light ink is light, the last one dark
    assert pk["ink"][0] @ lab.LUM > 3 * pk["ink"][1] @ lab.LUM
    pk3 = lab.pack(_u(inks=3.0))
    assert pk3["n"] == 3 and np.all(np.diff(pk3["ink"] @ lab.LUM) < 0)
    np.testing.assert_allclose(pk3["t"], [0.75, 0.5, 0.25])


def test_hues():
    lab = reg.LAB["screen_print"]
    red, green, blue = lab.hsl_linear(0.0, 0.5), lab.hsl_linear(120.0, 0.5), lab.hsl_linear(240.0, 0.5)
    assert red[0] > 5 * red[1] and green[1] > 5 * green[0] and blue[2] > 5 * blue[1]
    np.testing.assert_allclose(lab.hsl_linear(360.0, 0.4), lab.hsl_linear(0.0, 0.4))


def test_register_shifts_the_dark_stencil():
    # a dark square on white: the dark stencil (ink 2) moves by the register error, ink 1 stays
    y = np.ones((H, W))
    y[20:40, 160:320] = 0.01
    out_img = np.repeat(y[..., None], 3, axis=2)
    lab = reg.LAB["screen_print"]
    shift_px = 4
    reg_um = shift_px * (36000.0 / W) / 0.8  # x component 0.8 · register
    a = _print(y, out_img)
    b = _print(y, out_img, register_um=reg_um)
    lim = 0.5 * float(lab.pack(_u())["ink"][0] @ lab.LUM)  # darker than half of ink 1: ink 2 is there
    dark_a = a @ lab.LUM < lim
    dark_b = b @ lab.LUM < lim
    cols_a = np.where(dark_a.any(axis=0))[0]
    cols_b = np.where(dark_b.any(axis=0))[0]
    assert cols_b[0] - cols_a[0] in (shift_px - 1, shift_px, shift_px + 1)
    # where the dark stencil left the square, ink 1 (or paper) shows: a gap typical of screen prints
    assert not np.allclose(a, b)


def test_without_scene_light_no_register_error():
    lab = reg.LAB["screen_print"]
    _, px = _grid()
    c = np.full((H * W, 3), 0.05)
    o = lab.aging_color(c, {"px": px.reshape(-1, 2)}, _u(register_um=300.0))
    assert np.all(np.isfinite(o))
