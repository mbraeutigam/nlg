"""Lab test of the cell grain (modules/grain/lab.py, via the generated registry nlglab.gen.modules) and of the lab plugin
nlg.op.grain (formerly lab/tests/test_grain.py). The parity with the engine is statistical (device test
film_shader_grain_layer_share_reduces_colour_grain)."""

import json
from pathlib import Path

import numpy as np
import pytest
from scipy import ndimage

from nlglab import LAB_ROOT
from nlglab.context import Context
from nlglab.gen import modules as reg
from nlglab.module_bake import BakeContext, BakeOut
from nlglab.plugins import get_plugin_class
from nlglab.plugins.base import validate_values
from nlglab.spectral import illuminant

cells = reg.lab_module("grain").cells  # helper file cells.py in the module folder (nlg_modules.grain.cells)

W, H = 128, 128
UM = 8.8
FILM = Path(__file__).resolve().parents[2] / "core/presets/src/main/assets/packs/films/warm400/film.json"


def _grain():
    return json.loads(FILM.read_text(encoding="utf-8"))["grain"]


def _manifest(sec: dict | None) -> dict:
    """Manifest with the bake result of the module (block modules) from a section grain as in film.json."""
    m: dict = {"modules": {}}
    film = {} if sec is None else {"grain": sec}
    reg.LAB["grain"].bake_from_pack(BakeContext(film=film), {}, BakeOut("grain", m, {}))
    return m


def _ctx():
    yy, xx = np.mgrid[0:H, 0:W]
    return {"log_h": np.zeros((H, W, 3), np.float32), "px": np.stack([xx + 0.5, yy + 0.5], axis=-1)}


def _s(**over):
    s = {"manifest": _manifest(_grain()), "um_per_px": UM, "frame": 0, "width": W, "height": H}
    s.update(over)
    return s


def test_off_is_identity():
    lab = reg.LAB["grain"]
    dens = np.full((H, W, 3), 1.0, np.float32)
    u = {"strength": 1.0, "manifest": {}, "um_per_px": UM, "frame": 0}
    assert lab.negative_density(dens, _ctx(), u) is dens  # film without grain
    assert lab.negative_density(dens, _ctx(), dict(u, manifest=_manifest(None))) is dens
    assert lab.negative_density(dens, _ctx(), dict(u, strength=0.0, manifest=_manifest(_grain()))) is dens
    # via the dispatcher: control at 0 (old name grain only in RETIRED_NAMES)
    assert np.array_equal(reg.apply_hook("negative.density", dens, _ctx(), _s(**{"grain.strength": 0.0})), dens)
    assert reg.RETIRED_NAMES["grain"] == ("grain.strength",)


def test_density_mean_preserved():
    # Grain distributes the density onto grains, the mean density stays; strength = factor on the strength of the film
    g = _grain()
    dens = np.full((H, W, 3), 1.0, np.float32)
    out = reg.apply_hook("negative.density", dens, _ctx(), _s(**{"grain.strength": 1.5}))
    assert out.dtype == dens.dtype
    np.testing.assert_allclose(out.mean((0, 1)), 1.0, atol=0.02)
    assert out.std((0, 1)).min() > 1e-2  # grain visible
    np.testing.assert_array_equal(out, cells.render(dens, g, g["strength"] * 1.5, UM, 0))
    # Image number only with animate
    other = reg.apply_hook("negative.density", dens, _ctx(), _s(**{"grain.strength": 1.5}, frame=5))
    assert g["animate"] and not np.array_equal(out, other)
    still = dict(g, animate=False)
    a = reg.apply_hook("negative.density", dens, _ctx(), _s(manifest=_manifest(still), frame=5))
    np.testing.assert_array_equal(a, cells.render(dens, still, still["strength"], UM, 0))


def test_monochrome_uses_engine_factor():
    # Black and white with 1/√3 of the strength like pack_grain (modules/grain/engine.cpp)
    lab = reg.LAB["grain"]
    g = _grain()
    mono = dict(g, monochrome=True, layers=g["layers"][1:2])
    dens = np.full((H, W, 3), 1.0, np.float32)
    out = reg.apply_hook("negative.density", dens, _ctx(), _s(manifest=_manifest(mono)))
    strength = float(np.float32(mono["strength"]) * lab.MONO_FACTOR)
    np.testing.assert_array_equal(out, cells.render(dens, mono, strength, UM, 0))


def test_bake_from_pack_writes_declared_values():
    """Baking at the site film (Plan 5b, task 1): all names from bake.out in the declared size, values from the
    section grain in film.json, switches as 1/0; without the section the module is not selected (no entry in the block
    modules)."""
    g = _grain()
    entry = _manifest(g)["modules"]["grain"]
    assert entry["selected"] is True
    v = entry["values"]
    assert set(v) == set(reg.BAKE_OUT["grain"])
    for name, size in reg.BAKE_OUT["grain"].items():
        assert np.size(v[name]) == size, name
    assert len(g["layers"]) == 3
    assert v["layer_dmax"] == [x for lay in g["layers"] for x in lay["dmax"]]
    assert v["layer_mass"] == [x for lay in g["layers"] for x in lay["mass"]]
    assert (v["strength"], v["animate"], v["monochrome"], v["n"], v["clump_um"], v["cloud_um"], v["size_factor"],
            v["split"], v["reversal"], v["shared"], v["layer_share"]) == (
        g["strength"], 1.0, 0.0, g["n"], g["clumpUm"], g["cloudUm"], g["sizeFactor"], g["split"], 0.0, 0.0,
        g["layerShare"])
    assert _manifest(None) == {"modules": {}}


def test_fewer_layers_repeat_last():
    """Always three layers with two sub-layers each: if the film has fewer (black and white), the last one repeats,
    like pack_grain formerly (last layer repeated). The image stays the same."""
    film = FILM.parents[1] / "bwneutral400/film.json"
    g = json.loads(film.read_text(encoding="utf-8"))["grain"]
    assert g["monochrome"] and len(g["layers"]) == 1
    v = _manifest(g)["modules"]["grain"]["values"]
    assert v["monochrome"] == 1.0
    assert v["layer_dmax"] == g["layers"][0]["dmax"] * 3 and v["layer_mass"] == g["layers"][0]["mass"] * 3
    two = dict(_grain(), layers=_grain()["layers"][:2])
    v2 = _manifest(two)["modules"]["grain"]["values"]
    assert v2["layer_dmax"] == two["layers"][0]["dmax"] + two["layers"][1]["dmax"] * 2
    # Image as with the section of the film (black and white computes only with layer 0)
    dens = np.full((H, W, 3), 1.0, np.float32)
    out = reg.apply_hook("negative.density", dens, _ctx(), _s(manifest=_manifest(g)))
    strength = float(np.float32(g["strength"]) * reg.LAB["grain"].MONO_FACTOR)
    np.testing.assert_array_equal(out, cells.render(dens, g, strength, UM, 0))


def test_parity_statistics_and_counter_checks():
    """Parity case grain (module.yaml parity.cases, check_parity_stats in the engine): random images of other
    image numbers stand for the GPU (different rounding at the Poisson limit) and must lie within the limits.
    Counter-checks: half strength, 1.3 times the grain size and a wrong shared share of the color layers (0 instead of 0.7)
    fail. Input: density ramps 0.1 … 2.2 in size and pixel scale of the color chart (36 mm on 454 px); the
    statistics run here on the density instead of the output."""
    lab = reg.LAB["grain"]
    stats = reg.PARITY_CASES["grain"]["stats"]
    tol_sd, tol_ac = stats["tolerance"], stats["ac_tolerance"]
    h, w = 306, 454
    yy, xx = np.mgrid[0:h, 0:w]
    ramp = (0.1 + 2.1 * xx / (w - 1)).astype(np.float32)
    dens = np.stack([ramp, ramp[:, ::-1], 0.5 * (ramp + ramp[:, ::-1])], axis=-1)
    ctx = {"log_h": np.zeros_like(dens), "px": np.stack([xx + 0.5, yy + 0.5], axis=-1)}

    def stats(frame=0, strength=1.0, **g_over):
        s = _s(manifest=_manifest(dict(_grain(), **g_over)), frame=frame, um_per_px=36000.0 / w,
               **{"grain.strength": strength})
        return lab.noise_stats(reg.apply_hook("negative.density", dens, ctx, s), dens, h, w)

    ref = stats()
    assert min(ref["sd"]) > 2e-3  # visible effect
    for frame in (1, 2, 3):
        assert lab.stats_mismatch(ref, stats(frame), tol_sd, tol_ac) == [], frame
    assert "Standard deviation 1" in lab.stats_mismatch(ref, stats(strength=0.5), tol_sd, tol_ac)
    assert "Standard deviation 1" in lab.stats_mismatch(ref, stats(sizeFactor=1.3), tol_sd, tol_ac)
    assert "Channel correlation 0" in lab.stats_mismatch(ref, stats(layerShare=0.0), tol_sd, tol_ac)


def test_size_counter_check_with_matched_strength():
    """Counter-check of the grain size with matched standard deviation (Plan 5a, task 8): 1.3 times the grain size, the strength
    adjusted once via the ratio of the standard deviations until the standard deviation comes within 1 % of the reference. Result: the
    autocorrelation (STAT_LAGS) does not detect the size. At 79 µm per pixel (color chart, 36 mm on 454 px) clumps
    (13 µm) and dye clouds (3.9 µm) are smaller than a pixel; the grain size acts there only via the grain mass, i.e.
    like the strength. The size is therefore detected only via the standard deviation (test_parity_statistics_and_counter_checks)."""
    lab = reg.LAB["grain"]
    case_stats = reg.PARITY_CASES["grain"]["stats"]
    tol_sd, tol_ac = case_stats["tolerance"], case_stats["ac_tolerance"]
    h, w = 306, 454
    yy, xx = np.mgrid[0:h, 0:w]
    ramp = (0.1 + 2.1 * xx / (w - 1)).astype(np.float32)
    dens = np.stack([ramp, ramp[:, ::-1], 0.5 * (ramp + ramp[:, ::-1])], axis=-1)
    ctx = {"log_h": np.zeros_like(dens), "px": np.stack([xx + 0.5, yy + 0.5], axis=-1)}

    def stats(strength=1.0, **g_over):
        s = _s(manifest=_manifest(dict(_grain(), **g_over)), um_per_px=36000.0 / w, **{"grain.strength": strength})
        return lab.noise_stats(reg.apply_hook("negative.density", dens, ctx, s), dens, h, w)

    ref = stats()
    strength = 1.0
    for _ in range(2):  # start value 1, adjusted twice
        big = stats(strength, sizeFactor=1.3)
        strength *= float(np.mean(np.asarray(ref["sd"]) / np.asarray(big["sd"])))
    big = stats(strength, sizeFactor=1.3)
    assert np.allclose(big["sd"], ref["sd"], rtol=0.01), (big["sd"], ref["sd"], strength)
    bad = lab.stats_mismatch(ref, big, tol_sd, tol_ac)
    assert not any(b.startswith("Autocorrelation") for b in bad), bad


# --- Lab plugin nlg.op.grain (formerly lab/tests/test_grain.py) -------------------------------------------------------

Grain = get_plugin_class("nlg.op.grain")  # plugin of the module grain (modules/grain/lab.py)


def make(values, um_per_px=4.0, dmax=3.0):
    g = Grain(validate_values(Grain.schema, values), LAB_ROOT)
    ctx = Context(illuminant=illuminant("D55"), illuminant_label="D55")
    ctx.um_per_px = um_per_px
    ctx.film_probe = lambda h: np.array([[0.0, 0.0, 0.0], [dmax, dmax, dmax]])
    g.prepare(ctx)
    return g, ctx


def aperture_rms(density: np.ndarray, um_per_px: float) -> float:
    r = 24.0 / um_per_px
    yy, xx = np.mgrid[-int(r) - 1 : int(r) + 2, -int(r) - 1 : int(r) + 2]
    k = (xx**2 + yy**2 <= r * r).astype(float)
    avg = ndimage.convolve(density, k / k.sum(), mode="wrap")
    m = int(r) + 2
    return float(avg[m:-m, m:-m].std())


@pytest.mark.parametrize("rms", [4.0, 9.0, 17.0])
def test_rms_granularity_matches_datasheet(rms):
    g, ctx = make({"rmsGranularity": rms})
    flat = np.full((600, 600, 3), 1.0)
    out = g.apply(flat, ctx)
    measured = aperture_rms(out[..., 1], ctx.um_per_px) * 1000
    assert abs(measured - rms) / rms < 0.12
    assert abs(out[..., 1].mean() - 1.0) < 0.01  # gradation is preserved


def test_grain_is_deterministic_and_seed_dependent():
    g, ctx = make({"rmsGranularity": 10.0})
    flat = np.full((64, 64, 3), 0.8)
    a, b = g.apply(flat, ctx), g.apply(flat, ctx)
    assert np.array_equal(a, b)
    ctx.seed = 7
    g.prepare(ctx)
    assert not np.array_equal(a, g.apply(flat, ctx))


def test_monochrome_grain_is_neutral():
    g, ctx = make({"rmsGranularity": 17.0, "monochrome": True})
    out = g.apply(np.full((64, 64, 3), 1.0), ctx)
    assert np.allclose(out[..., 0], out[..., 2])


def test_layer_share_keeps_mean_and_layer_spread_but_reduces_colour_grain():
    """Shared share of the color layers (docs/11 §3.5): same mean density and standard deviation per layer, less
    color grain, more luminance grain; 0 computes as before."""
    gc = cells
    film = Path(__file__).resolve().parents[2] / "core/presets/src/main/assets/packs/films/warm400/film.json"
    g = json.loads(film.read_text(encoding="utf-8"))["grain"]
    dens = np.full((128, 128, 3), 1.0, np.float32)

    def stats(share):
        out = gc.render(dens, dict(g, layerShare=share), 3.0, 8.8)
        d = out - out.mean((0, 1))
        lum = d.mean(2)
        return out.mean((0, 1)), d.std((0, 1)), lum.std(), (d - lum[..., None]).std()

    m0, s0, l0, c0 = stats(0.0)
    m7, s7, l7, c7 = stats(0.7)
    assert np.allclose(m0, m7, atol=0.01)
    assert np.allclose(s0, s7, rtol=0.1)
    assert c7 < 0.65 * c0 and l7 > 1.3 * l0
    legacy = dict(g)
    legacy.pop("layerShare", None)
    assert np.array_equal(gc.render(dens, legacy, 3.0, 8.8), gc.render(dens, dict(g, layerShare=0.0), 3.0, 8.8))


def test_bake_missing_fields_default_like_engine():
    """Missing fields in the section grain bake with the defaults of the engine (read_grain in engine.cpp, json num()):
    numbers 0, n and sizeFactor 1, missing list entries 0; no KeyError (review Plan 5b, task 1)."""
    v = _manifest({"layers": [{"dmax": [1.5]}]})["modules"]["grain"]["values"]
    assert v["strength"] == 0.0 and v["clump_um"] == 0.0 and v["cloud_um"] == 0.0
    assert v["n"] == 1.0 and v["size_factor"] == 1.0 and v["layer_share"] == 0.0
    assert v["split"] == [0.0, 0.0, 0.0]
    assert v["layer_dmax"] == [1.5, 0.0] * 3 and v["layer_mass"] == [0.0] * 6
    full = _manifest(_grain())["modules"]["grain"]["values"]
    assert full["strength"] == _grain()["strength"] and len(full["layer_dmax"]) == 6
