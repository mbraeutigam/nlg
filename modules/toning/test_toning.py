"""Lab test of the toning (modules/toning/lab.py, via the generated registry nlglab.gen.modules): pure bake module that
recomputes paper_view. The same constructed paper as pack_bake_toning_direct in engine/tests/test_pack.cpp."""

import numpy as np
import pytest

from nlglab.gen import modules as reg
from nlglab.module_bake import BakeContext, BakeOut

WL = np.arange(380.0, 781.0, 5.0)
BAND = np.where(WL < 500.0, 2, np.where(WL < 600.0, 1, 0))  # channel per wavelength (0 = red, 2 = blue)
DMAX, RS = 2.0, 0.04
PAPER = {"dmax": DMAX, "rSurface": RS, "toRgb": np.eye(3).tolist()}
DYES = np.zeros((3, len(WL)))
DYES[0] = 1.0  # silver neutral
VIEW = np.zeros((len(WL), 3))
VIEW[np.arange(len(WL)), BAND] = 1.0
VIEW /= VIEW.sum(axis=0)  # mean per band
ARRAYS = {"paper_dyes": DYES, "paper_base": np.zeros(len(WL)), "view_weights": VIEW}
SEPIA = {"toner": "sepia", "strength": 1.0, "bleach": 1.0}


def _ctx(kind: str = "paper") -> BakeContext:
    return BakeContext(kind=kind, oinfo={"paper": PAPER}, oarr=lambda n: ARRAYS[n], wl=WL)


def _bake(values: dict, kind: str = "paper", **kw) -> tuple[dict, dict]:
    m, arrays = {"modules": {}, "output": {"kind": kind}}, {"paper_view": np.zeros((3, 4)), "b_lut": np.ones(2)}
    reg.LAB["toning"].bake_from_pack(_ctx(kind), values, BakeOut("toning", m, arrays, **kw))
    return m, arrays


def test_bake_writes_declared_only():
    with pytest.raises(ValueError, match="toning.paper_view"):
        _bake(SEPIA, out={}, writes=())
    m, _ = _bake(SEPIA)
    assert m["modules"]["toning"] == {"selected": True, "values": {}}  # no baked values


def test_bake_needs_paper():
    # Toning only with black-and-white paper (like Pack::bake: error, no image)
    for kind in ("scan", "print", "projection", "neutral"):
        with pytest.raises(ValueError, match="toning needs a black-and-white paper"):
            _bake(SEPIA, kind)


def test_bake_replaces_paper_view_only():
    # Only paper_view is replaced, other tables and the manifest stay; shape (3, N_D) like the core
    from nlglab.pack_basis import N_D

    m, arrays = _bake(SEPIA)
    assert set(arrays) == {"paper_view", "b_lut"} and np.array_equal(arrays["b_lut"], np.ones(2))
    assert m == {"modules": {"toning": {"selected": True, "values": {}}}, "output": {"kind": "paper"}}
    pv = arrays["paper_view"].astype(float)
    assert pv.shape == (3, N_D)
    # Sepia, strength 1: all silver becomes sulfide (covers 0.9); averaged per band by hand
    sepia = reg.LAB["toning"].SPECTRA["sepia"]
    d = np.linspace(0.0, DMAX * 1.05, N_D)
    refl = 10.0 ** -(0.9 * d[:, None] * sepia[None]) * (1.0 - RS) + RS
    want = np.stack([refl[:, BAND == c].mean(axis=1) for c in range(3)])
    np.testing.assert_allclose(pv, want, rtol=1e-3, atol=1e-4)
    j1 = int(round(1.0 / (DMAX * 1.05) * (N_D - 1)))
    assert pv[0, j1] > pv[2, j1] + 0.1  # warm: red above blue at D = 1
    # Iron blue cools and tints the paper white; without strength the toning has no effect
    _, blau = _bake({"toner": "eisenblau", "strength": 0.7, "bleach": 1.0})
    assert blau["paper_view"][2, j1] > blau["paper_view"][0, j1] and blau["paper_view"][2, 0] > blau["paper_view"][0, 0]
    _, zero = _bake(dict(SEPIA, strength=0.0))
    silver = 10.0 ** -(d[:, None] * np.ones(len(WL))[None]) * (1.0 - RS) + RS
    np.testing.assert_allclose(zero["paper_view"].astype(float), np.stack([silver.mean(axis=1)] * 3), rtol=1e-3)


def test_spectra_match_pack_way():
    # The plugin (exact path) and the baking from the pack (toner_spectra) use the same spectra
    from nlglab.spectral import WL as LAB_WL

    lab = reg.LAB["toning"]
    for name, e in lab.toner_spectra(LAB_WL).items():
        np.testing.assert_allclose(lab.SPECTRA[name], e, rtol=1e-12)
    assert lab.PLUGIN.schema["toner"].choices == tuple(lab.SPECTRA)
