"""Lab test of Sabattier on black-and-white paper (modules/sabattier_paper/lab.py, via the generated registry
nlglab.gen.modules) and of the read name print.paper in reads."""

import shutil
from pathlib import Path

import numpy as np
import pytest
import yaml

from nlglab.gen import modules as reg
from nlglab.module_bake import BakeContext, BakeOut
from nlglab.modules_schema import ModuleError, load_modules

W, H = 32, 24
UM = 5.0
OUT = {"kind": "paper", "dmax": 2.1, "gammaHard": 3.0, "gammaSoft": 1.5}
MODULES = Path(__file__).resolve().parents[1]


def _sab(**over):
    sab = {"p": 0.6, "q": 0.9, "flash": [0.4, 0.3, 0.2, 0.1], "t": [1.0, 1.0], "mackie": 0.0, "mackie_um": 70.0}
    sab.update(over)
    return sab


def _s(sab, selected=True):
    modules = {"sabattier_paper": {"selected": selected, "values": sab}}
    return {"manifest": {"modules": modules, "output": OUT}, "um_per_px": UM, "width": W, "height": H}


def _ctx():
    yy, xx = np.mgrid[0:H, 0:W]
    return {"px": np.stack([xx + 0.5, yy + 0.5], axis=-1).reshape(-1, 2)}


def test_off_is_identity():
    lab = reg.LAB["sabattier_paper"]
    d = np.linspace(0.0, 2.0, W * H, dtype=np.float32)
    assert lab.print_paper(d, _ctx(), {"manifest": {}}) is d
    assert np.array_equal(reg.apply_hook("print.paper", d, _ctx(), {"width": W, "height": H}), d)


def test_off_without_selection():
    # Values present but the module not selected: identity, like pack_sabattier_paper without selected; the film
    # Sabattier is a different module
    lab = reg.LAB["sabattier_paper"]
    d = np.linspace(0.0, 2.0, W * H, dtype=np.float32)
    assert lab.print_paper(d, _ctx(), _s(_sab(), selected=False)) is d
    film_only = {"manifest": {"modules": {"sabattier_film": {"selected": True, "values": {}}}, "output": OUT}}
    assert lab.print_paper(d, _ctx(), film_only) is d


def test_flash_darkens_light_areas_most():
    # Flash through the developed silver: exposure per emulsion · 10^(−d₁τ) · (1 − d₁τ/D-max) with d₁τ = p · D; light
    # areas (small paper density) get the most second image, the deep shadows almost nothing.
    d = np.broadcast_to(np.linspace(0.0, 2.0, W, dtype=np.float32)[None], (H, W)).reshape(-1).copy()
    sab = _sab()
    out = reg.apply_hook("print.paper", d, _ctx(), _s(sab))
    dm = OUT["dmax"]
    d1t = sab["p"] * d
    damp = 10.0 ** (-d1t) * np.maximum(1.0 - d1t / dm, 0.0)
    fl = np.asarray(sab["flash"])
    h_hard = damp * (fl[0] + fl[2])
    h_soft = damp * (fl[1] + fl[3])
    e = dm / (1.0 + np.maximum(h_hard, 1e-12) ** -OUT["gammaHard"]) + dm / (1.0 + np.maximum(h_soft, 1e-12) ** -OUT["gammaSoft"])
    want = np.minimum(d + sab["q"] * dm * (1.0 - np.exp(-e / dm)), dm)
    np.testing.assert_allclose(out, want, rtol=1e-5, atol=1e-5)
    gain = (out - d).reshape(H, W)[0]
    assert gain[0] > 1e-2 and gain[0] > 5.0 * gain[-1]


def test_reads_print_paper_params_is_core_read(tmp_path):
    # print.paper_params in reads is the read name of the core (f.paper, gammas of the emulsions); the own hook is
    # called print.paper. Without the entry the check rejects f.paper in stage.glsl.
    root = tmp_path / "modules"
    shutil.copytree(MODULES, root, ignore=shutil.ignore_patterns("__pycache__", "*.pyc"))
    by_id = {m.id: m for m in load_modules(root)}
    assert "print.paper_params" in by_id["sabattier_paper"].reads
    yml = root / "sabattier_paper" / "module.yaml"
    data = yaml.safe_load(yml.read_text(encoding="utf-8"))
    data["reads"] = [r for r in data["reads"] if r != "print.paper_params"]
    yml.write_text(yaml.safe_dump(data, allow_unicode=True), encoding="utf-8")
    with pytest.raises(ModuleError) as e:
        load_modules(root)
    assert "f.paper" in str(e.value) and "print.paper_params" in str(e.value)


# --- Baking (site output) -------------------------------------------------------------------------------------------

PAPER = {"dmax": 2.1, "gammaHard": 3.0, "gammaSoft": 1.5}
# Kernels (81, 4): exposure per emulsion and time (hard 00, soft 00, hard 5, soft 5) per wavelength
KERNELS = np.stack([np.linspace(0.0, 0.02, 81), np.full(81, 0.01), np.linspace(0.02, 0.0, 81), np.full(81, 0.005)],
                   axis=1)
VALUES = {"tau": 0.4, "strengthEv": 2.0, "mackie": 3.0, "mackieUm": 70.0}


def _bake_ctx(kind: str = "paper") -> BakeContext:
    return BakeContext(kind=kind, oinfo={"kind": kind, "paper": PAPER}, oarr=lambda n: {"kernels": KERNELS}[n],
                       pair={"autoScale": 1.5}, so_far={"output": {"kind": kind, "times": [0.5, 0.25]}},
                       width_px=1440, height_px=1080, um_per_px=25.0)


def _bake(values: dict, ctx: BakeContext | None = None, **kw) -> dict:
    m, arrays = {"modules": {}}, {}
    reg.LAB["sabattier_paper"].bake_from_pack(ctx or _bake_ctx(), values, BakeOut("sabattier_paper", m, arrays, **kw))
    assert arrays == {}  # no table
    return m["modules"]["sabattier_paper"]


def test_bake_writes_declared_only():
    with pytest.raises(ValueError, match="sabattier_paper.p"):
        _bake(VALUES, out={}, writes=())
    e = _bake(VALUES)
    assert e["selected"] is True
    assert set(e["values"]) == {"p", "q", "flash", "t", "mackie", "mackie_um"}
    assert len(e["values"]["flash"]) == 4 and len(e["values"]["t"]) == 2


def test_bake_needs_paper():
    # Sabattier on paper only with black-and-white paper (like Pack::bake: error, no image)
    for kind in ("scan", "print", "projection", "neutral"):
        with pytest.raises(ValueError, match="needs a black-and-white paper"):
            _bake(VALUES, _bake_ctx(kind))


def test_bake_flash_from_grey_card():
    # Flash = exposure of the clear area (sum of the kernels) · f, f such that the flash alone would give the gray-card
    # density 0.745, then · 2^strengthEv; times = paper times · autoScale
    paper_density = reg.LAB["sabattier_paper"].paper_density
    v = _bake(VALUES)["values"]
    assert v["t"] == [0.75, 0.375]
    clear = KERNELS.sum(axis=0)
    flash = np.asarray(v["flash"])
    np.testing.assert_allclose(flash / clear, flash[0] / clear[0], rtol=1e-12)  # shape of the clear area
    grey = paper_density((flash / 2.0 ** VALUES["strengthEv"])[None], *v["t"], PAPER)[0]
    assert grey == pytest.approx(0.745, abs=1e-9)
    more = _bake(dict(VALUES, strengthEv=3.0))["values"]
    np.testing.assert_allclose(np.asarray(more["flash"]) / flash, 2.0, rtol=1e-12)


# --- Gray reference of the strength (R64): source of the Mackie lines from the main image -----------------------------

def test_strength_reference_uses_mackie_source_of_main_image(monkeypatch):
    """With strength ≠ 1 the renderer computes the gray reference (neutral_color) after the main image. As in the engine
    (prepass sabattier_paper_src), its print.paper uses the source of the Mackie lines of the main image, not that of
    the gray area."""
    from nlglab import LAB_ROOT
    from nlglab.presets import PresetLibrary
    from nlglab.preview import PreviewRenderer, bake
    from nlglab.sources import chart
    from nlglab.spectral import illuminant

    lab = reg.LAB["sabattier_paper"]
    scene, _ = chart.scene(illuminant("D55"))
    tables = bake(PresetLibrary(LAB_ROOT), "bwneutral400", "baryta-glossy", illuminant="D55", width_px=scene.shape[1],
                  height_px=scene.shape[0])
    tables.manifest.setdefault("modules", {})["sabattier_paper"] = {
        "selected": True, "values": _sab(mackie=3.0, mackie_um=400.0)}
    sources, arounds = [], []
    real_source, real_mackie = lab.mackie_source, lab.mackie
    monkeypatch.setattr(lab, "mackie_source", lambda d1t, s: sources.append(d1t) or real_source(d1t, s))
    monkeypatch.setattr(lab, "mackie", lambda *a, around=None: arounds.append(around) or real_mackie(*a, around=around))
    off = {"grain.strength": 0.0, "halation.strength": 0.0, "adjacency.strength": 0.0}
    r = PreviewRenderer(tables)
    r.render(scene, settings=dict(off, **{"core.strength": 0.0}))
    assert len(sources) == 1 and len(arounds) == 2  # source only in the main image; mackie in the main image and in the gray reference
    assert arounds[1] is arounds[0]
    assert np.ptp(arounds[0]) > 1e-2  # main image: source not uniform (that of the gray area would be)
    r.render(scene, settings=off)  # next image: new source
    assert len(sources) == 2 and arounds[2] is not arounds[0]
