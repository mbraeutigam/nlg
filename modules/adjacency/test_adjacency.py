"""Lab test of the adjacency effects (modules/adjacency/lab.py, via the generated registry nlglab.gen.modules)."""

import json
from pathlib import Path

import numpy as np
from scipy import ndimage

from nlglab.gen import modules as reg
from nlglab.module_bake import BakeContext, BakeOut

W, H = 64, 48
UM = 5.0
ADJ = {"amount": [0.6, 0.4, 0.2], "radiusUm": [20.0, 20.0, 1.0]}  # blue: σ = 0.2 pixel, below the limit
FILM = Path(__file__).resolve().parents[2] / "core/presets/src/main/assets/packs/films/warm400/film.json"


def _manifest(sec: dict | None) -> dict:
    """Manifest with the bake result of the module (block modules) from a section adjacency as in film.json."""
    m: dict = {"modules": {}}
    film = {} if sec is None else {"adjacency": sec}
    reg.LAB["adjacency"].bake_from_pack(BakeContext(film=film), {}, BakeOut("adjacency", m, {}))
    return m


def _scene():
    # Edge: thin on the left, dense on the right (density per layer)
    dens = np.full((H, W, 3), 0.3, np.float32)
    dens[:, W // 2:] = 1.2
    yy, xx = np.mgrid[0:H, 0:W]
    return dens, {"log_h": np.zeros_like(dens), "px": np.stack([xx + 0.5, yy + 0.5], axis=-1)}


def _s(**over):
    s = {"adjacency.strength": 1.0, "manifest": _manifest(ADJ), "um_per_px": UM, "width": W, "height": H}
    s.update(over)
    return s


def test_off_is_identity():
    lab = reg.LAB["adjacency"]
    dens, ctx = _scene()
    u = {"strength": 1.0, "manifest": {}, "um_per_px": UM}
    assert lab.negative_density(dens, ctx, u) is dens
    assert lab.negative_density(dens, ctx, dict(u, manifest=_manifest(None))) is dens
    assert lab.negative_density(dens, ctx, dict(u, strength=0.0, manifest=_manifest(ADJ))) is dens
    # via the dispatcher: film without adjacency effects or control at 0 (old name adjacency only in RETIRED_NAMES)
    assert np.array_equal(reg.apply_hook("negative.density", dens, ctx, {"width": W, "height": H}), dens)
    assert np.array_equal(reg.apply_hook("negative.density", dens, ctx, _s(**{"adjacency.strength": 0.0})), dens)
    assert reg.RETIRED_NAMES["adjacency"] == ("adjacency.strength",)


def test_edge_raised_by_a_times_difference_to_blur():
    # D' = D + a · s · (D − G_σ ⊛ D): the dense side of the edge becomes denser, the thin side thinner; far away everything stays.
    dens, ctx = _scene()
    s = 0.5
    out = reg.apply_hook("negative.density", dens.copy(), ctx, _s(**{"adjacency.strength": s}))
    for i in range(2):
        blurred = ndimage.gaussian_filter(dens[..., i], ADJ["radiusUm"][i] / UM, mode="nearest")
        want = np.maximum(dens[..., i] + ADJ["amount"][i] * s * (dens[..., i] - blurred), 0.0)
        np.testing.assert_allclose(out[..., i], want, rtol=1e-6, atol=1e-6)
    assert out[H // 2, W // 2, 0] > dens[H // 2, W // 2, 0] + 1e-2  # dense side at the edge
    assert out[H // 2, W // 2 - 1, 0] < dens[H // 2, W // 2 - 1, 0] - 1e-2  # thin side
    np.testing.assert_allclose(out[:, :4, 0], dens[:, :4, 0], atol=1e-6)
    np.testing.assert_array_equal(out[..., 2], dens[..., 2])  # σ < 0.5 pixel: no blur


def test_blur_source_from_dens_src():
    # What is blurred is dens_src (density after negative.develop, without color crossover), like dens_src of the engine
    dens, ctx = _scene()
    src = dens + 0.1  # e.g. without the offset of the color crossover
    out = reg.apply_hook("negative.density", dens.copy(), ctx, _s(dens_src=src))
    blurred = ndimage.gaussian_filter(src[..., 0], ADJ["radiusUm"][0] / UM, mode="nearest")
    want = np.maximum(dens[..., 0] + ADJ["amount"][0] * (dens[..., 0] - blurred), 0.0)
    np.testing.assert_allclose(out[..., 0], want, rtol=1e-6, atol=1e-6)
    # different size: dens itself
    small = reg.apply_hook("negative.density", dens.copy(), ctx, _s(dens_src=src[:4]))
    np.testing.assert_array_equal(small, reg.apply_hook("negative.density", dens.copy(), ctx, _s()))


def test_bake_from_pack_writes_declared_values():
    """Baking at the site film (Plan 5b, task 1): all names from bake.out in the declared size, values from the
    section adjacency in film.json (amount there already times preset scale); without the section the module is not selected
    (no entry in the block modules)."""
    film = json.loads(FILM.read_text(encoding="utf-8"))
    m: dict = {"modules": {}}
    reg.LAB["adjacency"].bake_from_pack(BakeContext(film=film), {}, BakeOut("adjacency", m, {}))
    entry = m["modules"]["adjacency"]
    assert entry["selected"] is True
    assert set(entry["values"]) == set(reg.BAKE_OUT["adjacency"])
    for name, size in reg.BAKE_OUT["adjacency"].items():
        assert np.size(entry["values"][name]) == size, name
    aj = film.get("adjacency")
    assert entry["values"] == {"amount": aj["amount"], "radius_um": aj["radiusUm"]}
    assert _manifest(None) == {"modules": {}}
