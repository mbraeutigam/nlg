"""Lab test of the color infrared film (modules/infrared/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg


def _ctx(n):
    p = np.full((n, 2), 0.5)
    return {"p": p, "px": p * 100.0}


def _run(rgb, **u):
    lab = reg.LAB["infrared"]
    xyz = np.asarray(rgb, np.float64) @ lab.SRGB_TO_XYZ.T
    out = lab.exposure_light(xyz, _ctx(len(xyz)), dict({"amount": 1.0, "foliage": 1.0}, **u))
    return out @ lab.XYZ_TO_SRGB.T


def test_off_is_identity():
    xyz = np.full((4, 3), 0.3, np.float32)
    assert reg.LAB["infrared"].exposure_light(xyz, _ctx(4), {"amount": 0.0, "foliage": 1.0}) is xyz
    assert np.array_equal(reg.apply_hook("exposure.light", xyz, _ctx(4), {"width": 100, "height": 100}), xyz)


def test_false_color_mapping():
    # foliage → red, red object → green (with infrared: yellow), blue sky → blue/violet, gray stays gray
    foliage, red, sky, gray = _run([[0.05, 0.10, 0.03], [0.5, 0.05, 0.05], [0.10, 0.20, 0.50], [0.2, 0.2, 0.2]])
    assert foliage[0] > 2.0 * foliage[2] and foliage[0] > 2.5 * foliage[1]
    assert red[1] > red[0] > 5.0 * red[2]
    assert sky[2] > sky[0] > sky[1]
    np.testing.assert_allclose(gray, 0.2, atol=2e-3)


def test_foliage_control_only_acts_on_green():
    weak = _run([[0.05, 0.10, 0.03], [0.5, 0.05, 0.05]], foliage=0.0)
    strong = _run([[0.05, 0.10, 0.03], [0.5, 0.05, 0.05]], foliage=2.0)
    assert strong[0, 0] > 3.0 * weak[0, 0]
    np.testing.assert_allclose(strong[1], weak[1], atol=1e-9)
