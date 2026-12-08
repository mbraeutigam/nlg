"""Lab test of the reticulation (modules/reticulation/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 120, 160
UM = 10.0  # µm per pixel


def _px():
    yy, xx = np.mgrid[0:H, 0:W]
    return np.stack([xx + 0.5, yy + 0.5], axis=-1)


def _u(**over):
    u = {"amount": 0.0, "cell_um": 120.0, "um_per_px": UM}
    u.update(over)
    return u


def test_off_is_identity():
    lab = reg.LAB["reticulation"]
    dens = np.full((H, W, 3), 0.8, np.float32)
    ctx = {"log_h": np.zeros_like(dens), "px": _px()}
    assert lab.negative_density(dens, ctx, _u()) is dens
    assert np.array_equal(reg.apply_hook("negative.density", dens, ctx, {"um_per_px": UM}), dens)


def test_hash_is_lowbias32_of_the_grain():
    """Same integer hash as the cell grain (modules/grain/cells.py), so the GPU computes the same cells."""
    from nlg_modules.grain import cells

    x = np.random.default_rng(1).integers(0, 2**32, 1000, dtype=np.uint64).astype(np.uint32)
    assert np.array_equal(reg.LAB["reticulation"].hash_u32(x), cells.hash32(x))


def test_network_of_thin_lines_scaled_by_density():
    lab = reg.LAB["reticulation"]
    px = _px()
    ctx = {"log_h": np.zeros((H, W, 3)), "px": px}
    dens = np.zeros((H, W, 3), np.float32)
    dens[..., 0], dens[..., 1], dens[..., 2] = 0.0, 0.5, 1.5
    out = lab.negative_density(dens, ctx, _u(amount=1.0))
    gain = out[..., 2] / dens[..., 2] - 1.0
    assert np.all(out[..., 0] == 0.0)  # no density, no extra density
    np.testing.assert_allclose(out[..., 1] / 0.5 - 1.0, gain, atol=1e-6)  # the same factor in every layer
    assert np.all(gain >= 0.0) and gain.max() > 0.4
    lines = gain > 0.1
    assert 0.05 < lines.mean() < 0.6  # a network of lines, not a veil
    assert (gain < 0.01).mean() > 0.3  # cell interiors stay free


def test_cell_size_sets_the_scale():
    """The network is self-similar: twice the cell size is the same pattern at twice the distance (line width ∝ cell)."""
    lab = reg.LAB["reticulation"]
    um = _px() * UM
    np.testing.assert_allclose(lab.network(um, 120.0, 1, UM), lab.network(2.0 * um, 240.0, 1, UM), atol=1e-9)
    assert not np.allclose(lab.network(um, 120.0, 1, UM), lab.network(um, 240.0, 1, UM), atol=0.05)


def test_lines_below_a_pixel_keep_their_mean():
    """At a coarse pixel the line widens to 0.7 px and gets weaker: the mean density stays about the same."""
    lab = reg.LAB["reticulation"]
    rng = np.random.default_rng(3)
    um = rng.uniform(0, 20000, (200000, 2))
    fine = lab.network(um, 60.0, 1, 1.0).mean()
    coarse = lab.network(um, 60.0, 1, 20.0).mean()
    assert abs(coarse - fine) < 0.15 * fine
