"""Lab test of the light sources and the bloom (modules/scene_optics/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 96, 64
UM = 20.0  # µm per pixel: bloom radii 2 … 162 pixels, small and downscaled levels
D65 = np.array([0.95047, 1.0, 1.08883])


def _u(**over):
    u = {"bloom": 0.0, "bloom_highlights": 0.75, "bloom_tint": 0.0, "bloom_tint_hue": 30.0, "bloom_neutral": 0.0,
         "manifest": {}, "um_per_px": UM}
    u.update(over)
    return u


def _ctx():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return {"p": px / np.array([W, H]), "px": px}


def _lamp(y_bg=0.02, y_lamp=20.0):
    # dark area in white D65 with a bright lamp in the middle
    xyz = np.broadcast_to(y_bg * D65, (H, W, 3)).copy()
    xyz[H // 2 - 3 : H // 2 + 3, W // 2 - 3 : W // 2 + 3] = y_lamp * D65
    return xyz


def test_off_is_identity():
    lab = reg.LAB["scene_optics"]
    xyz = _lamp()
    # Bloom 0 and film without light sources: the same field back (the shader then reads scene_xyz)
    assert lab.scene_source(xyz, _ctx(), _u()) is xyz
    assert lab.scene_source(xyz, _ctx(), _u(manifest={"sceneOptics": []}, bloom=-1.0)) is xyz
    assert np.array_equal(reg.apply_hook("scene.source", xyz, _ctx(), {"um_per_px": UM}), xyz)


def test_uniform_field_keeps_light():
    # Uniform field: remainder plus scattered light gives the field again, with and without "highlights only" (below
    # the threshold the mask is 1 − k everywhere), weights wₖ sum to 1
    lab = reg.LAB["scene_optics"]
    xyz = np.broadcast_to(0.4 * D65, (H, W, 3)).copy()
    for k in (0.0, 0.75):
        out = lab.scene_source(xyz, _ctx(), _u(bloom=1.0, bloom_highlights=k))
        np.testing.assert_allclose(out, xyz, rtol=1e-6)


def test_bloom_spreads_light_from_lamp():
    # Next to the lamp light is added, the lamp loses the scattered share
    lab = reg.LAB["scene_optics"]
    xyz = _lamp()
    all_light = lab.scene_source(xyz, _ctx(), _u(bloom=1.0, bloom_highlights=0.0))
    hi = lab.scene_source(xyz, _ctx(), _u(bloom=1.0, bloom_highlights=1.0))
    near = (H // 2, W // 2 + 8)
    assert all_light[near][1] > 1.5 * xyz[near][1]
    assert hi[near][1] > 1.5 * xyz[near][1]
    assert all_light[H // 2, W // 2][1] < xyz[H // 2, W // 2][1]
    a, _, _ = lab.bloom_op(1.0, 0.0)
    assert np.isclose(a, 0.45) and np.isclose(lab.bloom_op(1.0, 1.0)[0], 0.8) and lab.bloom_op(3.0, 1.0)[0] == 1.0
    # only light below the threshold: with "highlights only" at 100 % nothing scatters, the field stays the same
    dark = _lamp(y_lamp=0.5)
    np.testing.assert_array_equal(lab.scene_source(dark, _ctx(), _u(bloom=1.0, bloom_highlights=1.0)), dark)


def test_bloom_keeps_luminance_with_tint():
    # Tint (bloom_tint): factor per channel in linear sRGB with Y = 1. With white light Y stays the same everywhere,
    # the color of the glow changes (warm orange at 30°: more red than blue)
    lab = reg.LAB["scene_optics"]
    xyz = _lamp()
    plain = lab.scene_source(xyz, _ctx(), _u(bloom=1.0, bloom_highlights=0.0))
    warm = lab.scene_source(xyz, _ctx(), _u(bloom=1.0, bloom_highlights=0.0, bloom_tint=1.0, bloom_tint_hue=30.0))
    np.testing.assert_allclose(warm[..., 1], plain[..., 1], rtol=2e-3, atol=1e-6)
    near = (H // 2, W // 2 + 8)
    rgb_plain = lab.XYZ_TO_SRGB @ plain[near]
    rgb_warm = lab.XYZ_TO_SRGB @ warm[near]
    assert rgb_warm[0] / rgb_warm[2] > 1.2 * rgb_plain[0] / rgb_plain[2]
    # Strength 0: bit-identical to the untinted bloom
    zero = lab.scene_source(xyz, _ctx(), _u(bloom=1.0, bloom_highlights=0.0, bloom_tint=0.0, bloom_tint_hue=200.0))
    assert np.array_equal(zero, plain)


def test_neutral_turns_scattered_light_white():
    # Neutral bloom: violet light scatters at 1 into white D65 at the same brightness
    lab = reg.LAB["scene_optics"]
    xyz = np.broadcast_to(0.0, (H, W, 3)).copy()
    xyz[H // 2 - 3 : H // 2 + 3, W // 2 - 3 : W // 2 + 3] = [8.0, 4.0, 12.0]
    plain = lab.scene_source(xyz, _ctx(), _u(bloom=1.0, bloom_highlights=0.0))
    neut = lab.scene_source(xyz, _ctx(), _u(bloom=1.0, bloom_highlights=0.0, bloom_neutral=1.0))
    near = (H // 2, W // 2 + 10)
    np.testing.assert_allclose(neut[near][1], plain[near][1], rtol=1e-9)
    np.testing.assert_allclose(neut[near] / neut[near][1], D65, rtol=1e-9)


def test_scene_ops_of_film_still_apply():
    # Light sources of the film (manifest sceneOptics) run via scene_op (formerly preview._scene_op), also without bloom
    lab = reg.LAB["scene_optics"]
    xyz = _lamp()
    op = {"op": "veil", "amount": 0.3, "radiusUm": 200.0}
    out = lab.scene_source(xyz, _ctx(), _u(manifest={"sceneOptics": [op]}))
    np.testing.assert_array_equal(out, lab.scene_op(xyz, op, UM))


def test_bloom_of_small_lamp_independent_of_position():
    # docs/49 MOD-01: a 2 × 2 px lamp at 16 positions on the pixel grid. The downscaled bloom levels average over the
    # footprint, so the scattered light keeps its sum wherever the lamp sits (before: one sample per small pixel)
    lab = reg.LAB["scene_optics"]
    h, w, um = 160, 224, 15.0  # viewfinder scale: shrink factors up to 72
    sums = []
    for dy in range(4):
        for dx in range(4):
            xyz = np.zeros((h, w, 3))
            y, x = h // 2 + 3 * dy, w // 2 + 3 * dx
            xyz[y : y + 2, x : x + 2] = 50.0 * D65
            out = lab.bloom(xyz, 1.0, 0.0, 0.0, 30.0, 0.0, um)
            a = lab.bloom_op(1.0, 0.0)[0]
            sums.append(float((out - (1.0 - a) * xyz)[..., 1].sum()))
    sums = np.array(sums)
    assert sums.max() / sums.min() - 1.0 < 0.03, sums
