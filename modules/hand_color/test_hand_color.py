"""Lab test of the hand colouring (modules/hand_color/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 128, 192
RED_XYZ = np.array([0.4124, 0.2126, 0.0193]) * 0.5  # linear sRGB (0.5, 0, 0)


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _scene():
    """Grey scene (Y 0.4, D65) with a red square in the middle (48 px, 9 mm on the film)."""
    s = np.tile(np.array([0.9505, 1.0, 1.089]) * 0.4, (H, W, 1))
    s[H // 2 - 24:H // 2 + 24, W // 2 - 24:W // 2 + 24] = RED_XYZ
    return s


def _u(**over):
    u = {"amount": 1.0, "saturation": 0.3, "bleed_mm": 1.0, "um_per_px": 36000.0 / W, "width": W, "height": H,
         "state": {}, "frame": 1}
    u.update(over)
    return u


def _color(out, **over):
    """scene.light on the test scene, then print.color on the grey print out (H, W) (neutral)."""
    lab = reg.LAB["hand_color"]
    p, px = _grid()
    scene = _scene()
    u = _u(scene=scene, **over)
    assert lab.scene_light(scene, {"p": p, "px": px}, u) is scene  # the light stays unchanged
    c = np.repeat(np.asarray(out, np.float64).reshape(-1, 1), 3, axis=1)
    return lab.print_color(c, {"px": px.reshape(-1, 2)}, u).reshape(H, W, 3)


def test_off_is_identity():
    c = np.full((H * W, 3), 0.3, np.float32)
    _, px = _grid()
    assert reg.LAB["hand_color"].print_color(c, {"px": px.reshape(-1, 2)}, _u(amount=0.0)) is c
    assert np.array_equal(reg.apply_hook("print.color", c, {"px": px.reshape(-1, 2)},
                                         {"um_per_px": 300.0, "width": W, "height": H}), c)


def test_paint_follows_the_scene_colour():
    out = _color(np.full((H, W), 0.6), saturation=1.0, bleed_mm=0.0)
    mid = out[H // 2, W // 2]
    assert mid[0] > 0.55 and mid[1] < 0.1 and mid[2] < 0.1  # red subject: red glaze over the light print
    np.testing.assert_allclose(out[5, 5], [0.6, 0.6, 0.6], atol=1e-4)  # grey surroundings: colourless (D65 ≈ sRGB white)
    # strong low-pass: the colour fades in over the grid, not at the pixel edge of the square
    row = out[H // 2, :, 1]
    edge = W // 2 - 24
    assert 0.02 < row[edge] < 0.58


def test_glaze_tints_light_parts_and_spares_the_shadows():
    ramp = np.tile(np.linspace(0.0, 1.0, W), (H, 1))
    out = _color(ramp, saturation=1.0, bleed_mm=0.0)
    lab = reg.LAB["hand_color"]
    dark = out[H // 2, :int(lab.SURFACE * W)]  # Y below the surface reflection: neutral
    np.testing.assert_allclose(dark[:, 0], dark[:, 1], atol=1e-9)
    light = out[H // 2, W // 2 + 10]
    assert light[0] > 3 * light[1]  # light part over the red subject: tinted


def test_saturation_scales_the_paint_density():
    grey = np.full((H, W), 0.6)
    full = _color(grey, saturation=1.0, bleed_mm=0.0)[H // 2, W // 2]
    half = _color(grey, saturation=0.5, bleed_mm=0.0)[H // 2, W // 2]
    none = _color(grey, saturation=0.0, bleed_mm=0.0)[H // 2, W // 2]
    np.testing.assert_allclose(none, [0.6, 0.6, 0.6], atol=1e-12)
    w = 1.0 - reg.LAB["hand_color"].SURFACE / 0.6  # glaze weight at Y 0.6

    def paint(o):
        return 1.0 + (o / 0.6 - 1.0) / w

    np.testing.assert_allclose(paint(half), np.sqrt(paint(full)), rtol=1e-9)  # Beer–Lambert: T = T0^saturation


def test_every_control_acts_on_a_small_image():
    grey = np.full((H, W), 0.6)
    base = _color(grey)
    for k, v in (("saturation", 1.0), ("bleed_mm", 3.0), ("amount", 0.5)):
        assert np.abs(_color(grey, **{k: v}) - base).mean() > 1e-3, k
