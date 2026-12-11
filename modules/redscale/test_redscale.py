"""Lab test of the redscale (modules/redscale/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg


def _ctx(n):
    p = np.full((n, 2), 0.5)
    return {"p": p, "px": p * 100.0}


def _rgb(xyz):
    return np.asarray(xyz, np.float64) @ reg.LAB["redscale"].XYZ_TO_SRGB.T


def _xyz(rgb):
    return np.asarray(rgb, np.float64) @ reg.LAB["redscale"].SRGB_TO_XYZ.T


def _run(xyz, **u):
    return reg.LAB["redscale"].exposure_light(xyz, _ctx(len(xyz)), dict({"amount": 1.0, "ev": 0.0}, **u))


def test_off_is_identity():
    xyz = np.full((3, 3), 0.3, np.float32)
    assert reg.LAB["redscale"].exposure_light(xyz, _ctx(3), {"amount": 0.0, "ev": 2.0}) is xyz
    assert np.array_equal(reg.apply_hook("exposure.light", xyz, _ctx(3), {}), xyz)


def test_layers_attenuated_red_most_blue_least():
    lt = reg.LAB["redscale"].log2_transmission()
    assert lt[0] > lt[1] > lt[2]
    assert -1.5 < lt[0] < 0.0  # red layer: only base and anti-halation in front (minus the normal loss)
    assert -2.5 < lt[1] < -1.0  # green layer: also behind the red layer
    assert lt[2] < -7.0  # blue layer: behind both layers and the yellow filter, almost no light


def test_band_scaling_and_ev():
    white = _xyz([[1.0, 1.0, 1.0]])
    lt = reg.LAB["redscale"].log2_transmission()
    out = _rgb(_run(white, ev=1.5))[0]
    # 4-digit matrices of the core are not exact inverses: small cross talk
    np.testing.assert_allclose(np.log2(out), lt + 1.5, atol=5e-3)
    assert out[0] > out[1] > 100.0 * out[2]  # the image tips to red, orange and yellow
    # amount blends in log: half the attenuation at amount 0.5
    half = _rgb(_run(white, amount=0.5))[0]
    np.testing.assert_allclose(np.log2(half), 0.5 * lt, atol=5e-3)


def test_linear_in_the_light():
    rng = np.random.default_rng(3)
    a, b = rng.uniform(0.0, 1.0, (2, 16, 3))
    np.testing.assert_allclose(_run(a + 2.0 * b, ev=1.0), _run(a, ev=1.0) + 2.0 * _run(b, ev=1.0), rtol=1e-6, atol=1e-9)
