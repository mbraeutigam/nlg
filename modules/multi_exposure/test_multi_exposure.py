"""Lab test of the multiple exposure (modules/multi_exposure/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np
import pytest

from nlglab.gen import modules as reg
from nlglab.module_bake import BakeContext, BakeOut

W, H = 16, 12


def _ctx() -> dict:
    yy, xx = np.mgrid[0:H, 0:W]
    return {"px": np.stack([xx + 0.5, yy + 0.5], axis=-1)}


def _manifest(ev_each: float = -1.0, intermittency: float = 0.2, selected: bool = True) -> dict:
    values = {"ev_each": ev_each, "intermittency": intermittency, "shutter_s": 0.0}
    return {"modules": {"multi_exposure": {"selected": selected, "values": values}}}


def _expose(calls: list | None = None):
    """Core function like PreviewRenderer: here log10 H = log10 of the scene (N, 3), remembers the time per call."""
    def expose(scene, shutter_s=None):
        if calls is not None:
            calls.append(shutter_s)
        return np.log10(np.maximum(np.asarray(scene, float).reshape(-1, 3), 1e-30))
    return expose


def _u(ev_each: float = -1.0, intermittency: float = 0.2, extras=None, selected: bool = True, calls=None) -> dict:
    """extras: further scenes; with _expose their H equals the scene (like the linear H so far)."""
    return {"manifest": _manifest(ev_each, intermittency, selected), "extra_scenes": extras or [],
            "expose": _expose(calls), "width": W, "height": H}


def test_off_is_identity():
    lab = reg.LAB["multi_exposure"]
    log_h = np.full((H, W, 3), -1.0, np.float32)
    # without block in the manifest: unchanged (like mod_multi_exposure[0].x = 0 in the shader)
    assert lab.exposure_sum(log_h, _ctx(), {"manifest": {}, "width": W, "height": H}) is log_h
    assert np.array_equal(reg.apply_hook("exposure.sum", log_h, _ctx(), {"width": W, "height": H}), log_h)


def test_off_without_selection():
    # Baked values present but the module not selected: identity (like pack_multi_exposure without selected)
    lab = reg.LAB["multi_exposure"]
    log_h = np.full((H, W, 3), -1.0, np.float32)
    extras = [np.full((H, W, 3), 0.2, np.float32)]
    assert lab.exposure_sum(log_h, _ctx(), _u(extras=extras, selected=False)) is log_h


def test_two_exposures_sum_and_intermittency():
    # H = (H₁ + H₂ + H₃) · 2^evEach · (1 + n)^(−p) with n = 2 further exposures (linear H, like the texture)
    log_h = np.full((H, W, 3), np.log10(0.1), np.float32)
    extras = [np.full((H, W, 3), 0.2, np.float32), np.full((H, W, 3), [0.3, 0.1, 0.0], np.float32)]
    out = reg.apply_hook("exposure.sum", log_h, _ctx(), _u(extras=extras))
    want = np.log10((0.1 + 0.2 + np.array([0.3, 0.1, 0.0])) * 2.0 ** -1.0 * 3.0 ** -0.2)
    np.testing.assert_allclose(out, np.broadcast_to(want, out.shape), rtol=1e-5, atol=1e-6)
    # selected but without further scenes: error as so far in the renderer
    with pytest.raises(ValueError, match=r"further exposures are missing \(exposures=…\)"):
        reg.apply_hook("exposure.sum", log_h, _ctx(), _u())


def test_extra_scenes_exposed_with_own_time():
    # The module exposes the further scenes via the core function expose: shutter_s 0 = like the first (None),
    # otherwise its own time from the baked values
    log_h = np.full((H, W, 3), np.log10(0.1), np.float32)
    extras = [np.full((H, W, 3), 0.2), np.full((H, W, 3), 0.3)]
    calls = []
    reg.apply_hook("exposure.sum", log_h, _ctx(), _u(extras=extras, calls=calls))
    assert calls == [None, None]
    u = _u(extras=extras[:1], calls=calls)
    u["manifest"]["modules"]["multi_exposure"]["values"]["shutter_s"] = 2.0
    reg.apply_hook("exposure.sum", log_h, _ctx(), u)
    assert calls[-1] == 2.0


def _bake(values: dict, **kw) -> tuple[dict, dict]:
    m, arrays = {"modules": {}}, {}
    reg.LAB["multi_exposure"].bake_from_pack(BakeContext(), values, BakeOut("multi_exposure", m, arrays, **kw))
    return m, arrays


def test_bake_out_values():
    # Block dreifach (creative.json): evEach −1.585, shutterS empty → 0 ("like the first"), no table
    m, arrays = _bake({"evEach": -1.585, "shutterS": None, "intermittency": 0.0})
    assert arrays == {}
    assert m["modules"]["multi_exposure"] == {"selected": True, "values": {"ev_each": -1.585, "intermittency": 0.0,
                                                                            "shutter_s": 0.0}}
    # own time and intermittency (moduleValues)
    m, _ = _bake({"evEach": 0.5, "shutterS": 2.0, "intermittency": 0.2})
    assert m["modules"]["multi_exposure"]["values"] == {"ev_each": 0.5, "intermittency": 0.2, "shutter_s": 2.0}


def test_bake_writes_declared_only():
    # bake.out without shutter_s: error on setting; bake.writes is empty, a table would be an error
    with pytest.raises(ValueError, match="multi_exposure.shutter_s"):
        _bake({"evEach": -1.0, "shutterS": None, "intermittency": 0.0}, out={"ev_each": 1, "intermittency": 1},
              writes=())
    out = BakeOut("multi_exposure", {"modules": {}}, {})
    with pytest.raises(ValueError, match="multi_exposure.leak"):
        out.put_table("leak", np.zeros((1, 1, 1)))
