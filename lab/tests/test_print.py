import numpy as np

from nlglab.context import Context
from nlglab.pipeline import build, prepare, run
from nlglab.sources import chart
from nlglab.spectral import illuminant


def setup(library, overrides=None):
    ill = illuminant("3200K")  # reference light of the tungsten film
    pipe = build(library, "cinemanight400", "nlg.print.cinema", overrides={"film/grain.strength": 0.0, **(overrides or {})})
    ctx = Context(illuminant=ill, illuminant_label="3200K")
    prepare(pipe, ctx)
    return pipe, ctx, ill


def test_lad_gray_prints_to_visual_neutral_density_one(library):
    pipe, ctx, _ = setup(library, {f"output/print.lookPoints.{k}": 0.0 for k in ("red", "green", "blue")})  # without film character
    pr = next(p for p in pipe.plugins if p.short == "print")
    amounts = ctx.reference_probe(np.full((1, 3), 10.0 ** ctx.film.log10_h_mid_box))
    rel = (pr.print_dyes.transmittance(amounts) @ pr.view)[0] / pr.view_white
    assert np.allclose(rel, 0.1, rtol=0.01)  # Y = 10^-1, same chromaticity as the projection light


def test_printer_points_shift_color(library):
    def gray(points):
        pipe, ctx, ill = setup(library, {"output/print.printerPoints.red": points})
        return run(pipe, chart.flat_scene(ill, 0.18, size=4), ctx).reshape(-1, 3).mean(axis=0)

    base, more_red = gray(0), gray(8)
    assert more_red[0] < base[0]  # more red printing light → more cyan in the print copy → less red on the screen
    assert abs(more_red[1] - base[1]) < abs(more_red[0] - base[0])


def test_print_has_deep_blacks(library):
    pipe, ctx, ill = setup(library)
    black = run(pipe, chart.flat_scene(ill, 0.18 / 2**6, size=4), ctx).mean()
    white = run(pipe, chart.flat_scene(ill, 0.18 * 2**4, size=4), ctx).mean()
    assert white / black > 30
