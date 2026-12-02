"""Burst merge in Bayer space (04 §3, merge.py)."""

from __future__ import annotations

import numpy as np

from nlglab.sources import merge, raw
from nlglab.sources import dng_opcodes as opc

CM = np.array([[0.90, -0.25, -0.15], [-0.45, 1.35, 0.10], [-0.05, 0.20, 0.60]])


def _scene(h, w, rng):
    """Natural-looking, non-periodic structure: soft blobs of different sizes and hard edges."""
    from scipy.ndimage import gaussian_filter

    img = np.full((h, w), 0.3)
    for sigma, amp in ((12, 0.25), (4, 0.12), (1.5, 0.05)):
        img += amp * gaussian_filter(rng.normal(0, 1, (h, w)), sigma) * sigma
    yy, xx = np.mgrid[0:h, 0:w]
    img += 0.15 * ((xx - 0.6 * yy) > 80)
    return np.clip(img, 0.02, 0.95)


def _burst(n, shifts, s, o, moving=None, seed=1):
    rng = np.random.default_rng(seed)
    big = _scene(200, 260, rng)
    frames, clean = [], None
    for k in range(n):
        dy, dx = shifts[k]
        c = big[20 + dy : 20 + dy + 160, 20 + dx : 20 + dx + 220].copy()
        if moving is not None and k == n - 1:
            c[60:100, 80:120] = 0.9  # object in one frame only
        if k == 0:
            clean = c.copy()
        frames.append(np.clip(c + rng.normal(0, 1, c.shape) * np.sqrt(s * c + o), 0, 1))
    return frames, clean


def test_merge_aligns_and_reduces_noise():
    s, o = 2e-4, 1e-5
    shifts = [(0, 0), (2, -2), (-4, 2), (2, 4), (0, -6)]
    frames, clean = _burst(5, shifts, s, o)
    res = merge.merge(frames, 0, (s, o))
    # shifts of inner tiles: frame k shows the content offset by shifts[k], it is read at −shifts[k]
    for k in range(1, 5):
        inner = res.shifts[k, 1:-1, 1:-1].reshape(-1, 2)
        assert (inner == -np.array(shifts[k])).all(axis=1).mean() > 0.9, (k, inner[:5])  # rest: flat areas
    err_ref = (frames[0] - clean)[16:-16, 16:-16].std()
    err = (res.cfa - clean)[16:-16, 16:-16].std()
    assert err < 0.55 * err_ref  # ≈ 1/√5
    assert 3.5 < res.n_eff <= 5.0


def test_merge_rejects_motion():
    s, o = 2e-4, 1e-5
    frames, clean = _burst(4, [(0, 0), (2, 0), (0, 2), (2, 2)], s, o, moving=True, seed=2)
    res = merge.merge(frames, 0, (s, o))
    region = res.cfa[64:96, 84:116]
    assert np.abs(region - clean[64:96, 84:116]).mean() < 0.02  # no ghost image
    assert res.weights[3].min() < 0.1 and np.median(res.weights[3]) > 0.8


def test_merge_dngs_roundtrip(tmp_path):
    s, o = 2e-4, 1e-5
    frames, _ = _burst(3, [(0, 0), (2, 2), (-2, 0)], s, o, seed=3)
    paths = []
    gm = opc.build_list([(opc.GAIN_MAP, opc.gain_map_params(np.ones((3, 3)), bottom=160, right=220))])
    for k, f in enumerate(frames):
        mosaic = np.round(64 + f * (1023 - 64)).astype(np.uint16)
        paths.append(raw.write_dng(tmp_path / f"f{k}.dng", mosaic, color_matrix1=CM, illuminant1=21,
                                   neutral=(0.5, 1.0, 0.7), noise_profile=[(s, o)] * 3, opcodes={2: gm},
                                   default_crop=(4, 2, 200, 150)))
    res, ref = merge.merge_dngs(paths, 0, tmp_path / "merged.dng")
    m = raw.read_dng(tmp_path / "merged.dng")
    assert np.abs(m.cfa - res.cfa).max() <= 0.5 / (65535 - raw.MERGED_BLACK) + 1e-9  # 16 bit, black MERGED_BLACK
    assert m.crop == ref.crop and np.array_equal(m.pattern, ref.pattern)
    assert m.opcodes.lists.get(2) and m.tags[50728] == ref.tags[50728]
    assert abs(m.tags[51041][0] - s / res.n_eff) < 1e-12
    sc = raw.develop_scene(m)
    assert sc.xyz.shape == (150, 200, 3)


def test_patch_keeps_bayer_phase_beyond_edge():
    """Crop beyond the edge (cfa=True): every value comes from a pixel of the same Bayer color."""
    h, w = 10, 12
    yy, xx = np.mgrid[0:h, 0:w]
    phase = (yy % 2) * 2 + (xx % 2)
    for y, x in ((-5, -3), (h - 4, w - 5), (-1, w - 2), (h - 1, -4)):
        p = merge._patch(phase.astype(float), y, x, 9, 7, cfa=True)
        py, px = np.mgrid[y : y + 9, x : x + 7]
        assert (p == (py % 2) * 2 + (px % 2)).all(), (y, x)


def test_merge_keeps_colour_at_edge_with_large_shift():
    """Strong camera shake: tiles at the edge read beyond the edge, red must not pick up green there."""
    s, o = 2e-4, 1e-5
    rng = np.random.default_rng(4)
    big = _scene(240, 300, rng)
    colour = np.array([[0.6, 0.2], [0.4, 0.6]])  # G R / B G
    frames = []
    for dy, dx in ((0, 0), (12, 10), (-12, -10), (14, -12)):
        c = big[40 + dy : 40 + dy + 160, 40 + dx : 40 + dx + 220] * np.tile(colour, (80, 110))
        frames.append(np.clip(c + rng.normal(0, 1, c.shape) * np.sqrt(s * c + o), 0, 1))
    res = merge.merge(frames, 0, (s, o))
    for sl in (np.s_[-14:, :], np.s_[:14, :], np.s_[:, -14:], np.s_[:, :14]):  # edges, starting at an even index
        b = res.cfa[sl]
        r_g = b[0::2, 1::2].mean() / b[0::2, 0::2].mean()
        b_g = b[1::2, 0::2].mean() / b[1::2, 1::2].mean()
        assert abs(r_g - 0.2 / 0.6) < 0.01 and abs(b_g - 0.4 / 0.6) < 0.01, (sl, r_g, b_g)
