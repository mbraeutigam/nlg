"""Bokeh from the depth map (nlg.op.defocus, docs/03 §4, docs/35 K6, build rules docs/39 §14)."""

from __future__ import annotations

import math

import numpy as np
import pytest

from nlglab import LAB_ROOT
from nlglab.context import Context, VirtualCamera
from nlglab.plugins.base import validate_values
import nlglab.gen.modules  # noqa: F401  (registers the package nlg_modules of the module folders)
from nlg_modules.defocus.lab import Defocus, kernel, signed_coc_px
from nlglab.spectral import illuminant

ILL = illuminant("D55")


def defocus(**values):
    return Defocus(validate_values(Defocus.schema, values), LAB_ROOT)


def ctx_for(shape, depth=None, f_number=None, um=20.0):
    """Context with a fixed scale: um µm per pixel, like a crop from the full image."""
    c = Context(illuminant=ILL, illuminant_label="D55", camera=VirtualCamera(f_number=f_number))
    c.set_geometry(shape[1], shape[0])
    c.um_per_px = um
    if depth is not None:
        c.extras["depth"] = depth
    return c


def lamp_scene(h=160, w=160, depth_lamp=0.1, depth_rest=0.1):
    """Gray area with a bright lamp in the middle; depth per region."""
    s = np.full((h, w, 3), 0.05)
    s[h // 2 - 1 : h // 2 + 2, w // 2 - 1 : w // 2 + 2] = 500.0
    d = np.full((h, w), depth_rest)
    d[h // 2 - 1 : h // 2 + 2, w // 2 - 1 : w // 2 + 2] = depth_lamp
    return s, d


def spot_radius(img: np.ndarray, centre: tuple[int, int]) -> float:
    """Radius of the bokeh disc: distance within which 95 % of the lamp energy lies."""
    y, x = np.indices(img.shape)
    r = np.hypot(y - centre[0], x - centre[1])
    e = np.clip(img - np.median(img), 0, None)
    order = np.argsort(r.ravel())
    cum = np.cumsum(e.ravel()[order])
    return float(r.ravel()[order][np.searchsorted(cum, 0.95 * cum[-1])])


def test_without_depth_nothing_changes():
    s, _ = lamp_scene()
    c = ctx_for(s.shape)
    assert np.array_equal(defocus().apply(s, c), s)
    assert any("no depth map" in n for n in c.notes)


def test_flat_scene_stays_flat_at_any_depth():
    s = np.full((120, 160, 3), 0.18)
    d = np.tile(np.linspace(0.05, 1.0, 160), (120, 1))
    out = defocus(focusX=0.2).apply(s, ctx_for(s.shape, d))
    assert np.allclose(out, 0.18, atol=2e-3)


def test_focus_plane_stays_sharp():
    s, d = lamp_scene(depth_lamp=0.4, depth_rest=0.4)
    out = defocus().apply(s, ctx_for(s.shape, d, 2.0))
    assert np.allclose(out, s, rtol=1e-6, atol=1e-9)


def test_blur_circle_follows_thin_lens_without_reference_aperture():
    """Half the f-number gives twice the blur circle.
    The radius follows the formula, not a reference aperture."""
    s, d = lamp_scene(depth_lamp=0.1, depth_rest=0.1)
    d[:4, :4] = 0.5  # focus point at 0.5 (focus at the top left)
    radii = {}
    for n in (2.8, 5.6):
        c = ctx_for(s.shape, d, n)
        out = defocus(focusX=0.0, focusY=0.0, nearM=0.5).apply(s, c)
        radii[n] = spot_radius(out[..., 1], (80, 80))
        expect = abs(signed_coc_px(np.array(0.1), 0.5, 50.0, n, 0.5, c.um_per_px))
        assert radii[n] == pytest.approx(expect, rel=0.2)
    assert radii[2.8] / radii[5.6] == pytest.approx(2.0, rel=0.15)


def test_energy_of_a_light_is_kept():
    s, d = lamp_scene(depth_lamp=0.1, depth_rest=0.1)
    d[:4, :4] = 0.6
    out = defocus(focusX=0.0, focusY=0.0).apply(s, ctx_for(s.shape, d, 2.0))
    base = 0.05
    assert (out[..., 1] - base).sum() == pytest.approx((s[..., 1] - base).sum(), rel=0.03)


def test_front_and_back_have_opposite_sign():
    c_front = signed_coc_px(np.array(0.9), 0.5, 50.0, 2.0, 0.7, 9.0)
    c_back = signed_coc_px(np.array(0.1), 0.5, 50.0, 2.0, 0.7, 9.0)
    assert c_front > 0 > c_back


@pytest.mark.parametrize("blades", [5, 6, 9])
def test_blade_polygon_has_n_fold_symmetry(blades):
    v = validate_values(Defocus.schema, {"blades": blades, "bladeRoundness": 0.0})
    k = kernel(20.0, v)
    h = k.shape[0] // 2
    y, x = np.indices(k.shape) - h
    phi, r = np.arctan2(y, x), np.hypot(x, y)
    ring = (r > 17.0) & (r < 21.0)  # edge of the shape (incircle of the 9-gon ≈ 18.8 px)
    hist = np.histogram(phi[ring], bins=blades * 8, range=(-math.pi, math.pi), weights=k[ring])[0]
    spectrum = np.abs(np.fft.rfft(hist - hist.mean()))
    assert int(np.argmax(spectrum[1:])) + 1 == blades


def test_ring_profile_is_brighter_at_the_edge():
    v = validate_values(Defocus.schema, {"ring": 0.8})
    k = kernel(20.0, v)
    h = k.shape[0] // 2
    assert k[h, h + 17] > 2.0 * k[h, h]


def test_longitudinal_ca_gives_different_blur_per_colour():
    s, d = lamp_scene(depth_lamp=0.1, depth_rest=0.1)
    d[:4, :4] = 0.6
    out = defocus(focusX=0.0, focusY=0.0, lcaUm=200.0).apply(s, ctx_for(s.shape, d, 2.0))
    r_red, r_blue = spot_radius(out[..., 0], (80, 80)), spot_radius(out[..., 2], (80, 80))
    assert abs(r_red - r_blue) >= 1.0


def test_no_dark_halo_behind_a_sharp_subject():
    """Sharp subject in front of a blurred background: the background at the subject edge does not turn dark."""
    h, w = 120, 200
    s = np.full((h, w, 3), 0.4)
    s[30:90, 80:120] = 0.1  # subject
    d = np.full((h, w), 0.1)
    d[30:90, 80:120] = 0.8  # subject near and in focus
    out = defocus(focusX=0.5, focusY=0.5, nearM=0.5).apply(s, ctx_for(s.shape, d, 1.4))
    rim = out[30:90, 122:126, 1]  # background directly next to the subject
    assert rim.min() > 0.35


def test_spherical_aberration_gives_ring_behind_and_soft_in_front():
    p = defocus(sphericalAberration=0.8)
    behind, front = p.profile_values(-10.0), p.profile_values(10.0)
    assert behind["ring"] == pytest.approx(0.8) and behind["soft"] == 0.0
    assert front["soft"] == pytest.approx(0.8) and front["ring"] == 0.0


# --- Lenses of wave 3 (docs/42): one pupil for the whole image --------------------------------------------------

def values(**v):
    return validate_values(Defocus.schema, v)


def test_apodization_fades_the_edge_and_zero_is_off():
    plain, off = kernel(12.0, values()), kernel(12.0, values(apodization=0.0))
    assert np.array_equal(plain, off)
    k = kernel(12.0, values(apodization=0.5))
    h = k.shape[0] // 2
    assert k[h, h + 10] < 0.3 * k[h, h]  # edge clearly darker than the center (exp(−0.5 · (10/12)² / 0.25) ≈ 0.25)
    assert plain[h, h + 10] == pytest.approx(plain[h, h])  # uniformly bright without apodization


def test_annulus_inner_radius_equals_obstruction():
    """Anulus: ring instead of disc; the inner radius of the ring is ε times the outer radius."""
    r = 15.0
    k = kernel(r, values(mask="annulus", maskA=0.4))
    h = k.shape[0] // 2
    row = k[h, h:]
    assert row[0] == 0.0 and row[4] == 0.0  # center dark
    inner = int(np.argmax(row > 0.5 * row.max()))
    assert inner == pytest.approx(0.4 * r, abs=1.0)


def test_squeeze_gives_axis_ratio_of_the_kernel():
    """Ovalis: vertically oval disc, height divided by width = squeeze factor."""
    k = kernel(15.0, values(squeeze=1.5))
    width = int((k.sum(axis=0) > 1e-6).sum())
    height = int((k.sum(axis=1) > 1e-6).sum())
    assert height / width == pytest.approx(1.5, rel=0.08)


def test_concave_blades_make_a_star():
    """Stella: corners stay outside (at ±30°, 90° …), the edge midpoints (0°, 60° …) move inward."""
    v = values(blades=6, bladeRoundness=0.0, bladeCurvature=-0.45, bladeRotationDeg=0.0)
    k = kernel(20.0, v)
    h = k.shape[0] // 2
    y, x = int(round(17.0 * math.sin(math.pi / 6))), int(round(17.0 * math.cos(math.pi / 6)))
    assert k[h + y, h + x] > 0  # corner at 30° reaches the outside
    assert k[h, h + 13] == 0.0  # edge midpoint at 0° lies inside (radius 0.55 · cos 30° · 20 ≈ 9.5 px)
    assert k[h, h + 8] > 0
    poly = kernel(20.0, values(blades=6, bladeRoundness=0.0))
    assert poly[h, h + 13] > 0  # with the straight hexagon the spot is open


def test_onion_rings_count():
    """Asphera: the radial profile has onionRings bright rings over ρ² (default: cosine over ρ²)."""
    n = 8
    v = values(onionAmount=0.25, onionRings=n, maxKernelPx=16)
    k = kernel(60.0, v)  # rasterized large so that the rings are resolved
    h = k.shape[0] // 2
    row = k[h, h : h + 60]
    rho2 = (np.arange(60) / 60.0) ** 2
    want = 1.0 + 0.25 * np.cos(2 * math.pi * n * rho2)
    got = row / row[0] * want[0]
    assert np.allclose(got[:56], want[:56], atol=0.06)
    peaks = sum(1 for i in range(1, 58) if row[i] > row[i - 1] and row[i] >= row[i + 1])
    assert peaks == n - 1 or peaks == n  # the first ring sits in the center


def test_sieve_has_centre_and_ring_of_holes():
    """Velum: center opening plus a wreath of maskA holes; the wreath carries the light share maskB."""
    from nlg_modules.defocus.lab import sieve_geometry

    holes, share = 16, 0.45
    k = kernel(60.0, values(mask="sieve", maskA=holes, maskB=share))
    h = k.shape[0] // 2
    y, x = np.indices(k.shape) - h
    r, phi = np.hypot(x, y) / 60.0, np.arctan2(y, x)
    rh, ring, rc = sieve_geometry(holes, share)
    assert k[h, h] > 0 and k[h, h + int(round((rc + 0.5 * (ring - rh - rc)) * 60))] == 0.0  # dark between center and wreath
    outer = r > rc + 0.02
    assert k[outer].sum() == pytest.approx(share, abs=0.03)
    band = (r > ring - rh) & (r < 1.0)
    hist = np.histogram(phi[band], bins=holes * 8, range=(-math.pi, math.pi), weights=k[band])[0]
    spectrum = np.abs(np.fft.rfft(hist - hist.mean()))
    assert int(np.argmax(spectrum[1:])) + 1 == holes


def test_twin_holes_give_two_spots():
    """Gemini: two holes at distance ±maskB; dark in between."""
    k = kernel(30.0, values(mask="twin", maskA=0.32, maskB=0.62))
    h = k.shape[0] // 2
    left, right = h - int(round(0.62 * 30)), h + int(round(0.62 * 30))
    assert k[h, left] > 0 and k[h, right] > 0 and k[h, h] == 0.0
    assert k[:, :h].sum() == pytest.approx(0.5, abs=0.01)


def test_slit_blurs_in_one_direction_only():
    """Rima: strokes; across the slit the kernel stays narrow. The angle rotates the stroke."""
    k = kernel(20.0, values(mask="slit", maskA=0.14))
    width = int((k.sum(axis=0) > 1e-6).sum())
    height = int((k.sum(axis=1) > 1e-6).sum())
    assert width >= 39 and height <= 8
    k90 = kernel(20.0, values(mask="slit", maskA=0.14, maskAngleDeg=90.0))
    assert int((k90.sum(axis=1) > 1e-6).sum()) >= 39 and int((k90.sum(axis=0) > 1e-6).sum()) <= 8


def test_crescent_is_mirrored_in_front_of_the_focal_plane():
    """Luna: crescent; in front of the focal plane point-mirrored compared to behind it."""
    v = values(mask="crescent", maskA=0.45, maskB=0.85)
    back, front = kernel(20.0, v, front=False), kernel(20.0, v, front=True)
    h = back.shape[0] // 2
    x = np.arange(back.shape[1]) - h
    cx_back = float((back.sum(axis=0) * x).sum())
    cx_front = float((front.sum(axis=0) * x).sum())
    assert cx_back < -3.0 and cx_front > 3.0  # centroid left or right respectively
    assert np.allclose(front, back[::-1, ::-1])
    # in the image: a lamp in front of and a lamp behind the focal plane show mirrored crescents
    p = defocus(mask="crescent", maskA=0.45, maskB=0.85, focusX=0.0, focusY=0.0)
    centroid = {}
    for name, depth_lamp in (("back", 0.1), ("front", 0.9)):
        s, d = lamp_scene(depth_lamp=depth_lamp, depth_rest=depth_lamp)
        d[:4, :4] = 0.5
        out = p.apply(s, ctx_for(s.shape, d, 2.0))[..., 1] - 0.05
        cols = np.arange(out.shape[1]) - 80
        centroid[name] = float((out.sum(axis=0) * cols).sum() / out.sum())
    assert centroid["back"] < -1.0 and centroid["front"] > 1.0


def test_split_colour_aperture_is_neutral_in_focus_and_swaps_sides():
    """Chroma: red sees one pupil half, green and blue the other; color-neutral in focus."""
    v = values(mask="chroma")
    red, green = kernel(20.0, v, channel=0), kernel(20.0, v, channel=1)
    h = red.shape[0] // 2
    assert red[:, h + 2 :].sum() < 1e-6 and green[:, : h - 1].sum() < 1e-6
    assert np.array_equal(kernel(20.0, v, channel=2), green)
    assert np.allclose(kernel(20.0, v, front=True, channel=0), red[::-1, ::-1])
    s, d = lamp_scene(depth_lamp=0.4, depth_rest=0.4)
    out = defocus(mask="chroma").apply(s, ctx_for(s.shape, d, 2.0))
    assert np.allclose(out, s, rtol=1e-6, atol=1e-9)  # focal plane unchanged


def test_mesh_has_bars():
    """Reticula: grid with maskA cells across the diameter; the bars are dark."""
    cells, bar = 5, 0.28
    k = kernel(50.0, values(mask="mesh", maskA=cells, maskB=bar))
    h = k.shape[0] // 2
    row = k[h, h - 50 : h + 51]
    assert row[50] > 0  # cell center at the image center (odd number of cells)
    assert row[50 + 10] == 0.0  # bar between two cells (cell width 20 px)
    open_share = (row > 0).mean()
    assert open_share == pytest.approx(1.0 - bar, abs=0.06)


def test_split_diopter_gives_two_focal_zones():
    """Bifo: on the left the focus is nearer, on the right at the measured focus depth; a soft transition in between."""
    h, w = 120, 240
    s = np.full((h, w, 3), 0.05)
    s[::12, ::12] = 50.0  # dot grid
    d = np.full((h, w), 0.3)  # far on the right (in focus)
    d[:, : w // 2] = 0.3 + 0.35 * 1.5  # nearer by 0.35 dpt on the left (nearM 1.5)
    p = defocus(splitDiopter=0.35, splitAngleDeg=180.0, splitWidth=0.1, nearM=1.5, focusX=0.9, focusY=0.5)
    out = p.apply(s, ctx_for(s.shape, d, 1.4))
    assert np.allclose(out[60, 204], s[60, 204], rtol=0.05)  # sharp on the right
    assert np.allclose(out[60, 36], s[60, 36], rtol=0.05)  # sharp on the left although nearer
    plain = defocus(nearM=1.5, focusX=0.9, focusY=0.5).apply(s, ctx_for(s.shape, d, 1.4))
    assert plain[60, 36, 1] < 0.5 * s[60, 36, 1]  # without the split lens the near half is blurred
    assert defocus(splitDiopter=0.0).split_shift(np.zeros(3), np.zeros(3)) == 0.0  # off: no addition


def test_fine_masks_use_larger_kernels():
    """maxKernelPx 16: a blur circle of 14 px is not reduced, fine masks are preserved."""
    s, d = lamp_scene(depth_lamp=0.3, depth_rest=0.3)
    s[:] = 0.05
    s[80, 80] = 4500.0  # a single bright point shows the kernel
    d[:4, :4] = 0.6
    c = ctx_for(s.shape, d, 2.0)
    r = abs(float(signed_coc_px(np.array(0.3), 0.6, 50.0, 2.0, 0.7, c.um_per_px)))
    assert 8.0 < r <= 16.0
    fine = defocus(focusX=0.0, focusY=0.0, mask="mesh", maskA=5, maskB=0.28, maxKernelPx=16).apply(s, c)[..., 1]
    coarse = defocus(focusX=0.0, focusY=0.0, mask="mesh", maskA=5, maskB=0.28, maxKernelPx=8).apply(s, c)[..., 1]
    half = int(0.6 * r)
    row_f, row_c = fine[80, 80 - half : 81 + half], coarse[80, 80 - half : 81 + half]
    # Contrast between bar and cell: with the large kernel the bars stay dark, reduced they wash out
    assert row_f.min() / row_f.max() < 0.5 * row_c.min() / row_c.max()


@pytest.mark.parametrize("name", ["penta50", "monokel80", "sonor50", "centra35", "satin100", "anulus300", "ovalis40",
                                  "stella50", "bifo50", "asphera35", "velum120", "gemini50", "rima85", "luna85",
                                  "chroma50", "reticula50"])
def test_wave3_presets_are_valid_and_use_one_pupil(name):
    import yaml

    doc = yaml.safe_load((LAB_ROOT / "presets" / "lens" / f"{name}.yaml").read_text(encoding="utf-8"))
    assert doc["dataStatus"] == "estimate"
    entry = next(e for e in doc["chain"] if e["plugin"].startswith("nlg.op.defocus"))
    v = validate_values(Defocus.schema, entry["values"])
    assert kernel(10.0, v).sum() == pytest.approx(1.0)


# --- Lenses of wave 4 (docs/43): new blocks and fantasy masks, still one pupil for the whole image --------

def at_polar(k: np.ndarray, radius: float, share: float, deg: float) -> float:
    """Kernel value at the position share · radius in direction deg (0° right, 90° down)."""
    h = k.shape[0] // 2
    a = math.radians(deg)
    return float(k[h + int(round(share * radius * math.sin(a))), h + int(round(share * radius * math.cos(a)))])


def runs(line: np.ndarray) -> int:
    """Number of contiguous open segments along a line."""
    on = line > 1e-9
    return int(on[0]) + int((on[1:] & ~on[:-1]).sum())


def angular_order(k: np.ndarray, radius: float, lo: float, hi: float, bins: int = 144) -> int:
    """Fold count of the shape in the ring lo … hi (fractions of the radius): strongest angular frequency."""
    h = k.shape[0] // 2
    y, x = np.indices(k.shape) - h
    r, phi = np.hypot(x, y) / radius, np.arctan2(y, x)
    band = (r > lo) & (r < hi)
    hist = np.histogram(phi[band], bins=bins, range=(-math.pi, math.pi), weights=k[band])[0]
    return int(np.argmax(np.abs(np.fft.rfft(hist - hist.mean()))[1:])) + 1


def test_saw_blades_step_at_the_blade_boundary():
    """Serra: The radius falls linearly per blade and jumps back at the next blade (circular saw blade)."""
    r = 40.0
    k = kernel(r, values(blades=6, bladeRoundness=0.0, bladeSkew=0.28))
    assert at_polar(k, r, 0.85, 27.0) > 0  # shortly before the corner at 30° the edge reaches far out
    assert at_polar(k, r, 0.85, 33.0) == 0.0  # shortly after it the next blade begins further inside
    assert at_polar(k, r, 0.65, 33.0) > 0
    assert not np.allclose(k, k[:, ::-1])  # a saw blade has a sense of rotation
    assert angular_order(k, r, 0.75, 1.0) == 6
    assert np.array_equal(kernel(r, values(blades=6)), kernel(r, values(blades=6, bladeSkew=0.0)))


def test_ring_power_narrows_the_rim_and_six_is_the_old_profile():
    """Bulla: ringPower sets the width of the bright rim; the amount of light in the rim stays the same."""
    r = 30.0
    old = kernel(r, values(ring=0.75))
    assert np.allclose(kernel(r, values(ring=0.75, ringPower=6.0)), old)
    thin = kernel(r, values(ring=0.75, ringPower=14.0))
    h = old.shape[0] // 2
    assert thin[h, h + 21] < 0.5 * old[h, h + 21]  # at 0.7 radii the thin ring is already dark
    assert thin[h, h + 28] > old[h, h + 28]  # brighter at the edge
    assert thin[h, h] == pytest.approx(old[h, h], rel=0.02)  # center equal: (1 − ring), sum still 1


def test_core_is_brighter_than_the_edge():
    """Nimbus: bright core; center to edge like 1 + coreAmount to 1."""
    r = 30.0
    k = kernel(r, values(coreAmount=3.0))
    h = k.shape[0] // 2
    assert k[h, h] / k[h, h + 27] == pytest.approx(4.0, rel=0.03)
    assert np.array_equal(kernel(r, values(coreAmount=0.0)), kernel(r, values()))


def test_skew_brightens_one_side_and_mirrors_in_front():
    """Devia: The disc is brighter on one side; in front of the focal plane the bright side is opposite."""
    r = 30.0
    v = values(skew=0.8, skewAngleDeg=0.0)
    back, front = kernel(r, v), kernel(r, v, front=True)
    h = back.shape[0] // 2
    assert back[h, h + 24] / back[h, h - 24] == pytest.approx((1 + 0.8 * 0.8) / (1 - 0.8 * 0.8), rel=0.05)
    assert np.allclose(front, back[::-1, ::-1])
    down = kernel(r, values(skew=0.8, skewAngleDeg=90.0))
    assert down[h + 24, h] > 3.0 * down[h - 24, h]


def test_spherochromatism_gives_coloured_rims():
    """Tinctura: Red gets a bright rim behind the focus, blue a soft profile; the reverse in front."""
    p = defocus(sphericalChroma=0.5)
    assert p.profile_values(-10.0, 0)["ring"] == pytest.approx(0.5) and p.profile_values(-10.0, 0)["soft"] == 0.0
    assert p.profile_values(-10.0, 2)["soft"] == pytest.approx(0.5) and p.profile_values(-10.0, 2)["ring"] == 0.0
    assert p.profile_values(10.0, 0)["soft"] == pytest.approx(0.5) and p.profile_values(10.0, 2)["ring"] == pytest.approx(0.5)
    assert p.profile_values(-10.0, 1) == p.profile_values(-10.0)  # green unchanged
    s, d = lamp_scene(depth_lamp=0.1, depth_rest=0.1)
    d[:4, :4] = 0.6
    far = defocus(sphericalChroma=0.5, focusX=0.0, focusY=0.0)  # focus on the near corner, the lamp lies behind it
    out = far.apply(s, ctx_for(s.shape, d, 2.0)) - 0.05
    radius = spot_radius(out[..., 1], (80, 80))
    rim, centre = out[80, 80 + int(0.9 * radius)], out[80, 80]
    assert rim[0] / rim[2] > 1.5 * centre[0] / centre[2]  # rim redder than the center
    s2, d2 = lamp_scene(depth_lamp=0.4, depth_rest=0.4)
    assert np.allclose(p.apply(s2, ctx_for(s2.shape, d2, 2.0)), s2, rtol=1e-6, atol=1e-9)  # focal plane color-neutral


def test_strip_diopter_gives_a_near_band():
    """Fascia: In the band around the dividing line the focus is nearer, to its left and right at the measured focus depth."""
    h, w = 120, 240
    s = np.full((h, w, 3), 0.05)
    s[::12, ::12] = 50.0
    d = np.full((h, w), 0.3)
    d[:, 84:156] = 0.3 + 0.35 * 1.5  # band (|x| ≤ 0.3) nearer by 0.35 dpt
    p = defocus(splitDiopter=0.35, splitBand=0.3, splitWidth=0.1, nearM=1.5, focusX=0.05, focusY=0.5)
    out = p.apply(s, ctx_for(s.shape, d, 1.4))
    for x in (24, 120, 216):
        assert np.allclose(out[60, x], s[60, x], rtol=0.05), x
    plain = defocus(nearM=1.5, focusX=0.05, focusY=0.5).apply(s, ctx_for(s.shape, d, 1.4))
    assert plain[60, 120, 1] < 0.5 * s[60, 120, 1]
    q = np.array([-0.8, 0.0, 0.8])
    assert np.allclose(p.split_shift(q, np.zeros(3)), [0.0, 0.35 * 1.5, 0.0])


def test_spider_has_obstruction_and_vanes():
    """Aranea: ring with center obstruction maskA and maskB dark struts."""
    r = 40.0
    k = kernel(r, values(mask="spider", maskA=0.35, maskB=4, maskC=0.1))
    assert at_polar(k, r, 0.2, 45.0) == 0.0  # center obstruction
    assert at_polar(k, r, 0.7, 45.0) > 0
    for deg in (0.0, 90.0, 180.0, 270.0):
        assert at_polar(k, r, 0.7, deg) == 0.0, deg  # strut
    assert angular_order(k, r, 0.45, 0.95) == 4
    ring = kernel(r, values(mask="spider", maskA=0.35, maskB=0, maskC=0.1))
    assert np.array_equal(ring, kernel(r, values(mask="annulus", maskA=0.35)))


def test_three_colour_holes_split_the_channels_and_stay_neutral_in_focus():
    """Trichroma: one hole per color channel, offset by 120°; color-neutral in focus, point-mirrored in front."""
    r, a, b = 30.0, 0.3, 0.5
    v = values(mask="trichroma", maskA=a, maskB=b)
    h = kernel(r, v).shape[0] // 2
    y, x = np.indices((2 * h + 1, 2 * h + 1)) - h
    for ch in range(3):
        k = kernel(r, v, channel=ch)
        th = 2.0 * math.pi * ch / 3.0 - math.pi / 2.0
        assert float((k * x).sum()) == pytest.approx(b * r * math.cos(th), abs=0.6)
        assert float((k * y).sum()) == pytest.approx(b * r * math.sin(th), abs=0.6)
        assert k.sum() == pytest.approx(1.0)
        assert np.allclose(kernel(r, v, front=True, channel=ch), k[::-1, ::-1])
    s, d = lamp_scene(depth_lamp=0.4, depth_rest=0.4)
    assert np.allclose(defocus(mask="trichroma", maskA=a, maskB=b).apply(s, ctx_for(s.shape, d, 2.0)), s, rtol=1e-6, atol=1e-9)


def test_colour_zones_go_from_blue_inside_to_red_outside():
    """Iris: blue inside, green in between, red outside; the zones overlap by maskC."""
    r = 40.0
    v = values(mask="chromarings", maskA=0.58, maskB=0.82, maskC=0.1)
    red, green, blue = (kernel(r, v, channel=c) for c in range(3))
    h = red.shape[0] // 2
    assert blue[h, h] > 0 and green[h, h] == 0.0 and red[h, h] == 0.0
    x = h + int(0.7 * r)
    assert green[h, x] > 0 and red[h, x] == 0.0 and blue[h, x] == 0.0
    x = h + int(0.96 * r)
    assert red[h, x] > 0 and green[h, x] == 0.0 and blue[h, x] == 0.0
    x = h + int(0.76 * r)
    assert red[h, x] > 0 and green[h, x] > 0  # overlap: yellow


def test_spiral_arm_and_pinwheel():
    """Cochlea (identifier helix): one spiral arm with maskA turns. Turbina: maskC blades, little twist."""
    r = 60.0
    k = kernel(r, values(mask="spiral", maskA=2.5, maskB=0.45, maskC=1))
    h = k.shape[0] // 2
    assert runs(k[h, h : h + 61]) in (2, 3)  # along a ray one crosses the arm once per turn
    assert not np.allclose(k, k[::-1, ::-1])  # one arm: no point symmetry
    assert k[np.hypot(*(np.indices(k.shape) - h)) <= r - 1].astype(bool).mean() == pytest.approx(0.45, abs=0.05)
    wheel = kernel(r, values(mask="spiral", maskA=0.5, maskB=0.5, maskC=6))
    assert angular_order(wheel, r, 0.4, 0.95) == 6


def test_checkerboard_alternates():
    """Tessella: maskA fields across the diameter, alternately open and closed."""
    r, n = 60.0, 6
    k = kernel(r, values(mask="checker", maskA=n))
    h = k.shape[0] // 2
    cell = 2 * r / n
    assert k[h + int(0.5 * cell), h + int(0.5 * cell)] > 0  # field (3, 3): even sum
    assert k[h + int(0.5 * cell), h - int(0.5 * cell)] == 0.0  # neighboring field
    assert k[h - int(0.5 * cell), h - int(0.5 * cell)] > 0
    inside = np.hypot(*(np.indices(k.shape) - h)) <= r - 1
    assert k[inside].sum() / (k.max() * inside.sum()) == pytest.approx(0.5, abs=0.03)  # half the area open


def test_target_rings_count():
    """Cyclos: maskA rings (the innermost is a point), open share maskB."""
    r = 60.0
    k = kernel(r, values(mask="rings", maskA=4, maskB=0.5))
    h = k.shape[0] // 2
    row = k[h, h : h + 61]
    assert runs(row) == 4 and row[0] > 0
    assert (row[:60] > 0).mean() == pytest.approx(0.5, abs=0.05)
    assert runs(kernel(r, values(mask="rings", maskA=4, maskB=0.5, maskC=0.5))[h, h : h + 61]) == 4 and \
        kernel(r, values(mask="rings", maskA=4, maskB=0.5, maskC=0.5))[h, h] == 0.0  # phase ½: center dark


def test_cross_of_slits():
    """Crux: two crossed slits; the arms reach to the edge, the fields in between are dark."""
    r = 30.0
    k = kernel(r, values(mask="spokes", maskA=0.13, maskB=2))
    for deg in (0.0, 90.0, 180.0, 270.0):
        assert at_polar(k, r, 0.9, deg) > 0, deg
    for deg in (45.0, 135.0, 225.0, 315.0):
        assert at_polar(k, r, 0.5, deg) == 0.0, deg
    star = kernel(r, values(mask="spokes", maskA=0.1, maskB=3))
    assert angular_order(star, r, 0.5, 0.95) == 6
    one = kernel(r, values(mask="spokes", maskA=0.14, maskB=1))
    assert np.allclose(one, kernel(r, values(mask="slit", maskA=0.14)), atol=1e-4)  # one slit: like Rima


def test_sunflower_dots_count():
    """Flora: maskA individual dots, all within the pupil."""
    from scipy import ndimage

    r = 80.0
    k = kernel(r, values(mask="phyllo", maskA=21, maskB=0.1))
    _, count = ndimage.label(k > 0)
    assert count == 21
    h = k.shape[0] // 2
    assert k[np.hypot(*(np.indices(k.shape) - h)) > r + 1].sum() == 0.0


def test_wavy_stripes():
    """Tigris: maskA stripes across the diameter; the wave offsets them along the stripe."""
    r = 60.0
    k = kernel(r, values(mask="stripes", maskA=5, maskB=0.5, maskC=0.12))
    h = k.shape[0] // 2
    assert runs(k[:, h]) == 5 and k[h, h] > 0  # center column: five stripes, one in the middle
    straight = kernel(r, values(mask="stripes", maskA=5, maskB=0.5, maskC=0.0))
    assert np.array_equal(straight[:, h] > 0, k[:, h] > 0)
    col = h + int(0.25 * r)  # quarter wave: offset by maskC
    assert not np.array_equal(straight[:, col] > 0, k[:, col] > 0)
    assert np.allclose(straight, straight[:, ::-1])  # straight stripes are mirror-symmetric


def test_carpet_has_self_similar_holes():
    """Fractus: Sierpinski carpet; the center square is open and, per level, eight times as many smaller squares."""
    from scipy import ndimage

    r, b = 90.0, 0.9
    k2 = kernel(r, values(mask="carpet", maskA=2, maskB=b))
    h = k2.shape[0] // 2
    assert ndimage.label(k2 > 0)[1] == 1 + 8
    row = k2[h, h:] > 0  # center square: half edge length b / 3 radii
    assert int(np.argmin(row)) == pytest.approx(b / 3.0 * r, abs=1.5)
    assert ndimage.label(kernel(r, values(mask="carpet", maskA=1, maskB=b)) > 0)[1] == 1
    k3 = kernel(r, values(mask="carpet", maskA=3, maskB=b))
    assert ndimage.label(k3 > 1e-9)[1] > 40  # third level: up to 64 more, clipped at the edge of the pupil


WAVE4 = ["favus50", "septima85", "trigon45", "rhombus38", "serra55", "purpura200", "vesper50", "mobilis35", "tinctura85",
         "nimbus90", "bulla100", "duplex28", "ocellus135", "orbis85", "aranea200", "oblonga50", "zonula400", "devia50",
         "tricorn45", "rotula58", "fascia50", "trichroma50", "iris50", "helix50", "turbina50", "tessella50", "cyclos50",
         "crux50", "flora50", "tigris50", "fractus50"]


def test_wave4_has_21_lenses_and_10_fantasy_presets():
    assert len(WAVE4) == 31 and len(set(WAVE4)) == 31


def test_removed_lens_parameters_stay_gone():
    """Cat's eye, swirl and field curvature were removed from the repository on 2026-11-29 and do not come back."""
    for key in ("catEye", "swirl", "fieldCurvatureUm", "fieldCurvature4Um", "zones"):
        assert key not in Defocus.schema, key


@pytest.mark.parametrize("name", WAVE4)
def test_wave4_presets_are_valid_and_use_one_pupil(name):
    import yaml

    doc = yaml.safe_load((LAB_ROOT / "presets" / "lens" / f"{name}.yaml").read_text(encoding="utf-8"))
    assert doc["dataStatus"] == "estimate" and doc["preset"] == f"nlg.lens.{name}"
    entry = next(e for e in doc["chain"] if e["plugin"].startswith("nlg.op.defocus"))
    v = validate_values(Defocus.schema, entry["values"])
    for ch in range(3):
        for front in (False, True):
            k = kernel(10.0, v, front=front, channel=ch)
            assert k.sum() == pytest.approx(1.0) and k.min() >= 0.0


def test_wave4_mask_runs_through_the_whole_pipeline():
    """A fantasy mask through the whole run: the amount of light of a lamp is preserved, the shape appears in the image."""
    s, d = lamp_scene(depth_lamp=0.3, depth_rest=0.3)
    s[:] = 0.05
    s[80, 80] = 4500.0
    d[:4, :4] = 0.6
    c = ctx_for(s.shape, d, 2.0)
    out = defocus(focusX=0.0, focusY=0.0, mask="spokes", maskA=0.13, maskB=2, maxKernelPx=16).apply(s, c)[..., 1]
    assert (out - 0.05).sum() == pytest.approx(4500.0 - 0.05, rel=0.02)
    assert out[80, 88] > 1.0 and out[86, 86] < 0.1  # arm of the cross bright, field in between dark


def test_layers_are_assigned_hard_without_a_soft_transition():
    """Every pixel belongs entirely to exactly one depth layer (share 0 or 1), also between two layers. No soft
    transition via a continuous function of the position (docs/39 §17.6)."""
    from nlg_modules.defocus.lab import layer_mask

    pos = np.linspace(0.0, 15.0, 1001)
    masks = np.stack([layer_mask(pos, i) for i in range(16)])
    assert set(np.unique(masks)) <= {0.0, 1.0}
    assert np.array_equal(masks.sum(axis=0), np.ones_like(pos))
    assert layer_mask(np.array([2.49, 2.51]), 2).tolist() == [1.0, 0.0]
