"""Lab test of the metal toning (modules/metal_toning/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg
from nlglab.spectral import WL, cmfs, illuminant

GREY = np.repeat(np.array([0.9, 0.4, 0.1, 0.02])[:, None], 3, axis=1)


def _run(c=GREY, **u):
    u = dict({"amount": 1.0, "kind": 0.0}, **u)
    return reg.LAB["metal_toning"].print_color(c, {"px": np.zeros((len(c), 2))}, u)


def _norm(e):
    return e / np.interp(550.0, WL, e)


def _band(centre, width):
    return np.exp(-(((WL - centre) / width) ** 2))


def test_off_is_identity():
    assert _run(amount=0.0) is GREY
    assert np.array_equal(reg.apply_hook("print.color", GREY, {"px": np.zeros((4, 2))}, {}), GREY)


def test_density_table_follows_from_the_spectra():
    """Table DENSITY: the spectrum of the compound (normalized at 550 nm, times its covering power) at silver
    density 0.75 under D65, converted to linear sRGB."""
    iron_blue = _norm(0.12 + 1.2 * _band(640.0, 115.0))  # as in modules/toning
    thin_sulfide = _norm(0.15 + 1.4 * np.exp(-(WL - 400.0) / 70.0))
    spectra = {
        "gold": 1.05 * _norm(0.95 + 0.25 * _band(630.0, 90.0)),
        "gold_sepia": 0.9 * _norm(0.30 + 1.0 / (1.0 + np.exp((WL - 575.0) / 18.0)) + 0.5 * _band(400.0, 70.0)),
        "copper": 0.9 * _norm(0.55 + 0.75 * _band(480.0, 90.0)),
        "green": 1.05 * (0.45 * thin_sulfide + 0.55 * iron_blue),
    }
    to_rgb = np.array([[3.2406, -1.5372, -0.4986], [-0.9689, 1.8758, 0.0415], [0.0557, -0.2040, 1.0570]])
    weights = cmfs() * np.asarray(illuminant("D65"))[:, None]
    lab = reg.LAB["metal_toning"]
    for row, name in zip(lab.DENSITY, lab.KINDS):
        rgb = (10.0 ** (-0.75 * spectra[name]) @ weights) @ to_rgb.T / (weights.sum(axis=0) @ to_rgb.T)
        np.testing.assert_allclose(row, -np.log10(rgb) / 0.75, atol=0.01, err_msg=name)


def test_hues_of_the_toners():
    gold, gold_sepia, copper, green = (_run(kind=float(k)) for k in range(4))
    mid = 2  # Y = 0.1
    assert gold[mid, 2] > gold[mid, 1] > gold[mid, 0]  # blue-black
    assert gold_sepia[mid, 0] > 2.0 * gold_sepia[mid, 1] > 2.5 * gold_sepia[mid, 2]  # orange-red
    assert copper[mid, 0] > 1.5 * copper[mid, 1] > 1.5 * copper[mid, 2]  # red-brown
    assert green[mid, 1] > 1.5 * green[mid, 0] and green[mid, 1] > 1.5 * green[mid, 2]


def test_partial_toning_and_paper_white():
    white = np.ones((1, 3))
    np.testing.assert_array_equal(_run(white, kind=1.0), white)  # no silver, no color
    # half of the silver converted: half of the density change
    full, half = np.log10(_run(kind=2.0)), np.log10(_run(kind=2.0, amount=0.5))
    np.testing.assert_allclose(half, 0.5 * (full + np.log10(GREY)), atol=1e-9)
    # between two toners the densities mix
    mix = np.log10(_run(kind=2.5))
    np.testing.assert_allclose(mix, 0.5 * (full + np.log10(_run(kind=3.0))), atol=1e-9)
