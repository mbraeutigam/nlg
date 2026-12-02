import numpy as np

from nlglab.output import linear_srgb_to_lab
from nlglab.spectral import WL


NO_LOOK = {"output/scan.look.tint.c": 0.0, "output/scan.look.tint.m": 0.0, "output/scan.look.tint.y": 0.0}


def test_gray_card_is_neutral_mid_gray_under_reference_light(render_gray):
    """Calibration: without the base tone of the scan look, the gray card is neutral 18 %."""
    rgb = render_gray("D55", 0.0, overrides=NO_LOOK)
    # Residual cast of the table: red ≈ 0.184 (before the fixed spectral shape 0.1838)
    assert np.allclose(rgb, 0.18, atol=0.005)


def test_scan_look_tint_and_saturation(render_gray):
    """Scan look (docs/02 §2.7): base tone tints the gray as specified, saturation and contrast leave it neutral."""
    warm = linear_srgb_to_lab(render_gray("D55", 0.0, overrides={**NO_LOOK, "output/scan.look.tint.y": 10.0}))
    assert warm[2] > 3  # yellow added
    rgb = render_gray("D55", 0.0, overrides={**NO_LOOK, "output/scan.look.saturation": 1.5, "output/scan.look.contrast": 1.2})
    lab = linear_srgb_to_lab(rgb)
    assert abs(lab[0] - 49.5) < 1.5 and np.hypot(lab[1], lab[2]) < 2.0  # mid gray, hardly colorful
    # color gets stronger with saturation
    sat = lambda s: np.hypot(*linear_srgb_to_lab(render_gray("D55", 0.0, reflectance=np.interp(WL, [380, 560, 600, 780], [0.08, 0.08, 0.5, 0.6]),
                                                             overrides={**NO_LOOK, "output/scan.look.saturation": s}))[1:])
    assert sat(1.4) > sat(1.0) * 1.15 > sat(0.7) * 1.15


def test_tungsten_light_gives_warm_cast(render_gray):
    """Film does no white balance: daylight film under an incandescent lamp turns warm."""
    lab = linear_srgb_to_lab(render_gray("A", 0.0))
    assert lab[2] > 15  # clearly yellow/orange
    assert lab[1] > 0


def test_lab_auto_color_removes_cast(render_gray):
    rgb = render_gray("A", 0.0, overrides={"output/scan.grayBalance": "integrate-to-gray"})
    lab = linear_srgb_to_lab(rgb)
    assert np.hypot(lab[1], lab[2]) < 1.0


def test_exposure_series_is_monotonic(render_gray):
    y = [render_gray("D55", ev)[1] for ev in (-3, -2, -1, 0, 1, 2, 3, 4)]
    assert np.all(np.diff(y) > 0)


def test_filtration_direction(render_gray):
    """Adding yellow removes a yellow cast: blue gets brighter."""
    base = render_gray("D55", 0.0)
    more_y = render_gray("D55", 0.0, overrides={"output/scan.filtration.y": 20})
    assert more_y[2] > base[2]


def test_develop_contrast_visible_after_scan(render_gray):
    """The scanner calibrates to standard processing: development contrast stays in the image.
    Development contrast acts from fog upward (like N+1/N+2 in the zone system): midtones get denser, shadows hardly."""
    span = lambda ov: render_gray("D55", 0.0, overrides=ov)[1] / render_gray("D55", -2.0, overrides=ov)[1]
    assert span({"film/develop.contrast": 1.3}) > span(None) * 1.1


def test_push_visible_after_scan(render_gray):
    normal = render_gray("D55", 0.0, film="warm800")
    pushed = render_gray("D55", 0.0, film="warm800", overrides={"film/develop.pushPull": 1})
    assert pushed[1] > normal[1] * 1.05  # pushed and exposed normally: denser → brighter after the inversion


def test_long_exposure_darkens_after_scan(library):
    from nlglab.context import Context, VirtualCamera
    from nlglab.pipeline import build, prepare, run
    from nlglab.sources import chart
    from nlglab.spectral import illuminant

    def gray(shutter):
        ill = illuminant("D55")
        pipe = build(library, "bwneutral400")
        ctx = Context(illuminant=ill, illuminant_label="D55", camera=VirtualCamera(shutter_s=shutter))
        prepare(pipe, ctx)
        return run(pipe, chart.flat_scene(ill, 0.18, size=4), ctx).mean()

    assert gray(30.0) < 0.6 * gray(1 / 125)  # > 2 stops of loss according to the datasheet


def test_bright_saturated_lights_are_continuous(library):
    """Brighter saturated colors than any reflectance (LEDs, neon): exposure continuous, no metamer jumps."""
    from nlglab.context import Context
    from nlglab.pipeline import build, prepare
    from nlglab.spectral import colour, illuminant

    ill = illuminant("D55")
    pipe = build(library, "warm400")
    ctx = Context(illuminant=ill, illuminant_label="D55")
    prepare(pipe, ctx)
    fe = pipe.plugins[0]
    srgb = np.asarray(colour.RGB_COLOURSPACES["sRGB"].matrix_RGB_to_XYZ)
    t = np.linspace(0, 1, 61)
    for target in ([0.9, 0.1, 0.03], [0.05, 0.1, 0.95]):
        rgb = ((1 - t)[:, None] * 0.3 + t[:, None] * np.array(target)) * 4.0
        log_h = np.log10(fe.apply((rgb @ srgb.T).reshape(-1, 1, 3), ctx).reshape(-1, 3))
        assert np.abs(np.diff(log_h, 2, axis=0)).max() < 0.02
