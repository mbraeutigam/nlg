"""Film "Standard" (docs/45): no color simulation, gray stays gray, color chart without cast."""

from __future__ import annotations

import numpy as np
import pytest

from nlglab import LAB_ROOT, neutral
from nlglab.context import Context, VirtualCamera
from nlglab.output import linear_srgb_to_lab
from nlglab.pipeline import build, prepare, run
from nlglab.presets import PresetLibrary
from nlglab.sources import chart
from nlglab.spectral import illuminant, white_xyz
from nlglab.upsampling import model_setup

LIB = PresetLibrary(LAB_ROOT)
# Without grain, halation and adjacency effects: colors and gray of the patches without spatial effects
QUIET = {"film/grain.strength": 0.0, "film/halation.amount": 0.0, "film/adjacency.scale": 0.0}


def render(light: str, overrides: dict | None = None, ev: float = 0.0):
    ill = illuminant(light)
    scene, boxes = chart.scene(ill)
    pipe = build(LIB, "nlg.film.standard", None, dict(QUIET, **(overrides or {})))
    ctx = Context(illuminant=ill, illuminant_label=light, camera=VirtualCamera(exposure_comp_ev=ev))
    ctx.set_geometry(scene.shape[1], scene.shape[0])
    ctx.extras["image_shape"] = scene.shape[:2]
    prepare(pipe, ctx)
    out = run(pipe, scene, ctx)
    mean = lambda img: np.array([img[y + 16 : y + s - 16, x + 16 : x + s - 16].reshape(-1, 3).mean(0)  # noqa: E731
                                 for (y, x, s) in boxes])
    return mean(out), mean(scene), ill


TONE_CONTRAST = 1.4  # toneContrast of the output "farbtreu" (lab/presets/output/farbtreu.yaml)


def truth(xyz: np.ndarray, ill: np.ndarray) -> np.ndarray:
    """Colorimetrically correct reproduction: XYZ → CAT16 to D65 → sRGB → the same tone curve (with hue preservation)."""
    _a, d65, _m = model_setup()
    return neutral.tone_keep_hue(xyz @ neutral.to_srgb(white_xyz(ill), d65, np.ones(3)).T, 0.18, 1.0, TONE_CONTRAST)


def test_default_output_is_neutral_view():
    pipe = build(LIB, "nlg.film.standard")
    assert pipe.presets["output"].id == "nlg.view.farbtreu"
    assert [p.short for p in pipe.plugins][-1] == "neutral-view"
    assert "dyes" not in [p.short for p in pipe.plugins]


@pytest.mark.parametrize("light", ["D55", "D65", "3200K", "7500K"])
@pytest.mark.parametrize("recip", [0.0, 1.0])
def test_neutral_gray_stays_gray(light, recip):
    """A spectrally flat gray series stays gray under any scene light: R = G = B to 0.5 %. With reciprocity,
    under artificial light the weakly exposed z̄ layer gets slightly more density in deep shadows (Schwarzschild
    depends on the illuminance per layer): there up to 5 %."""
    ill = illuminant(light)
    pipe = build(LIB, "nlg.film.standard", None, dict(QUIET, **{"film/reciprocity.amount": recip}))
    ctx = Context(illuminant=ill, illuminant_label=light, camera=VirtualCamera())
    ctx.set_geometry(64, 48)
    ctx.extras["image_shape"] = (48, 64)
    prepare(pipe, ctx)
    levels = np.array([0.02, 0.05, 0.18, 0.5, 0.9])
    # one uniform image per level (flat reflectance in the light color), so that no blur mixes levels
    out = np.array([run(pipe, np.broadcast_to(v * white_xyz(ill), (48, 64, 3)).copy(), ctx)[24, 32] for v in levels])
    assert np.all(out > 0)
    spread = (out.max(axis=1) - out.min(axis=1)) / out.mean(axis=1)
    assert spread[1:].max() < 0.005, spread
    assert spread[0] < (0.005 if recip == 0.0 or light != "3200K" else 0.05), spread
    assert abs(out[2].mean() - 0.18) < 0.02  # mid gray stays roughly mid gray


@pytest.mark.parametrize("light", ["D55", "6500K", "3200K"])
def test_chart_without_cast(light):
    """Gray patches of the color chart as in colorimetry (Δa*, Δb* ≤ 0.3), colors close on average."""
    import colour

    out, xyz, ill = render(light)
    ref = truth(xyz, ill)
    lab_out, lab_ref = linear_srgb_to_lab(np.clip(out, 0, None)), linear_srgb_to_lab(np.clip(ref, 0, None))
    grey = list(chart.GRAY_PATCHES)
    assert np.abs(lab_out[grey, 1:] - lab_ref[grey, 1:]).max() <= 0.3
    d = colour.delta_E(lab_out, lab_ref, method="CIE 2000")
    assert d.mean() < (1.0 if light != "3200K" else 3.0), d.mean()  # artificial light: spectral upsampling of the scene


def test_effects_change_image_but_not_balance():
    """Grain, halation and adjacency effects stay on: the image changes, the gray balance does not."""
    quiet, _xyz, _ill = render("D55")
    full, _xyz, _ill = render("D55", {"film/grain.strength": 1.0, "film/halation.amount": 1.0, "film/adjacency.scale": 1.0})
    assert np.abs(full - quiet).max() > 1e-3
    grey = list(chart.GRAY_PATCHES)[1:5]
    ratio = full[grey] / full[grey].mean(axis=1, keepdims=True)
    assert np.abs(ratio - 1.0).max() < 0.05


def test_inverse_is_monotonic_and_clamps():
    curve = np.concatenate([np.full(100, 0.1), np.linspace(0.1, 2.0, 800), np.full(124, 2.0)])
    x = neutral.invert(curve, -5.0, 1.0, np.array([0.0, 0.1, 1.0, 2.0, 3.0]))
    assert np.all(np.diff(x) >= 0)
    assert x[0] == x[1] and x[-1] == x[-2]


@pytest.mark.parametrize("light", ["D55", "3200K"])
def test_grain_without_color_noise(light):
    """Same grains in all layers (docs/45 §4): grain in the brightness, hardly any color noise, also on colors.
    Independent grains in X, Y, Z would mix into strong color noise through the matrix to sRGB."""
    from nlglab.preview import PreviewRenderer, bake

    tables = bake(LIB, "standard", illuminant=light, width_px=1440, height_px=1080)
    assert tables.manifest["modules"]["grain"]["values"]["shared"] == 1.0
    srgb_to_xyz = np.array([[0.4124, 0.3576, 0.1805], [0.2126, 0.7152, 0.0722], [0.0193, 0.1192, 0.9505]])
    for rgb in [(0.18, 0.18, 0.18), (0.4, 0.25, 0.18), (0.05, 0.1, 0.3)]:
        xyz = srgb_to_xyz @ np.array(rgb) * white_xyz(illuminant(light)) / white_xyz(illuminant("D65"))
        scene = np.broadcast_to(xyz, (192, 192, 3)).copy()
        out = PreviewRenderer(tables).render(scene, settings={"grain.strength": 3.0, "adjacency.strength": 0.0, "halation.strength": 0.0})
        lab = linear_srgb_to_lab(np.clip(out, 0, None).reshape(-1, 3))
        assert lab[:, 0].std() > 0.15  # grain visible
        assert lab[:, 1].std() < 0.25 and lab[:, 2].std() < 0.25, lab.std(axis=0)
    # exact path: the same fluctuation in all layers
    pipe = build(LIB, "nlg.film.standard", None, {"film/halation.amount": 0.0, "film/adjacency.scale": 0.0})
    ctx = Context(illuminant=illuminant(light), illuminant_label=light, camera=VirtualCamera())
    ctx.set_geometry(128, 128)
    ctx.extras["image_shape"] = (128, 128)
    prepare(pipe, ctx)
    grain = next(p for p in pipe.plugins if p.short == "grain")
    dens = np.full((128, 128, 3), 0.8) + np.array([0.0, 0.01, 0.03])
    out = grain.apply(dens, ctx)
    assert np.allclose(out - dens, (out - dens)[..., 1:2], atol=1e-12)
