"""Lab test of the uneven development (modules/uneven_dev/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 200, 300
UM = 36000.0 / W  # 35 mm film: long side 36 mm


def _px():
    yy, xx = np.mgrid[0:H, 0:W]
    return np.stack([xx + 0.5, yy + 0.5], axis=-1)


def _u(**over):
    u = {"mottle": 0.0, "surge": 0.0, "scale_mm": 4.0, "um_per_px": UM, "width": W, "height": H}
    u.update(over)
    return u


def _run(dens, **over):
    return reg.LAB["uneven_dev"].negative_density(dens, {"log_h": np.zeros_like(dens), "px": _px()}, _u(**over))


def test_off_is_identity():
    dens = np.full((H, W, 3), 0.8, np.float32)
    assert _run(dens) is dens
    ctx = {"log_h": np.zeros_like(dens), "px": _px()}
    assert np.array_equal(reg.apply_hook("negative.density", dens, ctx, {"um_per_px": UM, "width": W, "height": H}),
                          dens)


def test_hash_is_lowbias32_of_the_grain():
    from nlg_modules.grain import cells

    x = np.random.default_rng(2).integers(0, 2**32, 1000, dtype=np.uint64).astype(np.uint32)
    assert np.array_equal(reg.LAB["uneven_dev"]._hash(x), cells.hash32(x))


def test_mottle_is_smooth_blotches_of_the_given_size():
    dens = np.full((H, W, 3), 1.0, np.float32)
    k = _run(dens, mottle=1.0)[..., 1]
    assert abs(k.mean() - 1.0) < 0.03  # no overall shift
    assert 0.02 < k.std() < 0.1 and k.min() >= 0.85 and k.max() <= 1.15
    # low frequency: neighbouring pixels nearly equal, 4 mm apart clearly different
    step = 4000.0 / UM
    assert np.abs(np.diff(k, axis=1)).max() < 0.02
    assert np.abs(k[:, int(step):] - k[:, :-int(step)]).mean() > 0.3 * k.std()
    # larger blotches: smaller differences between neighbours
    k_large = _run(dens, mottle=1.0, scale_mm=16.0)[..., 1]
    assert np.abs(np.diff(k_large, axis=1)).mean() < 0.5 * np.abs(np.diff(k, axis=1)).mean()


def test_surge_marks_along_the_long_edges():
    dens = np.full((H, W, 3), 1.0, np.float32)
    k = _run(dens, surge=1.0)[..., 0]
    # landscape frame: the long edges are top and bottom; extra density there, none in the middle
    assert k[0].mean() > 1.15 and k[-1].mean() > 1.15
    assert abs(k[H // 2].mean() - 1.0) < 0.01
    assert k[H // 2, 0] < 1.01 and k[H // 2, -1] < 1.01  # nothing at the short edges
    # tongues opposite the perforations: periodic along the edge with the pitch 4.75 mm
    row = k[8] - 1.0
    assert row.max() > 1.5 * row.min()
    # portrait frame: the long edges are left and right
    kp = reg.LAB["uneven_dev"].negative_density(
        np.ones((W, H, 3)), {"px": np.swapaxes(_px(), 0, 1)[..., ::-1]},
        dict(_u(surge=1.0), width=H, height=W))[..., 0]
    assert kp[:, 0].mean() > 1.15 and kp[:, -1].mean() > 1.15
    assert kp[0, H // 2] < 1.01 and kp[W // 2, H // 2] < 1.01


def test_crop_moves_the_edges_inward():
    dens = np.full((H, W, 3), 1.0, np.float32)
    k = _run(dens, surge=1.0, frame_h=0.8)[..., 0]
    edge = int(0.1 * H)  # the crop starts 10 % below the top
    assert k[edge].mean() > 1.15 and k[edge].mean() > k[edge + 20].mean() + 0.05
    assert np.all(k[:edge] >= k[edge] - 1e-9)  # outside the crop: like at the edge (cut away later)


def test_extra_density_follows_the_density():
    dens = np.zeros((H, W, 3), np.float32)
    dens[..., 1] = 0.5
    dens[..., 2] = 2.0
    out = _run(dens, mottle=1.0, surge=1.0)
    assert np.all(out[..., 0] == 0.0)
    np.testing.assert_allclose(out[..., 2], 4.0 * out[..., 1], rtol=1e-6)
