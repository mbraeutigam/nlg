"""Lab test of halation (modules/halation/lab.py, via the generated registry nlglab.gen.modules)."""

import json
from pathlib import Path

import numpy as np

from nlglab.gen import modules as reg
from nlglab.module_bake import BakeContext, BakeOut

W, H = 160, 120
HAL = {"amount": 2.0, "radiusUm": 40.0, "strength": [1.0, 0.4, 0.1]}
FILM = Path(__file__).resolve().parents[2] / "core/presets/src/main/assets/packs/films/warm400/film.json"


def _manifest(sec: dict | None) -> dict:
    """Manifest with the bake result of the module (block modules) from a section halation as in film.json."""
    m: dict = {"modules": {}}
    film = {} if sec is None else {"halation": sec}
    reg.LAB["halation"].bake_from_pack(BakeContext(film=film), {}, BakeOut("halation", m, {}))
    return m


def _u(**over):
    u = {"strength": 1.0, "manifest": _manifest(HAL), "um_per_px": 5.0, "width": W, "height": H}
    u.update(over)
    return u


def _scene():
    # dark area with a bright lamp in the middle (log10 H per layer)
    log_h = np.full((H, W, 3), -2.0, dtype=np.float32)
    log_h[H // 2 - 2 : H // 2 + 2, W // 2 - 2 : W // 2 + 2] = 1.5
    yy, xx = np.mgrid[0:H, 0:W]
    return log_h, np.stack([xx + 0.5, yy + 0.5], axis=-1)


def test_off_is_identity():
    lab = reg.LAB["halation"]
    log_h, px = _scene()
    for u in (_u(strength=0.0), _u(manifest={}), _u(manifest=_manifest(None)),
              _u(manifest=_manifest(dict(HAL, amount=0.0)))):
        assert lab.exposure_logh(log_h, {"px": px}, u) is log_h
    # via the dispatcher: film without halation or control at 0
    assert np.array_equal(reg.apply_hook("exposure.logh", log_h, {"px": px}, {"width": W, "height": H}), log_h)
    s = {"halation.strength": 0.0, "manifest": _manifest(HAL), "um_per_px": 5.0}
    assert np.array_equal(reg.apply_hook("exposure.logh", log_h, {"px": px}, s), log_h)


def test_halo_adds_light_next_to_lamp():
    # The halo is the blurred red layer: next to the lamp a lot is added (red the most, share per layer), on the
    # uniform area far away only a · share · H, i.e. log10(1 + a · share)
    log_h, px = _scene()
    out = reg.apply_hook("exposure.logh", log_h, {"px": px},
                         {"halation.strength": 1.0, "manifest": _manifest(HAL), "um_per_px": 5.0})
    near = out[H // 2, W // 2 + 5] - log_h[H // 2, W // 2 + 5]
    far = out[2, 2] - log_h[2, 2]
    assert near[0] > near[1] > near[2] > 0.0
    np.testing.assert_allclose(far, np.log10(1.0 + HAL["amount"] * np.array(HAL["strength"])), atol=2e-3)
    assert np.all(near > 2.0 * far)


def test_unrounded_float32(monkeypatch):
    """R75 (Plan 5b, task 5): Halation does not round to fp16, like halation_exposure_logh in the engine (float32).
    The input of the prepass (red layer 10^log_h) and the result are bit-identical to the unrounded computation in
    float32."""
    lab = reg.LAB["halation"]
    log_h, px = _scene()
    seen = {}
    real_halo, real_up = lab.halo, lab.upsample

    def halo(red, r_px):
        seen["red"] = red
        return real_halo(red, r_px)

    def upsample(*args):
        seen["up"] = real_up(*args)
        return seen["up"]

    monkeypatch.setattr(lab, "halo", halo)
    monkeypatch.setattr(lab, "upsample", upsample)
    out = lab.exposure_logh(log_h, {"px": px}, _u())
    red = 10.0 ** log_h[..., 0]
    assert seen["red"].dtype == np.float32 and seen["red"].tobytes() == red.tobytes()
    lin = 10.0 ** log_h
    for i in range(3):
        lin[..., i] += HAL["amount"] * 1.0 * HAL["strength"][i] * seen["up"]
    want = np.log10(np.maximum(lin, 1e-12))
    assert out.dtype == np.float32 and out.tobytes() == want.tobytes()
    assert not np.array_equal(out, out.astype(np.float16).astype(np.float32))  # not on the fp16 grid


def test_strength_scales_amount():
    # strength = factor on the halation of the film (like FilmSettings::halation in the engine)
    lab = reg.LAB["halation"]
    log_h, px = _scene()
    a = lab.exposure_logh(log_h, {"px": px}, _u(strength=0.5))
    b = lab.exposure_logh(log_h, {"px": px}, _u(manifest=_manifest(dict(HAL, amount=1.0))))
    np.testing.assert_array_equal(a, b)


def test_bare_base_replaces_the_values_of_the_film():
    """Frame entry base_glow (black-and-white infrared, modules/infrared): 0 = halation of the film, unchanged; 1 = share
    BARE_SHARE in every layer and BARE_RADIUS_UM, also with the halation of the film switched off."""
    lab = reg.LAB["halation"]
    log_h, px = _scene()
    run = lambda **over: lab.exposure_logh(log_h, {"px": px}, _u(um_per_px=20.0, **over))  # noqa: E731
    assert np.array_equal(run(base_glow=0.0), run())
    assert run(strength=0.0, base_glow=0.0) is log_h
    bare = run(strength=0.0, base_glow=1.0)
    np.testing.assert_allclose(bare, run(strength=3.0, base_glow=1.0), atol=1e-6)  # nothing of the film is left
    film = dict(HAL, amount=1.0, radiusUm=lab.BARE_RADIUS_UM, strength=[lab.BARE_SHARE] * 3)
    np.testing.assert_allclose(bare, run(manifest=_manifest(film)), atol=1e-6)
    half = run(strength=0.0, base_glow=0.5)
    assert np.all(half[2, 2] > log_h[2, 2]) and np.all(half[2, 2] < bare[2, 2])


def test_bake_from_pack_writes_declared_values():
    """Baking at the site film (Plan 5b, task 1): all names from bake.out at the declared size, values from the
    section halation in film.json; without the section the module is not selected (no entry in the block modules)."""
    film = json.loads(FILM.read_text(encoding="utf-8"))
    m: dict = {"modules": {}}
    reg.LAB["halation"].bake_from_pack(BakeContext(film=film), {}, BakeOut("halation", m, {}))
    entry = m["modules"]["halation"]
    assert entry["selected"] is True
    assert set(entry["values"]) == set(reg.BAKE_OUT["halation"])
    for name, size in reg.BAKE_OUT["halation"].items():
        assert np.size(entry["values"][name]) == size, name
    hl = film.get("halation")
    assert entry["values"] == {"amount": hl["amount"], "radius_um": hl["radiusUm"], "strength": hl["strength"]}
    assert _manifest(None) == {"modules": {}}
