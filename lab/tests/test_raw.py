"""Own raw stage (sources/raw.py): reading DNG, demosaicing, color, exposure meter."""

from __future__ import annotations

import tempfile
from pathlib import Path

import numpy as np
import pytest

from nlglab.sources import chart, dng, raw
from nlglab.spectral import colour, illuminant

# XYZ → camera RGB of a plausible smartphone camera (ColorMatrix, rows R, G, B)
CAM = np.array([[0.9, -0.25, -0.15], [-0.45, 1.35, 0.1], [-0.05, 0.2, 0.6]])


def mosaic(cam_rgb: np.ndarray, pattern=(0, 1, 1, 2), black=64, white=1023) -> np.ndarray:
    h, w, _ = cam_rgb.shape
    pat = np.array(pattern).reshape(2, 2)
    yy, xx = np.mgrid[0:h, 0:w]
    v = np.take_along_axis(cam_rgb, pat[yy % 2, xx % 2][..., None], axis=2)[..., 0]
    return np.round(black + np.clip(v, 0, 1) * (white - black)).astype(np.uint16)


def chart_dng(tmp_path, pattern=(0, 1, 1, 2), cct=6504.0, **kw):
    ill = illuminant(f"{cct:g}K")
    xyz, boxes = chart.scene(ill)
    cam = xyz @ CAM.T
    white_cam = CAM @ (ill @ colour_cmfs())
    gain = 0.6 / cam.max()
    neutral = white_cam / white_cam.max()
    path = raw.write_dng(tmp_path / "chart.dng", mosaic(cam * gain, pattern), pattern=pattern, color_matrix1=CAM,
                         neutral=neutral, illuminant1=21, **kw)
    return path, xyz, boxes


def colour_cmfs():
    from nlglab.spectral import cmfs

    return cmfs()


@pytest.mark.parametrize("cct", [2000.0, 2500.0, 2856.0, 3200.0, 4300.0, 5503.0, 6504.0, 9000.0, 12000.0])
def test_cct_matches_colour(cct):
    """Own calculation (Krystek curve, nearest point in uv) against Ohno (2013) from colour-science, for comparison only."""
    xy = colour.temperature.CCT_to_xy_CIE_D(cct) if cct >= 4000 else colour.temperature.CCT_to_xy_Kang2002(cct)
    ref = colour.temperature.uv_to_CCT_Ohno2013(colour.xy_to_UCS_uv(xy))[0]
    assert abs(1e6 / raw.xy_to_cct(*xy) - 1e6 / ref) < 0.5  # mired; it becomes visible from about 5 mired


def test_cct_of_planck_points_is_exact():
    """Points on the curve itself give back their temperature."""
    for t in (1500.0, 2856.0, 5000.0, 10000.0, 14000.0):
        u, v = raw.planck_uv(t)
        x, y = 3.0 * u / (2.0 * u - 8.0 * v + 4.0), 2.0 * v / (2.0 * u - 8.0 * v + 4.0)
        assert raw.xy_to_cct(x, y) == pytest.approx(t, rel=1e-6)


@pytest.mark.parametrize("pattern", [(0, 1, 1, 2), (2, 1, 1, 0), (1, 0, 2, 1), (1, 2, 0, 1)])
def test_demosaic_flat_field_is_exact(pattern):
    pat = np.array(pattern).reshape(2, 2)
    rgb = np.array([0.3, 0.5, 0.2])
    yy, xx = np.mgrid[0:16, 0:20]
    cfa = rgb[pat[yy % 2, xx % 2]]
    out = raw.demosaic_mhc(cfa, pat)
    assert np.allclose(out, rgb, atol=1e-12)


# Values for engine tests/test_raw.cpp::demosaic_bilinear_near_clip_parity
CLIP_EDGE_PARITY = {
    (4, 4): [0.11999999731779099, 0.23999999836087227, 0.17999999970197678],
    (5, 5): [0.5624999981373549, 0.4374999962747097, 0.1875],
    (7, 5): [0.5674999989569187, 0.45250000059604645, 0.20250000059604645],
    (2, 1): [0.10999999940395355, 0.2199999988079071, 0.16499999910593033],
}


def _clip_edge_cfa() -> tuple[np.ndarray, np.ndarray]:
    """RGGB, on the left (x < 6) a dark area with a slight gradient downward, on the right blown out (1.0)."""
    pat = np.array([[0, 1], [1, 2]])
    yy, xx = np.mgrid[0:10, 0:12]
    base = np.array([0.1, 0.2, 0.15])[pat[yy % 2, xx % 2]] * (1.0 + 0.05 * yy)
    return np.where(xx >= 6, 1.0, base).astype(np.float32), pat


def test_demosaic_is_bilinear_near_clipped_values():
    # MHC undershoots the measured values at the edge to blown-out values; bilinear stays in between
    cfa, pat = _clip_edge_cfa()
    out = raw.demosaic_mhc(cfa.astype(np.float64), pat)
    dark = out[:, :6]
    assert dark.min() >= 0.1 * 0.975 and dark.max() <= 1.0
    for (y, x), want in CLIP_EDGE_PARITY.items():
        assert out[y, x] == pytest.approx(want, rel=1e-6)
    far = raw.demosaic_mhc(np.where(cfa >= 1.0, 0.9, cfa), pat)  # without blown-out values: pure MHC
    assert far[:, :6].min() < 0.1 * 0.975  # MHC leaves the range of the measured values


def test_dng_roundtrip_reads_tags_and_crop(tmp_path):
    cfa = np.full((40, 60), 500, np.uint16)
    path = raw.write_dng(tmp_path / "t.dng", cfa, color_matrix1=CAM, active_area=(2, 4, 38, 56),
                         default_crop=(2, 4, 40, 30), orientation=6)
    r = raw.read_dng(path)
    assert r.cfa.shape == (36, 52)
    assert r.crop == (4, 2, 30, 40)
    assert r.orientation == 6
    assert np.allclose(r.cfa, (500 - 64) / (1023 - 64))
    assert np.allclose(np.asarray(r.tags[50721]).reshape(3, 3), CAM, atol=1e-4)


def test_dng_black_level_deltas(tmp_path):
    """BlackLevelDeltaH/V (RAW-04) are added to BlackLevel per column/row of the active area; a delta with the wrong
    count is ignored. Same values as read_dng_applies_black_level_deltas in engine/tests/test_raw.cpp."""
    yy, xx = np.mgrid[0:8, 0:8]
    cfa = (1000 + 10 * yy + 3 * xx).astype(np.uint16)
    path = raw.write_dng(tmp_path / "d.dng", cfa, color_matrix1=CAM, white=4095,
                         black_delta_h=[3.0 * x for x in range(8)], black_delta_v=[10.0 * y for y in range(8)])
    r = raw.read_dng(path)
    assert np.allclose(r.cfa, 936.0 / (4095 - 64 - 10 * yy - 3 * xx))
    bad = raw.write_dng(tmp_path / "b.dng", cfa, color_matrix1=CAM, white=4095, black_delta_v=[10.0] * 7)
    assert np.allclose(raw.read_dng(bad).cfa, (cfa - 64.0) / (4095 - 64))


@pytest.mark.parametrize("pattern", [(0, 1, 1, 2), (1, 2, 0, 1)])
def test_raw_stage_recovers_scene_chromaticity(tmp_path, pattern):
    path, xyz, boxes = chart_dng(tmp_path, pattern)
    s = raw.develop_scene(raw.read_dng(path))
    assert s.cct == pytest.approx(6504.0, abs=60.0)
    got = chart.patch_means(s.xyz, boxes)
    ref = chart.patch_means(xyz, boxes)
    k = got[:, 1].sum() / ref[:, 1].sum()
    assert np.allclose(got, ref * k, rtol=0.01, atol=2e-3)


def test_raw_stage_meters_to_middle_gray(tmp_path):
    path, _xyz, _boxes = chart_dng(tmp_path)
    s = raw.develop_scene(raw.read_dng(path), meter="average")
    y = np.clip(s.xyz[..., 1], 0, np.percentile(s.xyz[..., 1], 99.5))
    assert y.mean() == pytest.approx(0.18, rel=1e-6)


def test_dng_load_uses_own_stage(tmp_path):
    path, _xyz, _boxes = chart_dng(tmp_path, cct=3200.0)
    scene = dng.load(path, max_size=None)
    assert scene.cct == pytest.approx(3200.0, abs=60.0)
    assert scene.xyz.shape[2] == 3


def test_rejects_compressed(tmp_path):
    path = raw.write_dng(tmp_path / "c.dng", np.zeros((8, 8), np.uint16), color_matrix1=CAM)
    data = bytearray(path.read_bytes())
    # Set Compression (259) from 1 to 6 (old, lossy JPEG): is rejected
    pos = data.find(bytes([0x03, 0x01, 0x03, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x00]))
    data[pos + 8] = 6
    path.write_bytes(bytes(data))
    with pytest.raises(ValueError):
        raw.read_dng(path)


def test_highlight_reconstruction_keeps_color():
    """Rule 5: only red blown out → red at least at the level of green/blue (white-balanced), color stays;
    all three blown out → neutral at level 1 / min(n)."""
    n = np.array([0.5, 1.0, 0.7])
    rgb = np.array([[[1.0, 0.9, 0.2], [1.0, 0.4, 0.2], [1.0, 1.0, 1.0], [0.3, 0.3, 0.3]]])
    mask = raw.reconstruct_highlights(rgb, n.copy())
    assert mask.tolist() == [[True, True, True, False]]
    assert rgb[0, 0, 0] == pytest.approx(max(1.0, 0.9 / 1.0 * 0.5))  # L = max(0.9/1, 0.2/0.7) = 0.9
    assert rgb[0, 0, 1:].tolist() == [0.9, 0.2]
    assert rgb[0, 1, 0] == 1.0  # green/blue darker: red stays at the limit, color orange instead of white
    assert np.allclose(rgb[0, 2], n / n.min())  # level 1 / min(n): not darker than the ring (RAW-02)
    assert rgb[0, 3].tolist() == [0.3, 0.3, 0.3]
    # green blown out with bright blue: green is raised above 1 (HDR)
    rgb2 = np.array([[[0.2, 1.0, 0.98]]])
    raw.reconstruct_highlights(rgb2, n.copy())
    assert rgb2[0, 0, 1] == pytest.approx(0.98 / 0.7)


# --- Opcodes (04 §3, dng_opcodes.py) -------------------------------------------------------------------------------

from nlglab.sources import dng_opcodes as opc  # noqa: E402

CM = np.array([[0.90, -0.25, -0.15], [-0.45, 1.35, 0.10], [-0.05, 0.20, 0.60]])


def _vignette(nv, nh, strength):
    v, h = np.mgrid[0:nv, 0:nh]
    r2 = ((v / (nv - 1) - 0.5) ** 2 + (h / (nh - 1) - 0.5) ** 2) / 0.5
    return 1.0 + strength * r2


def test_gain_map_flattens_shading(tmp_path):
    """Lens shading as from DngCreator: four maps (one per Bayer position, pitch 2). A shaded gray field
    becomes flat again after the compensation."""
    h, w = 120, 160
    yy, xx = np.mgrid[0:h, 0:w]
    gains = {(py, px): _vignette(9, 11, 0.8 + 0.1 * (py + px)) for py in range(2) for px in range(2)}
    flat = 0.4
    cfa = np.zeros((h, w))
    for (py, px), g in gains.items():
        gm = opc.GainMap(py, px, h, w, 0, 1, 2, 2, (0, 0), (1 / 8, 1 / 10), g[..., None])
        val = opc._map_value(gm, yy / h, xx / w, 0)
        sel = (yy % 2 == py) & (xx % 2 == px)
        cfa[sel] = flat / val[sel]
    raw_vals = np.round(64 + cfa * (1023 - 64)).astype(np.uint16)
    lst = opc.build_list([(opc.GAIN_MAP, opc.gain_map_params(g, top=py, left=px, bottom=h, right=w, row_pitch=2,
                                                             col_pitch=2)) for (py, px), g in gains.items()])
    path = raw.write_dng(tmp_path / "s.dng", raw_vals, color_matrix1=CM, illuminant1=21, opcodes={2: lst})
    r = raw.read_dng(path)
    rgb = raw.demosaic_mhc(r.cfa, r.pattern)
    opc.apply_gain_maps_cfa(rgb, r.pattern, r.opcodes.lists[2], r.opcodes.notes)
    inner = rgb[4:-4, 4:-4]
    assert np.abs(inner / flat - 1).max() < 5e-3  # rounding to 10 bit
    assert not r.opcodes.notes


def test_gain_maps_cfa_cover_first_row_and_column():
    """Maps per Bayer position (start 0/1, pitch 2): the region applies at the Bayer position of the 2×2 block. Previously
    row 0 and column 0 did not get the maps with start 1 (audit 2026-11-26)."""
    h, w = 6, 6
    gains = {(0, 0): 2.0, (0, 1): 3.0, (1, 0): 5.0, (1, 1): 7.0}
    ops = opc.parse_list(opc.build_list([(opc.GAIN_MAP, opc.gain_map_params(np.full((2, 2), g), top=py, left=px,
                                                                            bottom=h, right=w, row_pitch=2,
                                                                            col_pitch=2))
                                         for (py, px), g in gains.items()]))
    rgb = np.ones((h, w, 3))
    notes: list[str] = []
    opc.apply_gain_maps_cfa(rgb, np.array([[0, 1], [1, 2]]), ops, notes)
    assert not notes
    assert np.allclose(rgb, [2.0, 4.0, 7.0])  # green: mean of the two green positions


def test_warp_rectilinear_scales_about_center():
    h, w = 40, 60
    ramp = np.repeat(np.arange(w, dtype=float)[None, :, None], h, axis=0).repeat(3, axis=2)
    ident = opc.apply_warp(ramp, opc.Warp(np.array([[1, 0, 0, 0, 0, 0]], float), (0.5, 0.5)))
    assert np.allclose(ident, ramp)
    out = opc.apply_warp(ramp, opc.Warp(np.array([[1.1, 0, 0, 0, 0, 0]], float), (0.5, 0.5)))
    cx = w / 2
    x = np.arange(w) + 0.5
    expect = np.clip(cx + 1.1 * (x - cx) - 0.5, 0, w - 1)
    # Catmull-Rom (docs/49 RAW-06) reproduces a ramp exactly except where its taps reach past the edge (clamped)
    inner = (expect >= 1.0) & (expect <= w - 2.0)
    assert np.allclose(out[h // 2, inner, 0], expect[inner])
    # three planes: lateral chromatic aberration per color
    ca = opc.apply_warp(ramp, opc.Warp(np.array([[1.01, 0, 0, 0, 0, 0], [1, 0, 0, 0, 0, 0], [0.99, 0, 0, 0, 0, 0]]),
                                       (0.5, 0.5)))
    assert np.allclose(ca[..., 1], ramp[..., 1]) and ca[h // 2, 5, 0] < ramp[h // 2, 5, 0] < ca[h // 2, 5, 2]


def test_bad_pixels_and_unknown_opcodes(tmp_path):
    h, w = 40, 48
    raw_vals = np.full((h, w), 500, dtype=np.uint16)
    raw_vals[10, 11] = 1023
    raw_vals[20:23, 30:32] = 0
    l1 = opc.build_list([(opc.FIX_BAD_PIXELS_LIST, opc.bad_pixels_params([(10, 11)], [(20, 30, 23, 32)])),
                         (99, b"\0\0\0\0")], flags=1)
    path = raw.write_dng(tmp_path / "b.dng", raw_vals, color_matrix1=CM, illuminant1=21, opcodes={1: l1})
    r = raw.read_dng(path)
    assert np.allclose(r.cfa, (500 - 64) / (1023 - 64))
    assert any("99" in n for n in r.opcodes.notes)


# --- Denoising (denoise.py) ---------------------------------------------------------------------------------------

from nlglab.sources import denoise as dn  # noqa: E402


def _noisy(shape, level, s, o, rng):
    clean = np.full(shape, level)
    return clean, np.maximum(clean + rng.normal(0, 1, shape) * np.sqrt(s * clean + o), 0.0)



def test_denoise_keeps_mean_of_dark_flat_field():
    """RAW-05 (docs/49): Poisson-Gauss flat field at S = 2e-3, O = 1e-6 (2 and 10 photons per pixel). The mean after
    the denoiser stays within 5 %; with the algebraic inverse of the stabilization it was about S/4 too dark (-13 %
    at 4e-3). Below about 1 photon per pixel the asymptotic inverse overshoots (+14 % at 1e-3)."""
    rng = np.random.default_rng(5)
    s, o = 2e-3, 1e-6
    for level in (4e-3, 2e-2):
        noisy = rng.poisson(level / s, (256, 256, 3)) * s + rng.normal(0.0, np.sqrt(o), (256, 256, 3))
        out = dn.denoise(noisy, [(s, o)] * 3)
        assert out.mean() == pytest.approx(noisy.mean(), rel=0.05)

def test_denoise_reduces_noise_and_keeps_level():
    rng = np.random.default_rng(3)
    s, o = 4e-4, 1e-6
    clean, noisy = _noisy((128, 160, 3), 0.1, s, o, rng)
    out = dn.denoise(noisy, [(s, o)] * 3)
    assert np.abs(out.mean(axis=(0, 1)) / 0.1 - 1).max() < 0.01  # level stays
    assert out.std() < noisy.std() / 2.5
    # without NoiseProfile: noise estimated from the image
    out2 = dn.denoise(noisy, None)
    assert out2.std() < noisy.std() / 2.0 and np.abs(out2.mean() / 0.1 - 1) < 0.01


def test_denoise_keeps_edges():
    rng = np.random.default_rng(4)
    s, o = 2e-4, 1e-6
    clean = np.full((96, 128, 3), 0.05)
    clean[:, 64:] = 0.4
    noisy = np.maximum(clean + rng.normal(0, 1, clean.shape) * np.sqrt(s * clean + o), 0)
    out = dn.denoise(noisy, [(s, o)] * 3)
    row = out[48:56].mean(axis=(0, 2))
    assert row[60] < 0.12 and row[67] > 0.33  # edge stays within a few pixels


def test_night_weight():
    """Rule 5c: night weight 0 at a large, 1 at a small signal-to-noise ratio (median), continuous in between."""
    s, o = 3e-4, 2e-7
    def w(level):
        return dn.night_weight(np.full((8, 8, 3), level), [(s, o)] * 3)
    snr = lambda m: m / np.sqrt(s * m + o)  # noqa: E731
    assert w(0.1) == 0.0 and snr(0.1) > 8  # day
    assert w(5e-4) == 1.0 and snr(5e-4) < 2  # night (church: median SNR 0.6)
    mids = [w(v) for v in (2e-3, 4e-3, 8e-3)]
    assert 0 < mids[2] < mids[1] < mids[0] < 1


def test_denoise_night_stronger():
    """Rule 5c: At a small SNR the color is denoised more strongly than with the day thresholds (k = 8, upper limit 6,
    seven levels); coarse color blotches (levels 4 to 6) disappear as well. The brightness stays as in the day."""
    rng = np.random.default_rng(5)
    s, o = 3e-4, 2e-7
    clean, noisy = _noisy((192, 192, 3), 4e-4, s, o, rng)
    blot = np.repeat(np.repeat(rng.normal(0, 1, (6, 6)), 32, 0), 32, 1)  # color blotches 32 px
    noisy[..., 0] = np.maximum(noisy[..., 0] + 2e-4 * blot, 0)
    assert dn.night_weight(noisy, [(s, o)] * 3) == 1.0
    night = dn.denoise(noisy, [(s, o)] * 3)
    keep = dn.STRENGTH_NIGHT, dn.LEVELS_COLOR, dn.NOISE_CAP_NIGHT
    dn.STRENGTH_NIGHT, dn.LEVELS_COLOR, dn.NOISE_CAP_NIGHT = dn.STRENGTH, 4, dn.NOISE_CAP
    try:
        day = dn.denoise(noisy, [(s, o)] * 3)
    finally:
        dn.STRENGTH_NIGHT, dn.LEVELS_COLOR, dn.NOISE_CAP_NIGHT = keep
    def chroma(x):
        return (x[..., 0] - x[..., 2]).std()
    assert night.std() < day.std()  # brightness as in the day, only the color stronger
    assert chroma(night) < chroma(day) * 0.5


def test_denoise_night_neutral_next_to_bright():
    """Rule 5d: Next to a bright neutral area a dark neutral area stays neutral at night too (front camera,
    2026-11-16: shoulders in front of a bright wall turned green because the color was denoised in camera RGB)."""
    rng = np.random.default_rng(6)
    n = np.array([0.61, 1.0, 0.55])  # AsShotNeutral as with the front camera of the Pixel
    s, o = 1.1e-5, 4.3e-8
    level = np.full((256, 256), 5e-4)
    level[:, :80] = 0.3  # bright wall on the left
    clean = level[..., None] * n
    noisy = clean + rng.normal(0, 1, clean.shape) * np.sqrt(s * clean + o)
    assert dn.night_weight(noisy, [(s, o)] * 3) > 0.8
    def tint(out):  # White-balanced G / (R + B) / 2 in the dark strip near the wall
        a = (out / n)[:, 90:150].reshape(-1, 3).mean(0)
        return a[1] / ((a[0] + a[2]) / 2)
    assert abs(tint(dn.denoise(noisy, [(s, o)] * 3, n)) - 1) < 0.03
    assert abs(tint(dn.denoise(noisy, [(s, o)] * 3)) - 1) > 0.05  # old way: color cast


def test_noise_model_from_profile():
    pat = np.array([[0, 1], [1, 2]])
    assert dn.noise_model({51041: [1e-4, 2e-6]}, pat) == [(1e-4, 2e-6)] * 3
    m = dn.noise_model({51041: [1, 10, 2, 20, 4, 40, 3, 30]}, pat)
    assert m[0] == (1, 10) and m[1] == (3, 30) and m[2] == (3, 30)
    assert dn.noise_model({}, pat) is None


# --- Compressed DNGs (ljpeg.py) -----------------------------------------------------------------------------------

from nlglab.sources import ljpeg  # noqa: E402


@pytest.mark.parametrize("predictor", [1, 2, 3, 4, 5, 6, 7])
@pytest.mark.parametrize("components", [1, 2])
def test_ljpeg_roundtrip(predictor, components):
    rng = np.random.default_rng(predictor * 10 + components)
    img = (rng.integers(0, 1024, (17, 24)) + np.arange(24)[None, :] * 30).astype(np.uint16)
    img[3, 5] = 65535  # large jump (category 16) and 0xFF bytes in the data stream
    img[3, 6] = 0
    data = ljpeg.encode(img, components=components, predictor=predictor)
    assert np.array_equal(ljpeg.decode(data), img)


def test_ljpeg_restart_markers():
    rng = np.random.default_rng(5)
    img = rng.integers(0, 4096, (12, 20)).astype(np.uint16)
    data = ljpeg.encode(img, components=2, predictor=6, restart_rows=4)
    assert b"\xff\xd0" in data and b"\xff\xd1" in data
    assert np.array_equal(ljpeg.decode(data), img)


@pytest.mark.parametrize("predictor", [1, 4, 6])
def test_ljpeg_restart_inside_row(predictor):
    """Restart in the middle of the row: the interval starts with the start value, not with the left neighbor."""
    rng = np.random.default_rng(6)
    img = rng.integers(0, 4096, (6, 2 * 7)).astype(np.uint16)
    data = ljpeg.encode(img, components=2, predictor=predictor, restart_interval=3)
    assert np.array_equal(ljpeg.decode(data), img)


@pytest.mark.parametrize("tile,components", [((64, 48), 2), ((96, 32), 1), (None, 2)])
def test_compressed_dng_reads_like_uncompressed(tmp_path, tile, components):
    rng = np.random.default_rng(9)
    mosaic = (64 + rng.integers(0, 960, (100, 150))).astype(np.uint16)
    plain = raw.write_dng(tmp_path / "p.dng", mosaic, color_matrix1=CM, illuminant1=21)
    comp = raw.write_dng(tmp_path / "c.dng", mosaic, color_matrix1=CM, illuminant1=21, compression=7, tile=tile,
                         ljpeg_components=components, ljpeg_predictor=4)
    assert comp.stat().st_size < plain.stat().st_size
    assert np.array_equal(raw.read_dng(comp).cfa, raw.read_dng(plain).cfa)
    if tile:  # also tiled uncompressed
        tiled = raw.write_dng(tmp_path / "t.dng", mosaic, color_matrix1=CM, illuminant1=21, tile=tile)
        assert np.array_equal(raw.read_dng(tiled).cfa, raw.read_dng(plain).cfa)


def test_missing_white_level_defaults_to_bits(tmp_path, monkeypatch):
    """Without WhiteLevel, 2^BitsPerSample − 1 applies (DNG specification), not 65535 (audit 2026-11-26)."""
    rng = np.random.default_rng(3)
    mosaic = rng.integers(0, 4096, (8, 10)).astype(np.uint16)
    path = raw.write_dng(tmp_path / "w.dng", mosaic, black=(0, 0, 0, 0), color_matrix1=CM, illuminant1=21,
                         compression=7)
    read_ifd = raw._read_ifd

    def twelve_bit(data, offset, bo):  # like a 12-bit LJ92 DNG without WhiteLevel
        tags, nxt = read_ifd(data, offset, bo)
        tags.pop(50717, None)
        tags[258] = [12]
        return tags, nxt

    monkeypatch.setattr(raw, "_read_ifd", twelve_bit)
    assert np.allclose(raw.read_dng(path).cfa, mosaic / 4095)


# --- Lossy DNGs (Compression 34892) --------------------------------------------------------------------


def test_jpeg_baseline_matches_libjpeg():
    """Own decoder bit-identical with Pillow (libjpeg-turbo): 4:4:4, 4:2:2, 4:2:0, grayscale, restart markers."""
    import io

    from PIL import Image

    from nlglab.sources import jpeg_baseline

    rng = np.random.default_rng(1)
    y, x = np.mgrid[0:77, 0:131]
    img = np.stack([(x * 2) % 256, (y * 3) % 256, ((x + y) * 5) % 256], -1)
    img = np.clip(img + rng.integers(-20, 20, img.shape), 0, 255).astype(np.uint8)
    for sub, gray, extra in ((0, False, {}), (1, False, {}), (2, False, {}), (None, True, {}),
                             (2, False, {"restart_marker_blocks": 3})):
        buf = io.BytesIO()
        kw = {"quality": 85, **extra}
        if sub is not None:
            kw["subsampling"] = sub
        Image.fromarray(img[..., 0] if gray else img).save(buf, "JPEG", **kw)
        ref = np.asarray(Image.open(io.BytesIO(buf.getvalue())))
        got = jpeg_baseline.decode(buf.getvalue())
        assert np.array_equal(got[..., 0] if gray else got, ref), (sub, gray, extra)


def test_lossy_dng_reads_linear_raw():
    import sys

    sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
    from make_raw_vectors import CM_D65, lossy_scene

    rgb8, table, neutral = lossy_scene()
    with tempfile.TemporaryDirectory() as tmp:
        exact = raw.write_dng_lossy(Path(tmp) / "q100.dng", rgb8, linearization=table, color_matrix1=CM_D65,
                                    neutral=neutral, tile=(128, 128), quality=100, subsampling=0)
        r = raw.read_dng(exact)
        assert r.cfa is None and r.rgb.shape == rgb8.shape
        # Quality 100, 4:4:4: almost lossless; linearization via the table
        lin = table[rgb8.astype(int)] / 65535.0
        assert np.abs(r.rgb - lin).max() < 0.03 and np.abs(r.rgb - lin).mean() < 2e-3
        lossy = raw.write_dng_lossy(Path(tmp) / "q90.dng", rgb8, linearization=table, color_matrix1=CM_D65,
                                    neutral=neutral, tile=(128, 128), quality=90, subsampling=2)
        s_exact = raw.develop_scene(r)
        s_lossy = raw.develop_scene(raw.read_dng(lossy))
        assert abs(s_exact.cct - s_lossy.cct) < 1.0
        rel = np.abs(s_lossy.xyz - s_exact.xyz).mean() / s_exact.xyz.mean()
        assert rel < 0.03, rel


def _backlit(h: int = 60, w: int = 80) -> tuple[np.ndarray, list[float]]:
    """Bright background (window) with a dark face left of center; region of the face in 0 … 1."""
    y = np.full((h, w), 0.6)
    y[20:40, 16:40] = 0.05
    return y, [16 / w, 20 / h, 40 / w, 40 / h]


def test_meter_scale_face_region_exposes_the_face():
    y, face = _backlit()
    center = raw.meter_scale(y)
    s = raw.meter_scale(y, region=face)
    # face at 0.18 · FACE_KEY, but at most 2 EV above the center-weighted measurement
    assert s > center
    assert s == pytest.approx(min(0.18 * raw.FACE_KEY / 0.05, center * 4.0), rel=1e-9)


def test_meter_scale_face_region_within_limit():
    y = np.full((60, 80), 0.2)
    y[20:40, 16:40] = 0.1  # one stop darker: within the limit
    s = raw.meter_scale(y, region=[16 / 80, 20 / 60, 40 / 80, 40 / 60])
    assert s == pytest.approx(0.18 * raw.FACE_KEY / 0.1, rel=1e-9)
    assert raw.meter_scale(y, region=[0.5, 0.5, 0.5, 0.6]) == raw.meter_scale(y)  # empty region: as without


def _ramp(h: int = 60, w: int = 80) -> np.ndarray:
    """Gradient with a dark spot; the same values as engine tests/test_raw.cpp::meter_view_parity."""
    yy, xx = np.mgrid[0:h, 0:w]
    y = (0.01 + 0.5 * xx / w * (1 + yy / h)).astype(np.float32)
    y[20:40, 16:40] = 0.05
    return y


def test_meter_view_brings_the_image_to_the_viewfinder_value():
    y = _ramp()
    s = raw.meter_scale(y, region=[0.2, 0.3, 0.5, 0.6], view=(0.1, 1.0))  # face does not count
    assert raw.grid_meter(raw.luma_grid(y * s)) == pytest.approx(0.1, rel=1e-6)
    # independent of the scale of the raw (e.g. BaselineExposure of an HDR merge)
    assert raw.meter_scale(4 * y, view=(0.1, 1.0)) == pytest.approx(s / 4, rel=1e-6)


def test_meter_view_limit_caps_brightening():
    """docs/22 §4.1: without a tap and face at most VIEW_LIMIT_EV brighter than the own measurement, darker stays free."""
    y = _ramp()
    own = raw.meter_scale(y)
    assert raw.meter_scale(y, view=(1.0, 1.0)) > own * 2.0**raw.VIEW_LIMIT_EV  # clearly brighter without the limit
    assert raw.meter_scale(y, view=(1.0, 1.0, True)) == pytest.approx(own * 2.0**raw.VIEW_LIMIT_EV, rel=1e-12)
    assert raw.meter_scale(y, view=(0.1, 1.0, True)) == raw.meter_scale(y, view=(0.1, 1.0))  # darker: like the viewfinder
    # fixed values that engine tests/test_raw.cpp::meter_view_parity checks as well
    assert own == pytest.approx(0.7706790680521762, rel=1e-6)
    assert raw.meter_scale(y, view=(1.0, 1.0, True)) == pytest.approx(1.5413581361043525, rel=1e-6)


def test_meter_view_parity_values():
    """Fixed values that engine tests/test_raw.cpp::meter_view_parity checks as well."""
    y = _ramp()
    assert raw.luma_grid(y).shape == (48, 64)
    assert raw.grid_meter(raw.luma_grid(y)) == pytest.approx(0.23186643047685992, rel=1e-6)
    assert raw.luma_grid(y, 2.0).shape == (30, 40)  # zoom 2: only the center counts
    assert raw.grid_meter(raw.luma_grid(y, 2.0)) == pytest.approx(0.17575440197112185, rel=1e-6)


# --- Low light (docs/22 §7) ------------------------------------------------------------------------------------

LOW_TAGS = {50721: CAM.ravel().tolist(), 50778: [21]}


def _low_scene(h: int = 40, w: int = 60, ev_lo: float = -14.0, ev_hi: float = -10.0) -> np.ndarray:
    """Signal from 2^ev_lo (left) to 2^ev_hi (right), slightly tinted; the same values as
    engine tests/test_raw.cpp::low_light_parity."""
    yy, xx = np.mgrid[0:h, 0:w]
    s = 2.0 ** (ev_lo + (ev_hi - ev_lo) * xx / (w - 1))
    tint = np.stack([1.0 + 0.3 * yy / h, np.ones_like(s), 1.0 - 0.2 * yy / h], -1)
    return (s[..., None] * np.array([0.5, 1.0, 0.8]) * tint).astype(np.float32)


def test_low_light_keeps_bright_images():
    rgb = _low_scene(ev_lo=-6.0, ev_hi=-2.0)
    before = rgb.copy()
    n = np.array([0.5, 1.0, 0.8])
    out, level = raw.low_light(rgb, n, LOW_TAGS)
    assert level > raw.LOW_WB_HI
    assert np.array_equal(out, n) and np.array_equal(rgb, before)


def test_low_light_turns_noise_level_grey_and_neutral():
    """Almost black with a color error at the edge (like black level deviations): gray, white balance at the default."""
    h, w = 40, 60
    n = np.array([0.45, 1.0, 0.9])
    rgb = np.full((h, w, 3), 2.0**-14, np.float32) * n
    rgb[:, -8:, 0] += 2.0**-14  # red edge
    out, level = raw.low_light(rgb, n, LOW_TAGS)
    assert level < raw.LOW_WB_LO
    assert np.allclose(out, raw.neutral_for_cct(LOW_TAGS, raw.LOW_WB_CCT))
    _, cct = raw.camera_to_xyz(LOW_TAGS, out)
    assert cct == pytest.approx(raw.LOW_WB_CCT, abs=5)
    b = rgb / out
    assert np.allclose(b[..., 0], b[..., 1], rtol=1e-5) and np.allclose(b[..., 2], b[..., 1], rtol=1e-5)


def test_low_light_blends_white_balance_in_between():
    n = raw.neutral_for_cct(LOW_TAGS, 9000.0)
    rgb = np.full((40, 60, 3), 2.0**-12.25, np.float32) * n  # midway between LOW_WB_LO and LOW_WB_HI
    out, _ = raw.low_light(rgb, n, LOW_TAGS)
    _, cct = raw.camera_to_xyz(LOW_TAGS, out)
    assert cct == pytest.approx(1.0 / (0.5 / 9000.0 + 0.5 / raw.LOW_WB_CCT), rel=0.01)


def test_gain_is_limited(tmp_path):
    cam = np.full((64, 96, 3), 1e-4) * np.array([0.5, 1.0, 0.8])
    path = raw.write_dng(tmp_path / "dark.dng", mosaic(cam, black=4096, white=65535), black=(4096,) * 4,
                         white=65535, color_matrix1=CAM, neutral=np.array([0.5, 1.0, 0.8]), illuminant1=21)
    s = raw.develop_scene(raw.read_dng(path), view=(0.18, 1.0))
    assert s.meter_scale == pytest.approx(2.0**raw.GAIN_LIMIT_EV)


def test_low_light_parity_values():
    """Fixed values that engine tests/test_raw.cpp::low_light_parity checks as well."""
    assert raw.neutral_for_cct(LOW_TAGS, 5500.0) == pytest.approx(PARITY_NEUTRAL_5500, rel=1e-9)
    rgb = _low_scene()
    out, level = raw.low_light(rgb, np.array([0.5, 1.0, 0.8]), LOW_TAGS)
    assert level == pytest.approx(PARITY_LEVEL, rel=1e-6)
    assert out == pytest.approx(PARITY_NEUTRAL, rel=1e-6)
    for (y, x), v in PARITY_PIXELS.items():
        assert rgb[y, x] == pytest.approx(v, rel=1e-5)


PARITY_NEUTRAL_5500 = [0.4806688687501842, 1.0, 0.7216953377688815]
PARITY_LEVEL = -11.9735234046098
PARITY_NEUTRAL = [0.4721196402061917, 1.0, 0.7386923802842333]
PARITY_PIXELS = {
    (0, 0): [2.983920967380982e-05, 6.32026421953924e-05, 4.668730980483815e-05],
    (20, 10): [4.832194827031344e-05, 0.00010235106310574338, 7.560595258837566e-05],
    (39, 30): [0.0001404584472766146, 0.0002586425107438117, 0.00018107943469658494],
    (10, 45): [0.0002703639038372785, 0.0005071746418252587, 0.00038472190499305725],
    (39, 59): [0.0006311035249382257, 0.0009765625, 0.0006289062439464033],
}


def _flat_cfa(level=0.02, seed=1, h=40, w=40):
    rng = np.random.default_rng(seed)
    model = [(2.5e-5, 0.0)] * 3
    cfa = level + rng.normal(0.0, np.sqrt(2.5e-5 * level), (h, w))
    return cfa, np.array([[0, 1], [1, 2]]), model, np.array([0.5, 1.0, 0.6])


def test_hot_pixel_is_replaced_by_same_color_mean():
    cfa, pattern, model, n = _flat_cfa()
    cfa[20, 21] = 0.4  # single green pixel, the direct neighbors stay dark
    expected = np.mean([cfa[20 + dy, 21 + dx] for dy in (-2, 0, 2) for dx in (-2, 0, 2) if (dy, dx) != (0, 0)])
    mask = raw.fix_hot_pixels(cfa, pattern, model, n)
    assert mask.sum() == 1 and mask[20, 21]
    assert cfa[20, 21] == pytest.approx(expected)


def test_hot_pixel_keeps_noise_point_lights_and_clipping():
    cfa, pattern, model, n = _flat_cfa()
    before = cfa.copy()
    assert not raw.fix_hot_pixels(cfa, pattern, model, n).any()  # noise alone is not a defect
    assert np.array_equal(cfa, before)
    cfa[9:12, 9:12] += 0.3   # point light: part of it also falls on the direct neighbors, ring too bright
    cfa[10, 10] = 0.6
    cfa[30, 30] = 1.0        # blown out (≥ CLIP in the 3×3 field)
    cfa[2, 2] = cfa[0, 0] = 0.5  # at the edge (distance < 2) everything stays
    before = cfa.copy()
    assert not raw.fix_hot_pixels(cfa, pattern, model, n).any()
    assert np.array_equal(cfa, before)


def test_hot_pixel_needs_noise_model():
    cfa, pattern, _, n = _flat_cfa()
    cfa[20, 21] = 0.4
    assert not raw.fix_hot_pixels(cfa, pattern, None, n).any()


# --- Hue of pure colors (raw.hue_smooth) ---------------------------------------------------------------------------

HUE_TAGS = {50721: list(CAM.ravel()), 50778: [21]}
HUE_NEUTRAL = np.array([0.5, 1.0, 0.8])
# Camera RGB after hue_smooth at (y, x); the same values in engine tests/test_raw.cpp::hue_smooth_parity
HUE_PARITY = {
    (4, 5): [5.079145908355713, 24.22452735900879, 7.562037467956543],
    (8, 9): [4.9197564125061035, 24.177438735961914, 7.546178817749023],
    (13, 14): [5.100550651550293, 24.230850219726562, 7.564167022705078],
    (10, 12): [4.902041912078857, 24.172204971313477, 7.5444159507751465],
}


def _hue_scene(w: int = 30, h: int = 20) -> np.ndarray:
    """White-balanced sRGB: gray field, in it a very bright green light (x 5–14, y 4–13) whose red
    "noises" deterministically, and a thin red line (y 17); back to camera RGB. The same scene is checked by engine
    tests/test_raw.cpp::hue_smooth_parity."""
    yy, xx = np.mgrid[0:h, 0:w]
    s = np.full((h, w, 3), 0.2)
    light = (xx >= 5) & (xx < 15) & (yy >= 4) & (yy < 14)
    noise = 0.08 * np.sin(1.7 * xx + 2.3 * yy)
    s[light] = np.stack([noise[light] * 30.0, np.full(light.sum(), 30.0), np.full(light.sum(), 3.0)], -1)
    s[17, 3:27] = [4.0, 0.1, 0.05]
    m = raw.hue_smooth_matrix(HUE_TAGS, HUE_NEUTRAL)
    return (s @ np.linalg.inv(m).T).astype(np.float32)


def _hue_srgb(rgb: np.ndarray) -> np.ndarray:
    return rgb.astype(float) @ raw.hue_smooth_matrix(HUE_TAGS, HUE_NEUTRAL).T


def test_hue_smooth_maps_neutral_to_grey():
    m = raw.hue_smooth_matrix(HUE_TAGS, HUE_NEUTRAL)
    assert m @ HUE_NEUTRAL == pytest.approx(np.full(3, (m @ HUE_NEUTRAL)[1]), rel=1e-3)  # sRGB matrix to 4 digits


def test_hue_smooth_leaves_ordinary_colours():
    rgb = _hue_scene()
    rgb[4:14, 5:15] = rgb[0, 0] * np.array([1.3, 1.0, 0.8], np.float32)  # no pure light, only gray and moderate color
    rgb[17] = rgb[0, 0]
    before = rgb.copy()
    raw.hue_smooth(rgb, raw.hue_smooth_matrix(HUE_TAGS, HUE_NEUTRAL))
    assert np.array_equal(rgb, before)


def test_hue_smooth_calms_noisy_light_and_keeps_brightness():
    rgb = _hue_scene()
    before = _hue_srgb(rgb)
    raw.hue_smooth(rgb, raw.hue_smooth_matrix(HUE_TAGS, HUE_NEUTRAL))
    after = _hue_srgb(rgb)
    inner = (slice(6, 12), slice(7, 13))
    assert np.std(after[inner][..., 0]) < 0.3 * np.std(before[inner][..., 0])  # red hardly jumps anymore
    assert after[inner][..., 1] == pytest.approx(before[inner][..., 1], rel=1e-5)  # brightest channel stays
    assert after[0, 0] == pytest.approx(before[0, 0], rel=1e-6)  # gray stays


def test_hue_smooth_keeps_thin_line_and_grey_next_to_it():
    rgb = _hue_scene()
    before = _hue_srgb(rgb)
    raw.hue_smooth(rgb, raw.hue_smooth_matrix(HUE_TAGS, HUE_NEUTRAL))
    after = _hue_srgb(rgb)
    assert after[17, 3:27] == pytest.approx(before[17, 3:27], rel=1e-5, abs=1e-6)  # line keeps its color
    assert after[16, 3:27] == pytest.approx(before[16, 3:27], rel=1e-6)  # gray next to it stays gray


# Near-black pixel above the light (camera RGB; white-balanced sRGB ≈ (0.00056, −0.03, −0.27), q ≈ (1, −53, −480))
HUE_DARK = (3, 9)
HUE_DARK_RGB = [-0.006430300418287516, -0.05319332331418991, -0.1608753800392151]
# Camera RGB after hue_smooth with the near-black pixel; the same values in engine tests/test_raw.cpp::hue_smooth_near_black
HUE_DARK_PARITY = {
    (4, 9): [7.018959999084473, 24.18079948425293, 4.448034286499023],
    (4, 10): [6.901817798614502, 24.210758209228516, 4.782549858093262],
}


def test_hue_smooth_near_black_pixel_does_not_spread():
    """A near-black pure pixel has q down to −480 without a lower bound; its box mean made the light next to it
    deep negative (blue about −15000 at brightness 30). With q ≥ HUE_Q_MIN no channel leaves [−1, 1] × the brightest."""
    rgb = _hue_scene()
    rgb[HUE_DARK] = HUE_DARK_RGB
    raw.hue_smooth(rgb, raw.hue_smooth_matrix(HUE_TAGS, HUE_NEUTRAL))
    s = _hue_srgb(rgb)[3:6, 7:12]
    assert (np.abs(s) <= 1.0001 * s.max(axis=-1, keepdims=True)).all()
    for (y, x), want in HUE_DARK_PARITY.items():
        assert rgb[y, x] == pytest.approx(want, rel=1e-5)


def test_hue_smooth_parity_values():
    """Fixed values that engine tests/test_raw.cpp::hue_smooth_parity checks as well."""
    m = raw.hue_smooth_matrix(HUE_TAGS, HUE_NEUTRAL)
    rgb = _hue_scene()
    raw.hue_smooth(rgb, m)
    for (y, x), want in HUE_PARITY.items():
        assert rgb[y, x] == pytest.approx(want, rel=1e-5)
