"""Color print on color print paper (nlg.op.paper-color + nlg.op.reflection, print glossy/satin matte)."""
import numpy as np

from nlglab.context import Context
from nlglab.pack import OUTPUTS_BY_TYPE
from nlglab.pipeline import build, prepare, run
from nlglab.preview import plugin_map
from nlglab.sources import chart
from nlglab.spectral import illuminant


def setup(library, output="nlg.print.abzug-glanz", overrides=None):
    ill = illuminant("D55")
    pipe = build(library, "warm400", output, overrides={"film/grain.strength": 0.0, **(overrides or {})})
    ctx = Context(illuminant=ill, illuminant_label="D55")
    prepare(pipe, ctx)
    return pipe, ctx, ill


def test_gray_card_prints_to_its_own_reflectance(library):
    pipe, ctx, _ = setup(library)
    pc = plugin_map(pipe)["print"]
    assert pc.short == "paper-color"
    negative = ctx.reference_probe(np.full((1, 3), 10.0 ** ctx.film.log10_h_mid_box))  # probe ends at the negative
    amounts = pc.apply(negative[:, None, :], ctx)[:, 0, :]
    rel = (pc.print_dyes.transmittance(amounts) @ pc.view)[0] / pc.view_white
    assert np.allclose(rel, 10.0 ** -0.74, rtol=0.01)  # visual neutral, 18 % reflectance under D50


def test_paper_white_and_black_from_datasheet(library):
    pipe, ctx, _ = setup(library)
    pc = plugin_map(pipe)["print"]
    # D-min of the characteristic curves ≈ 0.08–0.11 (Status A): paper white; D-max 2.4–2.8 as dye amounts > 2
    white = 10.0 ** -pc.print_dyes.base
    assert 0.7 < white.mean() < 0.9
    amount_max = np.array([t[:, 1].max() for t in pc.tables])  # dye amounts of the layer curves
    assert np.all(amount_max > 2.0)


def test_print_is_neutral_and_has_paper_contrast(library):
    pipe, ctx, ill = setup(library)
    gray = run(pipe, chart.flat_scene(ill, 0.18, size=4), ctx).reshape(-1, 3).mean(axis=0)
    assert np.ptp(gray) / gray.mean() < 0.08  # gray card stays neutral
    black = run(pipe, chart.flat_scene(ill, 0.18 / 2**5, size=4), ctx).mean()
    white = run(pipe, chart.flat_scene(ill, 0.18 * 2**3, size=4), ctx).mean()
    assert 30 < white / black < 200  # reflected light: glossy reflection limits the black


def test_matte_surface_lifts_black(library):
    def black(output):
        pipe, ctx, ill = setup(library, output)
        return run(pipe, chart.flat_scene(ill, 0.18 / 2**6, size=4), ctx).mean()

    assert black("nlg.print.abzug-seidenmatt") > black("nlg.print.abzug-glanz")


def test_printer_points_shift_color(library):
    def gray(points):
        pipe, ctx, ill = setup(library, overrides={"output/print.printerPoints.red": points})
        return run(pipe, chart.flat_scene(ill, 0.18, size=4), ctx).reshape(-1, 3).mean(axis=0)

    base, more_red = gray(0), gray(8)
    assert more_red[0] < base[0]  # more red light → more cyan in the print → less red


def test_paper_is_offered_for_negatives_only():
    assert "nlg.print.abzug-glanz" in OUTPUTS_BY_TYPE["color-negative"]
    assert "nlg.print.abzug-glanz" not in OUTPUTS_BY_TYPE["reversal"]
    assert "nlg.print.abzug-glanz" not in OUTPUTS_BY_TYPE["bw"]
