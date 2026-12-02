"""Lab test of the graduated filter (modules/graduated/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np
import pytest

from nlglab.gen import modules as reg
from nlglab.module_bake import BakeContext, BakeOut
from nlglab.spectral import WL, cmfs

W, H = 40, 30
UM = 100.0  # µm per pixel: image 4 × 3 mm
GRAD = {"angle_deg": 0.0, "offset_mm": 0.0, "width_mm": 0.5, "soft": 1.0, "reverse": 0.0}
N_A = 5
# Values of the block verlauf2-weich (creative.json)
VALUES = {"stops": 2.0, "hardness": "weich", "angleDeg": 0.0, "position": 0.0, "color": "neutral", "reverse": False,
          "edgeBlurMm": 1.2, "fNumberRef": 8.0, "focalLengthMm": 24.0}


def _table(ln_h2: float = -2.0) -> np.ndarray:
    # Table A with filter: ln H = ln_h2 everywhere (3 grids, n³, RGBA)
    lut = np.zeros((3, N_A, N_A, N_A, 4), np.float32)
    lut[..., :3] = ln_h2
    return lut


def _ctx() -> dict:
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1).reshape(-1, 2)
    # Coordinate in the A-LUT as in the shader (tc(c2), tc(c1), position in the grid per brightest channel), here in grid 1
    lut = np.tile(np.array([(0.5 * 32 + 0.5) / 33, (0.25 * 32 + 0.5) / 33, (1 * 33 + 0.7 * 32 + 0.5) / 99]),
                  (len(px), 1))
    return {"lut": lut.astype(np.float32), "px": px}


def _manifest(grad: dict | None = None, selected: bool = True) -> dict:
    return {"modules": {"graduated": {"selected": selected, "values": dict(GRAD, **(grad or {}))}}}


def _u(**over) -> dict:
    u = {"manifest": _manifest(), "arrays": {"a_lut_grad": _table()}, "state": {}, "width": W, "height": H,
         "um_per_px": UM}
    u.update(over)
    return u


def test_off_is_identity():
    lab = reg.LAB["graduated"]
    ln_h = np.zeros((H * W, 3), np.float32)
    # without table or without gradient values: unchanged (like mod_graduated[0].x = 0)
    assert lab.exposure_model(ln_h, _ctx(), _u(arrays={})) is ln_h
    assert lab.exposure_model(ln_h, _ctx(), _u(manifest={})) is ln_h
    assert np.array_equal(reg.apply_hook("exposure.model", ln_h, _ctx(), {"width": W, "height": H}), ln_h)


def test_off_without_selection():
    # Table and values present but the module not selected: identity (like pack_graduated without selected)
    lab = reg.LAB["graduated"]
    ln_h = np.zeros((H * W, 3), np.float32)
    assert lab.exposure_model(ln_h, _ctx(), _u(manifest=_manifest(selected=False))) is ln_h
    assert lab.exposure_model(ln_h, _ctx(), _u(manifest={"modules": {}})) is ln_h


def test_mask_one_side_dense():
    # angle 0: dense side at the top. At the top ln H of the table with filter (−2), at the bottom ln H without filter (0)
    lab = reg.LAB["graduated"]
    ln_h = np.zeros((H * W, 3), np.float32)
    out = reg.apply_hook("exposure.model", ln_h, _ctx(), _u()).reshape(H, W, 3)
    np.testing.assert_allclose(out[0], -2.0, atol=1e-5)
    np.testing.assert_allclose(out[-1], 0.0, atol=1e-6)
    # The mask itself: 1 at the top, 0 at the bottom, falling in between
    m = lab.mask(_ctx()["px"], _u()).reshape(H, W)
    assert m[0, 0] == 1.0 and m[-1, 0] == 0.0 and np.all(np.diff(m[:, 0]) <= 0.0)
    # rotated by 180°: dense side at the bottom
    flip = lab.mask(_ctx()["px"], _u(manifest=_manifest({"angle_deg": 180.0}))).reshape(H, W)
    assert flip[-1, 0] == 1.0 and flip[0, 0] == 0.0
    # The table lives in state (built once per film)
    u = _u()
    lab.exposure_model(ln_h, _ctx(), u)
    assert "graduated" in u["state"]


def _bake_ctx(f_number: float = 0.0) -> BakeContext:
    # Small table A: 2 × 2 points with reflectance spectra, weights per layer, scale 1
    rng = np.random.default_rng(3)
    refl = 0.2 + 0.6 * rng.random((2, 2, len(WL)))
    weights = np.stack([np.linspace(0.5, 1.5, len(WL))] * 3, axis=1)
    return BakeContext(wl=WL, cmfs=cmfs(), refl=refl, weights=weights, scale=np.ones((2, 2)), f_number=f_number,
                       width_px=1440, height_px=1080, um_per_px=25.0)


def _bake(values: dict, ctx: BakeContext | None = None, **kw) -> tuple[dict, dict]:
    m, arrays = {"modules": {}}, {}
    reg.LAB["graduated"].bake_from_pack(ctx or _bake_ctx(), values, BakeOut("graduated", m, arrays, **kw))
    return m, arrays


def test_bake_writes_declared_only():
    # Without a_lut_grad in bake.writes BakeOut reports an error; only the values from bake.out are allowed
    with pytest.raises(ValueError, match="a_lut_grad"):
        _bake(VALUES, out=reg.BAKE_OUT["graduated"], writes=())
    m, arrays = _bake(VALUES)
    assert set(arrays) == {"a_lut_grad"}
    assert set(m["modules"]["graduated"]["values"]) == set(reg.BAKE_OUT["graduated"])
    assert m["modules"]["graduated"]["selected"] is True


def test_bake_neutral_stop_and_geometry():
    # Neutral density filter of 1 stop: table A with filter lies everywhere ln 2 below the one without filter (stops 0)
    m0, a0 = _bake(dict(VALUES, stops=0.0))
    m1, a1 = _bake(dict(VALUES, stops=1.0))
    d = a0["a_lut_grad"][..., :3].astype(float) - a1["a_lut_grad"][..., :3].astype(float)
    np.testing.assert_allclose(d, np.log(2.0), atol=2e-3)
    # Values: position in mm from half the frame height, width from hardness and edge blur (reference f-number without camera)
    frame_h = 1080 * 25.0 / 1000.0
    v = m1["modules"]["graduated"]["values"]
    assert v == {"angle_deg": 0.0, "offset_mm": 0.0, "width_mm": pytest.approx(0.30 * frame_h + 1.2 * 24.0 / 8.0),
                 "soft": 1.0, "reverse": 0.0}
    m2, _ = _bake(dict(VALUES, hardness="hart", position=0.5, angleDeg=30.0, reverse=True), _bake_ctx(f_number=4.0))
    v2 = m2["modules"]["graduated"]["values"]
    assert v2["angle_deg"] == 30.0 and v2["offset_mm"] == pytest.approx(0.5 * frame_h / 2.0)
    assert v2["width_mm"] == pytest.approx(0.02 * frame_h + 1.2 * 24.0 / 4.0)
    assert v2["soft"] == 0.0 and v2["reverse"] == 1.0
