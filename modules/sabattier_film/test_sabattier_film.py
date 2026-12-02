"""Lab test of Sabattier on film (modules/sabattier_film/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np
import pytest

from nlglab.gen import modules as reg
from nlglab.module_bake import BakeContext, BakeOut
from nlglab.spectral import cmfs

W, H = 32, 24
UM = 5.0
# Gradation: linear curve D = 0.2 + 2 · (log10 H + 3) / 4 over log10 H −3 … 1 (table like d_curves, 1024 support points)
CURVE = 0.2 + 2.0 * np.linspace(0.0, 1.0, 1024, dtype=np.float32)
DEV = {"fog": [0.2, 0.2, 0.2], "dmax": [2.2, 2.2, 2.2], "range": [[-3.0, 1.0]] * 3}


def _sab(**over):
    sab = {"p": 0.5, "q": 0.8, "h2": [0.5, 0.3, 0.1], "mackie": 0.0, "mackie_um": 70.0}
    sab.update(over)
    return sab


def _s(sab, selected=True):
    modules = {"sabattier_film": {"selected": selected, "values": sab}}
    return {"manifest": {"modules": modules, "develop": DEV}, "arrays": {"d_curves": np.stack([CURVE] * 3)},
            "um_per_px": UM, "width": W, "height": H}


def _scene():
    dens = np.broadcast_to(np.linspace(0.2, 2.0, W, dtype=np.float32)[None, :, None], (H, W, 3)).copy()
    yy, xx = np.mgrid[0:H, 0:W]
    return dens, {"log_h": np.zeros_like(dens), "px": np.stack([xx + 0.5, yy + 0.5], axis=-1)}


def test_off_is_identity():
    lab = reg.LAB["sabattier_film"]
    dens, ctx = _scene()
    assert lab.negative_develop(dens, ctx, {"manifest": {}}) is dens
    assert np.array_equal(reg.apply_hook("negative.develop", dens, ctx, {"width": W, "height": H}), dens)


def test_off_without_selection():
    # Values present but the module not selected: identity, like pack_sabattier_film without selected. If the
    # paper Sabattier won (exclusive), only it is in the manifest.
    lab = reg.LAB["sabattier_film"]
    dens, ctx = _scene()
    assert lab.negative_develop(dens, ctx, _s(_sab(), selected=False)) is dens
    paper_only = {"manifest": {"modules": {"sabattier_paper": {"selected": True, "values": {}}}, "develop": DEV}}
    assert lab.negative_develop(dens, ctx, paper_only) is dens


def test_second_image_adds_most_in_thin_areas():
    # d₂ = q · (C(H₂ · 10^(−d₁τ) · (1 − d₁τ/span)) − fog) with d₁τ = p · (D − fog): where the first image is thin,
    # the most light gets through, the density rises strongly there; hardly at all in the dense areas (reversal).
    dens, ctx = _scene()
    sab = _sab()
    out = reg.apply_hook("negative.develop", dens, ctx, _s(sab))
    span = 2.0
    d = np.clip(dens[0, :, 0] - 0.2, 0.0, span)
    d1t = sab["p"] * d
    h2 = sab["h2"][0] * 10.0 ** (-d1t) * np.maximum(1.0 - d1t / span, 0.0)
    c2 = np.interp((np.log10(np.maximum(h2, 1e-12)) + 3.0) / 4.0, np.linspace(0, 1, 1024), CURVE) - 0.2
    want = 0.2 + np.minimum(d + sab["q"] * np.clip(c2, 0.0, None), span)
    np.testing.assert_allclose(out[0, :, 0], want, rtol=1e-4, atol=1e-4)
    gain = out[0, :, 0] - dens[0, :, 0]
    assert gain[0] > 0.1 and gain[0] > 2.0 * max(gain[-1], 1e-6)


def test_mackie_lines_damp_second_image_next_to_dense_edge():
    # Mackie lines: d₂ · e^(−m · max(0, G ⊛ d₁τ − d₁τ)); next to a dense edge (G ⊛ d₁τ > d₁τ) d₂ becomes smaller
    dens = np.full((H, W, 3), 0.3, np.float32)
    dens[:, W // 2:] = 2.0
    yy, xx = np.mgrid[0:H, 0:W]
    ctx = {"log_h": np.zeros_like(dens), "px": np.stack([xx + 0.5, yy + 0.5], axis=-1)}
    plain = reg.apply_hook("negative.develop", dens, ctx, _s(_sab()))
    lines = reg.apply_hook("negative.develop", dens, ctx, _s(_sab(mackie=3.0, mackie_um=20.0)))
    assert lines[H // 2, W // 2 - 1, 0] < plain[H // 2, W // 2 - 1, 0] - 1e-2
    np.testing.assert_allclose(lines[:, :2], plain[:, :2], atol=2e-3)  # the same far away from the edge


# --- Baking (site film) ---------------------------------------------------------------------------------------------

class _Pack:
    """Only what illuminant_from_cct needs: wavelengths and standard spectral values of the basis (Planck below 4500 K)."""

    basis = {"wavelengths": [380, 780, 5]}

    @staticmethod
    def basis_array(name: str) -> np.ndarray:
        assert name == "cmfs"
        return cmfs()


# layer 0 sensitive toward the long-wavelength end, layer 2 toward the short-wavelength end
RESP = np.stack([np.linspace(0.2, 1.0, 81), np.full(81, 0.6), np.linspace(1.0, 0.2, 81)], axis=1)
BAKE_CTX = BakeContext(pack=_Pack(), layer_response=RESP, log10_h_mid_box=-1.0, width_px=1440, height_px=1080,
                       um_per_px=25.0)
VALUES = {"tau": 0.4, "strengthEv": 2.0, "mackie": 3.0, "mackieUm": 70.0, "lightCctK": 3200.0}


def _bake(values: dict, **kw) -> dict:
    m, arrays = {"modules": {}}, {}
    reg.LAB["sabattier_film"].bake_from_pack(BAKE_CTX, values, BakeOut("sabattier_film", m, arrays, **kw))
    assert arrays == {}  # no table
    return m["modules"]["sabattier_film"]


def test_bake_writes_declared_only():
    with pytest.raises(ValueError, match="sabattier_film.p"):
        _bake(VALUES, out={}, writes=())
    e = _bake(VALUES)
    assert e["selected"] is True
    assert set(e["values"]) == {"p", "q", "h2", "mackie", "mackie_um"} and len(e["values"]["h2"]) == 3


def test_bake_h2_scales_with_strength_ev():
    # H₂ = H_mid,box · 2^strengthEv · layer exposure under lightCctK: +1 EV doubles H₂ in every layer. p and q
    # follow the development course after Nietz (k = 3), the Mackie values pass through unchanged.
    base = _bake(VALUES)["values"]
    more = _bake(dict(VALUES, strengthEv=3.0))["values"]
    assert all(h > 0.0 for h in base["h2"])
    np.testing.assert_allclose(np.asarray(more["h2"]) / np.asarray(base["h2"]), 2.0, rtol=1e-12)
    k = 3.0
    assert base["p"] == pytest.approx((1.0 - np.exp(-k * 0.4)) / (1.0 - np.exp(-k)))
    assert base["q"] == pytest.approx((1.0 - np.exp(-k * 0.6)) / (1.0 - np.exp(-k)))
    assert (base["mackie"], base["mackie_um"]) == (3.0, 70.0)
    # warmer light: more in the long-wavelength layer 0 than in the short-wavelength layer 2
    warm = np.asarray(_bake(dict(VALUES, lightCctK=2500.0))["values"]["h2"])
    cool = np.asarray(_bake(dict(VALUES, lightCctK=4000.0))["values"]["h2"])
    assert warm[0] / warm[2] > cool[0] / cool[2]


# --- Gray reference of the strength (R64): source of the Mackie lines from the main image -----------------------------

def test_strength_reference_uses_mackie_source_of_main_image(monkeypatch):
    """With strength ≠ 1 the renderer computes the gray reference (neutral_color) after the main image. As in the engine
    (prepass sabattier_film_src), its negative.develop uses the source of the Mackie lines of the main image, not that
    of the gray area."""
    from nlglab import LAB_ROOT
    from nlglab.presets import PresetLibrary
    from nlglab.preview import PreviewRenderer, bake
    from nlglab.sources import chart
    from nlglab.spectral import illuminant

    lab = reg.LAB["sabattier_film"]
    scene, _ = chart.scene(illuminant("D55"))
    tables = bake(PresetLibrary(LAB_ROOT), "warm400", illuminant="D55", width_px=scene.shape[1],
                  height_px=scene.shape[0])
    tables.manifest.setdefault("modules", {})["sabattier_film"] = {
        "selected": True, "values": _sab(mackie=3.0, mackie_um=400.0, h2=[0.05, 0.05, 0.05])}
    sources, arounds = [], []
    real_source, real_mackie = lab.mackie_source, lab.mackie
    monkeypatch.setattr(lab, "mackie_source", lambda d1t, s: sources.append(d1t) or real_source(d1t, s))
    monkeypatch.setattr(lab, "mackie", lambda *a, around=None: arounds.append(around) or real_mackie(*a, around=around))
    off = {"grain.strength": 0.0, "halation.strength": 0.0, "adjacency.strength": 0.0}
    r = PreviewRenderer(tables)
    r.render(scene, settings=dict(off, **{"core.strength": 0.0}))
    assert len(sources) == 3 and len(arounds) == 6  # source only in the main image; mackie in the main image and in the gray reference
    for i in range(3):
        assert arounds[3 + i] is arounds[i]
        assert np.ptp(arounds[i]) > 1e-2  # main image: source not uniform (that of the gray area would be)
    r.render(scene, settings=off)  # next image: new source
    assert len(sources) == 6 and arounds[6] is not arounds[0]


def test_mackie_source_not_kept_after_render_or_abort(monkeypatch):
    """After render the source no longer lies in state; if a render aborts after the main pass, the next render
    computes its own source (R64)."""
    from nlglab import LAB_ROOT, modkit
    from nlglab.presets import PresetLibrary
    from nlglab.preview import PreviewRenderer, bake
    from nlglab.sources import chart
    from nlglab.spectral import illuminant

    lab = reg.LAB["sabattier_film"]
    scene, _ = chart.scene(illuminant("D55"))
    tables = bake(PresetLibrary(LAB_ROOT), "warm400", illuminant="D55", width_px=scene.shape[1],
                  height_px=scene.shape[0])
    tables.manifest.setdefault("modules", {})["sabattier_film"] = {
        "selected": True, "values": _sab(mackie=3.0, mackie_um=400.0, h2=[0.05, 0.05, 0.05])}
    sources, arounds = [], []
    real_source, real_mackie = lab.mackie_source, lab.mackie
    monkeypatch.setattr(lab, "mackie_source", lambda d1t, s: sources.append(d1t) or real_source(d1t, s))
    monkeypatch.setattr(lab, "mackie", lambda *a, around=None: arounds.append(around) or real_mackie(*a, around=around))
    settings = {"grain.strength": 0.0, "halation.strength": 0.0, "adjacency.strength": 0.0, "core.strength": 0.0}
    r = PreviewRenderer(tables)
    r.render(scene, settings=settings)
    assert modkit.PREPASS_KEY not in r.state.modules

    def boom(*a, **k):
        raise RuntimeError("Abort after the main pass")

    with monkeypatch.context() as m:
        m.setattr(PreviewRenderer, "film_with_strength", boom)
        with pytest.raises(RuntimeError):
            r.render(scene[::-1].copy(), settings=settings)
    assert modkit.PREPASS_KEY not in r.state.modules
    sources.clear()
    arounds.clear()
    r.render(scene, settings=settings)
    assert len(sources) == 3 and all(arounds[3 + i] is arounds[i] for i in range(3))
    # own source: equal to that of a fresh renderer on the same scene
    fresh = []
    monkeypatch.setattr(lab, "mackie", lambda *a, around=None: fresh.append(around) or real_mackie(*a, around=around))
    PreviewRenderer(tables).render(scene, settings=settings)
    assert all(np.array_equal(arounds[i], fresh[i]) for i in range(3))

    # Abort before the frame number is incremented (hook print.color): the next render has the same frame number as
    # the aborted one and must still not take over its source
    real_apply = reg.apply_hook

    def boom_print(name, value, ctx, s):
        if name == "print.color":
            raise RuntimeError("Abort in print.color")
        return real_apply(name, value, ctx, s)

    frame = r.state.frame
    with monkeypatch.context() as m:
        m.setattr(reg, "apply_hook", boom_print)
        with pytest.raises(RuntimeError):
            r.render(scene[::-1].copy(), settings=settings)
    assert r.state.frame == frame and modkit.PREPASS_KEY not in r.state.modules
    got = r.render(scene, settings=settings)
    ref = PreviewRenderer(tables)
    ref.state.frame = frame
    assert np.array_equal(got, ref.render(scene, settings=settings))
