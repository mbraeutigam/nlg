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


def test_black_and_white_kind():
    # kind 1: grey image of the infrared; foliage light, blue sky dark, gray stays gray
    foliage, sky, gray = _run([[0.05, 0.10, 0.03], [0.10, 0.20, 0.50], [0.2, 0.2, 0.2]], kind=1.0)
    for c in (foliage, sky, gray):
        np.testing.assert_allclose(c, c[0], atol=2e-3)
    np.testing.assert_allclose(gray, 0.2, atol=2e-3)
    y = np.array([0.2126, 0.7152, 0.0722])
    assert foliage[0] > 3.0 * (np.array([0.05, 0.10, 0.03]) @ y)  # foliage much lighter than its luminance
    assert sky[0] < 0.25 * (np.array([0.10, 0.20, 0.50]) @ y)  # clear sky more than 2 EV darker
    half = _run([[0.05, 0.10, 0.03]], kind=0.5)[0]
    np.testing.assert_allclose(half, 0.5 * (_run([[0.05, 0.10, 0.03]], kind=0.0)[0] + foliage), atol=1e-9)
    # foliage still acts in the black-and-white kind
    assert _run([[0.05, 0.10, 0.03]], kind=1.0, foliage=2.0)[0, 0] > 1.5 * _run([[0.05, 0.10, 0.03]], kind=1.0, foliage=0.5)[0, 0]


def test_base_glow_only_for_the_black_and_white_kind():
    glow = reg.LAB["infrared"].base_glow
    assert glow({"amount": 1.0, "kind": 0.0, "glow": 1.0}) == 0.0  # color infrared: halation of the film
    assert glow({"amount": 0.0, "kind": 1.0, "glow": 1.0}) == 0.0  # module off
    assert glow({"amount": 1.0, "kind": 1.0, "glow": 1.0}) == 1.0
    assert glow({"amount": 0.5, "kind": 1.0, "glow": 0.5}) == 0.25
    assert reg.DEFAULTS["infrared.glow"] == 1.0 and reg.DEFAULTS["infrared.amount"] == 0.0
