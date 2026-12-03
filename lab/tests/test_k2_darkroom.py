"""Creative blocks K2, darkroom (docs/13 §6): dodge and burn."""

from __future__ import annotations

import numpy as np
import pytest

from nlglab import LAB_ROOT
from nlglab.context import Context
from nlglab.output import linear_srgb_to_lab
from nlglab.pipeline import build, prepare, run
from nlglab.presets import PresetLibrary
from nlglab.preview import PreviewRenderer, bake, exact_pipeline
from nlglab.sources import chart
from nlglab.spectral import illuminant

from helpers import delta_e

LIB = PresetLibrary(LAB_ROOT)
NO_GRAIN = {"film/grain.strength": 0.0}
# Stroke across the whole image (radius larger than the format): acts the same everywhere
FULL = [{"points": [[0.0, 0.0]], "radiusMm": 60.0, "edgeMm": 1.0, "ev": 1.0}]


def render(film, extras=None, ov=None, light="D55", scene=None):
    ill = illuminant(light)
    scene = chart.scene(ill)[0] if scene is None else scene
    pipe = build(LIB, film, overrides=dict(NO_GRAIN, **(ov or {})), extras=extras)
    ctx = Context(illuminant=ill, illuminant_label=light)
    prepare(pipe, ctx)
    return run(pipe, scene, ctx)


def test_empty_dodge_is_identity():
    base = render("warm400")
    same = render("warm400", {"darkroom": ["pinsel"]})
    assert np.allclose(base, same, atol=1e-12)


def test_burn_one_stop_equals_scan_one_stop_darker():
    burned = render("warm400", {"darkroom": ["pinsel"]}, {"darkroom/dodge-burn.strokes": FULL})
    darker = render("warm400", ov={"output/scan.brightnessEv": -1.0})
    assert np.allclose(burned, darker, atol=1e-9)


def test_burn_one_stop_equals_more_printer_light():
    burned = render("cinemanight400", {"darkroom": ["pinsel"]}, {"darkroom/dodge-burn.strokes": FULL}, light="3200K")
    pts = np.log10(2.0) / 0.025
    lights = render("cinemanight400", ov={f"output/print.printerPoints.{k}": pts for k in ("red", "green", "blue")}, light="3200K")
    # Printing lights also shift the white point of the projection (clearest spot of the print copy) slightly, a local
    # burn does not; hence 1 % margin (Cinema Night 400: 0.57 % in the brightest highlights, depending on the curve).
    assert np.allclose(burned, lights, rtol=1e-2, atol=1e-6)


def test_edge_burn_darkens_edges_only():
    out = render("warm400", {"darkroom": ["rand-nachbelichten"]})
    base = render("warm400")
    y = (out @ np.array([0.2126, 0.7152, 0.0722])) / np.maximum(base @ np.array([0.2126, 0.7152, 0.0722]), 1e-9)
    h, w = y.shape
    assert y[h // 2, w // 2] == pytest.approx(1.0, abs=1e-9) and y[1, 1] < 0.8


def test_stroke_mask_is_resolution_independent():
    from nlglab import masks

    stroke = dict(points=[[-5.0, 0.0], [5.0, 3.0]], radius_mm=2.0, edge_mm=1.5)
    a = masks.stroke(120, 180, 200.0, **stroke)
    b = masks.stroke(240, 360, 100.0, **stroke)
    assert np.abs(b.reshape(120, 2, 180, 2).mean(axis=(1, 3)) - a).max() < 0.08


@pytest.mark.parametrize("film,light,points", [("warm400", "D55", 0.0), ("cinemanight400", "3200K", 6.0)])
def test_preview_matches_exact(film, light, points):
    ill = illuminant(light)
    scene, _ = chart.scene(ill)
    ex = {"darkroom": ["rand-nachbelichten"]}
    tables = bake(LIB, film, extras=ex, illuminant=light, width_px=scene.shape[1], height_px=scene.shape[0])
    extra = dict(NO_GRAIN)
    if points:
        extra.update({f"output/print.printerPoints.{k}": points for k in ("red", "green", "blue")})
    pipe, ctx = exact_pipeline(LIB, tables, extra=extra)
    prepare(pipe, ctx)
    ref = run(pipe, scene, ctx)
    kw = {f"core.printer_points_{i}": points for i in range(3)} if points else {}
    out = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0, **kw})
    d = delta_e(ref, out)
    assert d.mean() <= 0.5, d.mean()


# --- Black-and-white paper (13, §6.1) -------------------------------------------------------------------------


def paper_lab(film="bwneutral400", output="baryta-glossy", ov=None, extras=None):
    ill = illuminant("D55")
    scene, boxes = chart.scene(ill)
    pipe = build(LIB, film, output, dict(NO_GRAIN, **(ov or {})), extras=extras)
    ctx = Context(illuminant=ill, illuminant_label="D55")
    prepare(pipe, ctx)
    return linear_srgb_to_lab(chart.patch_means(run(pipe, scene, ctx), boxes))


def contrast(lab):
    return lab[19, 0] - lab[22, 0]  # light gray − dark gray


def test_paper_grade_raises_contrast_keeps_gray():
    labs = [paper_lab(ov={"output/paper-bw.grade": g}) for g in (-1, 2, 5)]
    assert contrast(labs[0]) < contrast(labs[1]) < contrast(labs[2])
    assert max(abs(l[21, 0] - labs[1][21, 0]) for l in labs) < 3.0  # automatic mode keeps the gray card


def test_split_grade_base_equals_grade_two_and_hard_time_deepens_shadows():
    g2 = paper_lab(ov={"output/paper-bw.grade": 2})
    split = paper_lab(ov={"output/paper-bw.split": True})
    assert np.allclose(g2, split, atol=1e-6)
    more_hard = paper_lab(ov={"output/paper-bw.split": True, "output/paper-bw.hardEv": 0.0})
    assert more_hard[22, 0] < split[22, 0] - 2  # more hard exposure: shadows darker


def test_color_negative_prints_flatter_and_condenser_harder():
    assert contrast(paper_lab("warm400")) < contrast(paper_lab("bwneutral400"))
    assert contrast(paper_lab(output="rc-glossy-condenser")) > contrast(paper_lab())


def test_paper_tone_and_surface():
    neutral, warm, matt = paper_lab(), paper_lab(output="baryta-warm"), paper_lab(output="baryta-matte")
    assert np.hypot(neutral[21, 1], neutral[21, 2]) < 0.5
    assert warm[21, 2] > 5.0  # warm image tone
    assert matt[23, 0] > neutral[23, 0] + 3  # matte surface: flatter black


@pytest.mark.parametrize("film,output,extras", [("bwneutral400", "baryta-glossy", None), ("warm400", "baryta-warm", None),
                                                 ("bwneutral400", "rc-glossy-condenser", {"darkroom": ["rand-nachbelichten"]})])
def test_paper_preview_matches_exact(film, output, extras):
    ill = illuminant("D55")
    scene, _ = chart.scene(ill)
    tables = bake(LIB, film, output, extras=extras, width_px=scene.shape[1], height_px=scene.shape[0])
    pipe, ctx = exact_pipeline(LIB, tables, extra=NO_GRAIN)
    prepare(pipe, ctx)
    ref = run(pipe, scene, ctx)
    out = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0})
    d = delta_e(ref, out)
    assert d.mean() <= 0.5, d.mean()


# --- Toning (13, §6.3) -------------------------------------------------------------------------------------


def chroma_at(lab, i):
    return np.hypot(lab[i, 1], lab[i, 2])


def test_toning_zero_strength_is_identity():
    base = paper_lab()
    zero = paper_lab(extras={"darkroom": ["selen"]}, ov={"darkroom/toning.strength": 0.0})
    assert np.allclose(base, zero, atol=1e-9)


def test_selenium_tones_shadows_first_and_deepens_black():
    base, sel = paper_lab(), paper_lab(extras={"darkroom": ["selen"]})
    assert chroma_at(sel, 22) > chroma_at(sel, 19) + 1.0  # dark gray toned more strongly than light gray
    assert sel[23, 0] < base[23, 0]  # D-max rises


def test_partial_sepia_tones_highlights_first():
    sep = paper_lab(extras={"darkroom": ["sepia-teil"]})
    assert chroma_at(sep, 19) > 3.0 and chroma_at(sep, 23) < 1.0  # brown highlights, black shadows
    assert sep[19, 2] > 0  # yellow-brown


def test_iron_blue_is_blue():
    blue = paper_lab(extras={"darkroom": ["eisenblau"]})
    assert blue[21, 2] < -15


def test_toning_needs_paper():
    with pytest.raises(ValueError):
        build(LIB, "bwneutral400", extras={"darkroom": ["selen"]})  # scan: no paper density


@pytest.mark.parametrize("toner", ["selen", "sepia-teil", "eisenblau"])
def test_toning_preview_matches_exact(toner):
    ill = illuminant("D55")
    scene, _ = chart.scene(ill)
    tables = bake(LIB, "bwneutral400", "baryta-glossy", extras={"darkroom": [toner]}, width_px=scene.shape[1], height_px=scene.shape[0])
    pipe, ctx = exact_pipeline(LIB, tables, extra=NO_GRAIN)
    prepare(pipe, ctx)
    ref = run(pipe, scene, ctx)
    out = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0})
    d = delta_e(ref, out)
    assert d.mean() <= 0.5, d.mean()


# --- Sabattier (13, §6.4) ----------------------------------------------------------------------------------


def test_paper_sabattier_greys_highlights_keeps_shadows():
    base = paper_lab()
    sab = paper_lab(extras={"darkroom": ["sabattier-papier"]})
    assert sab[18, 0] < base[18, 0] - 10  # highlights turn gray (partial reversal)
    assert abs(sab[23, 0] - base[23, 0]) < 1.0  # black stays


def test_film_sabattier_lifts_shadows_and_marks_status():
    ill = illuminant("D55")
    scene, boxes = chart.scene(ill)

    def go(ev):
        pipe = build(LIB, "bwneutral400", None, dict(NO_GRAIN, **{"darkroom/second-exposure.strengthEv": ev}),
                     extras={"darkroom": ["sabattier-film"]})
        ctx = Context(illuminant=ill, illuminant_label="D55")
        prepare(pipe, ctx)
        return pipe, linear_srgb_to_lab(chart.patch_means(run(pipe, scene, ctx), boxes))

    pipe, weak = go(-3.0)
    _, strong = go(0.0)
    assert strong[23, 0] > weak[23, 0] + 10  # stronger flash: shadows of the positive brighter (negative denser)
    assert "Sabattier" in pipe.status_label


def test_mackie_lines_at_edges():
    from nlglab.effects.sabattier import mackie

    d1 = np.zeros((40, 40))
    d1[:, 20:] = 1.0  # dense right half
    d2 = np.full_like(d1, 0.5)
    out = mackie(d2, d1, 5.0, 3.0)
    assert out[20, 18] < 0.3 and out[20, 5] == pytest.approx(0.5)  # line only next to the edge, on the thin side


@pytest.mark.parametrize("order", [["sabattier-film", "sabattier-papier"], ["sabattier-papier", "sabattier-film"]])
def test_sabattier_both_in_chain_keeps_paper(order):
    # Exact path (preview.bake): film and paper Sabattier in the chain → only sabattier_paper selected in the manifest
    # (exclusive, module_bake.exclusive_keep), with the same baked values as alone
    alone = bake(LIB, "bwneutral400", "baryta-glossy", extras={"darkroom": ["sabattier-papier"]}, width_px=64, height_px=48)
    both = bake(LIB, "bwneutral400", "baryta-glossy", extras={"darkroom": order}, width_px=64, height_px=48)
    assert "sabattier_film" not in both.manifest["modules"]
    assert both.manifest["modules"]["sabattier_paper"] == alone.manifest["modules"]["sabattier_paper"]
    assert both.manifest["modules"]["sabattier_paper"]["selected"] is True


@pytest.mark.parametrize("film,output,preset", [("bwneutral400", None, "sabattier-film"), ("warm400", None, "sabattier-film"),
                                                ("bwneutral400", "baryta-glossy", "sabattier-papier")])
def test_sabattier_preview_matches_exact(film, output, preset):
    ill = illuminant("D55")
    scene, _ = chart.scene(ill)
    tables = bake(LIB, film, output, extras={"darkroom": [preset]}, width_px=scene.shape[1], height_px=scene.shape[0])
    pipe, ctx = exact_pipeline(LIB, tables, extra=NO_GRAIN)
    prepare(pipe, ctx)
    ref = run(pipe, scene, ctx)
    out = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0})
    d = delta_e(ref, out)
    assert d.mean() <= 0.5, d.mean()
