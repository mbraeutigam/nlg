"""Lab test of the lateral chromatic aberration (modules/lateral_ca/lab.py, via the generated registry nlglab.gen.modules)
and of the computation in ca.py (docs/33 §3.1): dispersion shapes, kernels per layer, approximation against the
per-wavelength computation (formerly lab/tests/test_lateral_ca.py)."""

import numpy as np
import pytest

from nlglab import LAB_ROOT
from nlglab.gen import modules as reg
from nlglab.presets import PresetLibrary
from nlglab.preview import PreviewRenderer, bake
from nlglab.spectral import illuminant, white_xyz

ca = reg.lab_module("lateral_ca").ca  # helper file ca.py in the module folder (nlg_modules.lateral_ca.ca)

W, H = 120, 80
D65 = np.array([0.9505, 1.0, 1.089])


def _weights():
    # Light source × sensitivity per layer (81 × 3): Gaussian curves at 610, 545 and 450 nm (like ca_kernels without tables)
    wl = ca.WL[:, None]
    return np.exp(-0.5 * ((wl - np.array([610.0, 545.0, 450.0])) / 30.0) ** 2)


def _scene():
    # Checkerboard of 10-px squares: edges everywhere, also at the border (where the lateral CA is strongest)
    yy, xx = np.mgrid[0:H, 0:W]
    return ((0.05 + 0.85 * (((xx // 10) + (yy // 10)) % 2))[..., None] * D65).astype(np.float32)


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return {"p": px / [W, H], "px": px, "layers": 3}


def _u(scene, **over):
    u = {"strength": 0.0, "center": 0.0, "color_inner": 0.75, "color_outer": 0.66, "type": 0.0, "profile": 1.0,
         "width": W, "height": H, "scene": scene,
         "manifest": {"exposure": {"layerWeights": _weights().tolist()}}}
    u.update(over)
    return u


def _light(xyz):
    return {"xyz": xyz, "ca_w": 0.0, "layer": [xyz, xyz, xyz]}


def test_off_is_identity():
    lab = reg.LAB["lateral_ca"]
    scene = _scene()
    L = _light(scene)
    assert lab.scene_layers(L, _grid(), _u(scene, strength=0.0, type=2.0, center=0.5)) is L
    # likewise via the dispatcher with the defaults (lateral_ca.strength = 0)
    s = {"width": W, "height": H, "scene": scene}
    out = reg.apply_hook("scene.layers", L, _grid(), s)
    assert out["ca_w"] == 0.0 and all(lay is scene for lay in out["layer"])


def test_matches_layer_scenes():
    # The hook puts the difference of layer_scenes to the unshifted scene onto the light after the lens (L.xyz),
    # like lateral_ca_scene_layers in the shader; here with light ≠ scene (twice as bright) so the coupling is visible
    lab = reg.LAB["lateral_ca"]
    scene = _scene()
    light = 2.0 * scene
    u = _u(scene, strength=20.0, type=1.0, center=0.1, profile=0.5)
    out = lab.scene_layers(_light(light), _grid(), u)
    ref = ca.layer_scenes(scene, _weights(), 20.0, 1, 0.1, 0.5)
    assert out["ca_w"] > 0.0 and out["xyz"] is light
    for l in range(3):
        np.testing.assert_allclose(out["layer"][l], light + (ref[l] - scene), rtol=1e-6, atol=1e-7)
    # Effect: different at the border, in the image center (no offset at center 0) equal to the light
    u0 = _u(scene, strength=20.0, type=0.0, profile=0.0)
    out0 = lab.scene_layers(_light(scene), _grid(), u0)
    assert np.abs(out0["layer"][0] - scene)[:, :10].max() > 0.01
    assert np.abs(out0["layer"][0] - scene)[H // 2 - 2 : H // 2 + 2, W // 2 - 2 : W // 2 + 2].max() < 1e-6


# --- Computation in ca.py (formerly lab/tests/test_lateral_ca.py) --------------------------------------------------------

LIB = PresetLibrary(LAB_ROOT)


@pytest.fixture(scope="module")
def tables():
    return bake(LIB, "warm400", illuminant="D55", width_px=240, height_px=160)


def test_dispersion_shapes():
    d0, d1, d2 = (ca.dispersion(k) for k in range(3))
    at = lambda d, lam: float(np.interp(lam, ca.WL, d))  # noqa: E731
    for k in range(3):
        assert abs(ca.dispersion(k, np.array([ca.LAM_D]))[0]) < 1e-9  # reference: the d line stays where it is
    assert at(d0, 650) - at(d0, 450) == pytest.approx(2.0, abs=1e-6)  # singlet: red larger, blue smaller
    assert at(d0, 450) < 0 < at(d0, 650)
    assert abs(at(d1, ca.LAM_F) - at(d1, ca.LAM_C)) < 0.02  # achromat: F and C coincide
    assert at(d1, ca.LAM_C) > 0.1  # secondary spectrum: red/blue against green
    grid = np.arange(400.0, 700.1, 1.0)
    for k in (1, 2):
        dd = ca.dispersion(k, grid)
        assert dd.max() - dd.min() == pytest.approx(2.0, rel=1e-6)
    # Apochromat: almost free in the green and red, the rest lies in the violet
    assert max(abs(at(d2, lam)) for lam in (500, 550, 600, 650, 700)) < 0.1


def test_kernels_are_normalized(tables):
    w = np.asarray(tables.manifest["exposure"]["layerWeights"])
    assert w.shape == (81, 3)
    for kind in range(3):
        cdf, mom, lo, hi = ca.kernels(w, kind)
        assert np.allclose(cdf[:, -1], 1.0) and np.all(np.diff(cdf, axis=1) >= 0)
        assert np.all(hi > lo) and np.all(mom[:, -1] <= 1.0)
    # Singlet: blue layer imaged smaller on average, red layer larger
    cdf, mom, lo, hi = ca.kernels(w, 0)
    mean = [lo[l] + (hi[l] - lo[l]) * mom[l, -1] for l in range(3)]
    assert mean[2] < mean[1] < mean[0]


def _edge_scene(h: int, w: int, colored: bool) -> tuple[np.ndarray, np.ndarray]:
    """Vertical, slightly soft edge right of center (tanh over 1.5 px): radiance (h, w, 81)."""
    x = np.arange(w) + 0.5
    right = 0.5 * (1.0 + np.tanh((x - 0.8 * w) / 1.5))
    if colored:  # bluish on the left, reddish on the right
        a = np.clip(1.2 - (ca.WL - 400) / 300, 0.05, 1.0)
        b = np.clip((ca.WL - 450) / 250, 0.05, 1.0)
    else:
        a, b = np.full(81, 0.05), np.full(81, 0.9)
    rad = a[None, None, :] + right[None, :, None] * (b - a)[None, None, :]
    return np.broadcast_to(rad, (h, w, 81)).copy(), right


@pytest.mark.parametrize("kind", [0, 1, 2])
def test_layers_match_spectral_reference_on_neutral_edge(tables, kind):
    """For neutral edges the layer approximation is exact except for the sampling: ≤ 1 % of the edge step (measured
    0.3 … 0.4 %)."""
    w = np.asarray(tables.manifest["exposure"]["layerWeights"])
    h, wd = 24, 240
    rad, _ = _edge_scene(h, wd, colored=False)
    strength, center, profile = 40.0, 0.0, 0.5
    ref = ca.spectral_reference(rad, w, strength, kind, center, profile) / w.sum(axis=0)
    refl = rad[..., 40]  # neutral: reflectance equal at every wavelength
    scene = np.repeat(refl[..., None], 3, axis=-1)
    layers = ca.layer_scenes(scene, w, strength, kind, center, profile)
    for l in range(3):
        err = np.abs(layers[l][..., 0] - ref[..., l]).max() / (0.9 - 0.05)
        assert err < 0.01, (l, err)
    # The edge shows a color fringe (otherwise the test would be empty)
    assert np.abs(ref[..., 0] - ref[..., 2]).max() > 0.05


def test_colored_edge_error_is_small(tables):
    """For colored edges the approximation is not exact; the error stays small compared with the fringe."""
    w = np.asarray(tables.manifest["exposure"]["layerWeights"])
    h, wd = 24, 240
    rad, right = _edge_scene(h, wd, colored=True)
    ref = ca.spectral_reference(rad, w, 40.0, 0, 0.0, 0.5)
    plain = ca.spectral_reference(rad, w, 0.0, 0, 0.0, 0.5)
    # Scene as "exposure without lateral CA per layer": the approximation smears each layer with its kernel
    layers = ca.layer_scenes(plain, w, 40.0, 0, 0.0, 0.5)
    approx = np.stack([layers[l][..., l] for l in range(3)], axis=-1)
    fringe = np.abs(ref - plain).max()
    err = np.abs(approx - ref).max()
    assert fringe > 0 and err < 0.15 * fringe, (err, fringe)


def test_renderer_off_identical_and_center_unchanged(tables):
    wxyz = np.asarray(white_xyz(illuminant("D55")), float)
    wxyz /= wxyz[1]
    h, w = 160, 240
    y, x = np.mgrid[0:h, 0:w]
    scene = (0.05 + 0.85 * ((((x + 10) // 20) + ((y + 10) // 20)) % 2))[..., None] * wxyz  # checkerboard, center inside a square
    base = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0})
    off = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0, "lateral_ca.strength": 0.0,
                                                       "lateral_ca.type": 1.0})
    assert np.array_equal(base, off)
    on = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0, "lateral_ca.strength": 20.0,
                                                      "lateral_ca.type": 0.0, "lateral_ca.profile": 0.0})
    diff = np.abs(on - base).max(axis=-1)
    assert diff[h // 2 - 2 : h // 2 + 2, w // 2 - 2 : w // 2 + 2].max() < 1e-3  # center: no offset
    assert diff[:, :20].max() > 0.01  # at the border: color fringes


def test_shifted_light_is_capped(tables):
    """Cap (CAP_REF, CAP_KNEE): light that a very bright area shifts into dark neighbors stays below
    CAP_REF + CAP_KNEE there (without the cap it would be a fraction of the 400-fold brightness). The fringe stays visible."""
    w = np.asarray(tables.manifest["exposure"]["layerWeights"])
    h, wd = 24, 240
    scene = np.full((h, wd, 3), 0.05)
    scene[:, wd // 2 :] = 400.0
    layers = ca.layer_scenes(scene, w, 40.0, 1, 1.0, 0.5)
    dark = np.stack([lay[:, : wd // 2, 1] for lay in layers])
    assert dark.max() < ca.CAP_REF + ca.CAP_KNEE
    assert dark.max() > 0.2  # fringe present
    bright = np.stack([lay[:, wd // 2 + 20 :, 1] for lay in layers])
    assert np.allclose(bright, 400.0)  # unchanged inside the area itself


def test_dark_shift_into_bright_is_capped(tables):
    """Cap downwards: dark content shifted into a very bright area lowers it there by less than
    CAP_REF + CAP_KNEE (without the cap almost down to the dark level). Below white the fringe stays unchanged."""
    w = np.asarray(tables.manifest["exposure"]["layerWeights"])
    h, wd = 24, 240
    scene = np.full((h, wd, 3), 0.05)
    scene[:, wd // 2 :] = 400.0
    layers = ca.layer_scenes(scene, w, 40.0, 1, 1.0, 0.5)
    bright = np.stack([lay[:, wd // 2 :, 1] for lay in layers])
    assert bright.min() > 400.0 - ca.CAP_REF - ca.CAP_KNEE
    assert bright.min() < 400.0 - ca.CAP_REF  # fringe present
    # Edge below white: no cap, the dark content reaches in fully
    scene[:, wd // 2 :] = 0.9
    layers = ca.layer_scenes(scene, w, 40.0, 1, 1.0, 0.5)
    bright = np.stack([lay[:, wd // 2 :, 1] for lay in layers])
    assert bright.min() < 0.5


# --- One emulsion (black-and-white films of the modules collodion, infrared, sequence): no color fringes ------------------

EDGES = {"black_white": ([0.02] * 3, [0.8] * 3), "yellow_blue": ([0.7, 0.5, 0.05], [0.05, 0.1, 0.6]),
         "red_cyan": ([0.6, 0.03, 0.03], [0.1, 0.5, 0.5]), "leaf_sky": ([0.1, 0.35, 0.05], [0.25, 0.45, 0.8])}
EMULSIONS = {"infrared": {"infrared.amount": 1.0, "infrared.kind": 1.0},
             "photo_booth": {"sequence.interval_s": 1.0, "sequence.kind": 4.0}}


@pytest.fixture(scope="module")
def warm200():
    return bake(PresetLibrary(LAB_ROOT), "warm200", illuminant="D55", width_px=240, height_px=160)


def _fringes(tables, edge, settings):
    """Largest difference between the channels in 8-bit sRGB steps, with lateral CA and without. The scene is a grid of
    edges, so that the small frames of the photo booth have edges too."""
    yy, xx = np.mgrid[0:160, 0:240] + 0.5
    r = 0.5 * (1.0 + np.tanh(np.hypot((xx % 40.0) - 20.0, (yy % 40.0) - 20.0) - 12.0))
    a, b = (np.asarray(c) for c in EDGES[edge])
    scene = (a + r[..., None] * (b - a)) @ reg.LAB["collodion"].SRGB_TO_XYZ.T
    out = []
    for strength in (60.0, 0.0):
        s = {"lateral_ca.strength": strength, "lateral_ca.center": 0.03, "lateral_ca.type": 1.0, "lateral_ca.profile": 0.5,
             "grain.strength": 0.0}
        v = np.clip(PreviewRenderer(tables).render(scene, settings=s | settings), 0.0, 1.0)
        e = 255.0 * np.where(v <= 0.0031308, 12.92 * v, 1.055 * v ** (1.0 / 2.4) - 0.055)
        out.append(float((e.max(axis=-1) - e.min(axis=-1)).max()))
    return out


@pytest.mark.parametrize("film_strength", [1.0, 0.5])
@pytest.mark.parametrize("emulsion", EMULSIONS)
@pytest.mark.parametrize("edge", ["black_white", "yellow_blue", "red_cyan", "leaf_sky"])
def test_one_emulsion_has_no_fringes(warm200, edge, emulsion, film_strength):
    s = EMULSIONS[emulsion] | {"core.strength": film_strength}
    with_ca, without = _fringes(warm200, edge, s)
    assert with_ca < without + 1.0


def test_single_emulsion_of_several_modules(warm200):
    """The largest share wins, at the same share the first in the order of the hook exposure.light. False color infrared
    (kind 0) keeps its three layers."""
    plate = lambda s: PreviewRenderer(warm200)._settings(reg.DEFAULTS | {"core.ev": 0.0} | s, 10.0, 160, 240)["plate"]  # noqa: E731
    blue, ortho, red = [0.0, 0.12, 0.88], [0.02, 0.48, 0.5], [0.6, 0.3, 0.1]
    wet, ir, booth = {"collodion.amount": 1.0}, EMULSIONS["infrared"], EMULSIONS["photo_booth"]
    for s, share, w in ((wet | ir | booth, 1.0, blue), (wet | ir | {"collodion.amount": 0.5}, 1.0, red),
                        (booth | ir, 1.0, ortho), (wet | booth | {"collodion.amount": 0.5}, 1.0, ortho),
                        (ir | {"infrared.amount": 0.5}, 0.5, red)):
        got = plate(s)
        assert got[0] == share
        np.testing.assert_allclose(got[1], w)
    assert plate({"infrared.amount": 1.0})[0] == 0.0
    assert plate({"sequence.interval_s": 1.0, "sequence.kind": 3.0})[0] == 0.0
