"""Lab test of the light leak (modules/light_leak/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np
import pytest

from nlglab import masks
from nlglab.gen import modules as reg
from nlglab.module_bake import BakeContext, BakeOut
from nlglab.spectral import cmfs

W, H = 32, 24
H_WHITE = 2.5
# Values modeled on the block rueckwand (creative.json, there 5500 K), here with artificial light 3200 K
VALUES = {"kind": "back", "strengthEv": 7.0, "edge": "right", "sizeMm": 7.0, "seed": 1.0, "lightCctK": 3200.0,
          "attenuation": {"green": 0.35, "blue": 0.12}}


def _leak() -> np.ndarray:
    # (3, h/4, w/4) relative to hWhite: red strong, green weak, blue nothing
    lk = np.zeros((3, H // 4, W // 4), np.float32)
    lk[0] = 0.2
    lk[1] = 0.05
    return lk


def _ctx() -> dict:
    yy, xx = np.mgrid[0:H, 0:W]
    return {"px": np.stack([xx + 0.5, yy + 0.5], axis=-1)}


def _manifest(selected: bool = True) -> dict:
    return {"exposure": {"hWhite": H_WHITE}, "modules": {"light_leak": {"selected": selected, "values": {}}}}


def _u(**over) -> dict:
    u = {"manifest": _manifest(), "arrays": {"leak": _leak()}, "width": W, "height": H}
    u.update(over)
    return u


def test_off_is_identity():
    lab = reg.LAB["light_leak"]
    log_h = np.full((H, W, 3), -1.0, np.float32)
    assert lab.exposure_sum(log_h, _ctx(), _u(arrays={})) is log_h
    assert np.array_equal(reg.apply_hook("exposure.sum", log_h, _ctx(), {"width": W, "height": H}), log_h)


def test_off_without_selection():
    # Table present but module not selected: identity (like pack_light_leak without selected)
    lab = reg.LAB["light_leak"]
    log_h = np.full((H, W, 3), -1.0, np.float32)
    assert lab.exposure_sum(log_h, _ctx(), _u(manifest=_manifest(selected=False))) is log_h
    assert lab.exposure_sum(log_h, _ctx(), _u(manifest={"exposure": {"hWhite": H_WHITE}})) is log_h


def test_adds_leak_in_linear_light():
    # H' = H + leak · hWhite (linear), as log10 like in the shader
    log_h = np.full((H, W, 3), -1.0, np.float32)
    out = reg.apply_hook("exposure.sum", log_h, _ctx(), _u())
    want = np.log10(0.1 + np.array([0.2, 0.05, 0.0]) * H_WHITE)
    np.testing.assert_allclose(out, np.broadcast_to(want, out.shape), rtol=1e-5, atol=1e-6)


class _Pack:
    """Only what illuminant_from_cct needs: wavelengths and standard spectral values of the basis (Planck below 4500 K)."""

    basis = {"wavelengths": [380, 780, 5]}

    @staticmethod
    def basis_array(name: str) -> np.ndarray:
        assert name == "cmfs"
        return cmfs()


def _bake_ctx(anti_halation: str = "grey-base") -> BakeContext:
    resp = np.stack([np.linspace(0.2, 1.0, 81), np.full(81, 0.6), np.linspace(1.0, 0.2, 81)], axis=1)
    return BakeContext(pack=_Pack(), layer_response=resp, log10_h_mid_box=-1.0, h_white=0.5,
                       anti_halation=anti_halation, width_px=1440, height_px=1080, um_per_px=25.0)


def _bake(values: dict, ctx: BakeContext | None = None, **kw) -> tuple[dict, dict]:
    m, arrays = {"modules": {}}, {}
    reg.LAB["light_leak"].bake_from_pack(ctx or _bake_ctx(), values, BakeOut("light_leak", m, arrays, **kw))
    return m, arrays


def test_bake_writes_declared_only():
    with pytest.raises(ValueError, match="leak"):
        _bake(VALUES, out={}, writes=())
    m, arrays = _bake(VALUES)
    assert set(arrays) == {"leak"} and arrays["leak"].shape == (3, 1080 // 4, 1440 // 4)
    assert m["modules"]["light_leak"] == {"selected": True, "values": {}}


def test_bake_back_follows_anti_halation():
    # Camera back: light through the base, attenuated by the antihalation layer (remjet 0.02, without protection 1). The
    # film leader exposes from the front and does not depend on it.
    _, none = _bake(VALUES, _bake_ctx("none"))
    _, remjet = _bake(VALUES, _bake_ctx("remjet"))
    a, b = none["leak"].astype(float), remjet["leak"].astype(float)
    hot = a[0] > 1e-2 * a[0].max()
    assert hot.any() and a[0].max() > 0.0
    np.testing.assert_allclose(b[0][hot] / a[0][hot], 0.02, rtol=2e-2)
    # The light leak lies where the pattern (masks.light_leak at ¼ resolution) has light
    h4, w4 = 1080 // 4, 1440 // 4
    pat = masks.light_leak(h4, w4, 25.0 * 1440 / w4, kind="back", edge="right", size_mm=7.0, seed=1)
    assert np.array_equal(hot, (pat > 0) & hot)
    leader = dict(VALUES, kind="leader")
    _, l1 = _bake(leader, _bake_ctx("none"))
    _, l2 = _bake(leader, _bake_ctx("remjet"))
    assert np.array_equal(l1["leak"], l2["leak"]) and l1["leak"].max() > 0.0
