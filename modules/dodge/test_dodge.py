"""Lab test of dodge and burn (modules/dodge/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np
import pytest

from nlglab import masks
from nlglab.gen import modules as reg
from nlglab.module_bake import BakeContext, BakeOut

W, H = 16, 12
SELECTED = {"modules": {"dodge": {"selected": True, "values": {}}}}


def _ctx() -> dict:
    yy, xx = np.mgrid[0:H, 0:W]
    return {"px": np.stack([xx + 0.5, yy + 0.5], axis=-1).reshape(-1, 2)}


def _u(**over) -> dict:
    u = {"width": W, "height": H, "manifest": SELECTED}
    u.update(over)
    return u


def test_off_is_identity():
    lab = reg.LAB["dodge"]
    ev = np.zeros((H * W, 1), np.float32)
    # without table print_ev: unchanged (like mod_dodge[0].x = 0)
    assert lab.print_ev(ev, _ctx(), _u(arrays={})) is ev
    assert lab.print_ev(ev, _ctx(), _u()) is ev
    assert np.array_equal(reg.apply_hook("print.ev", ev, _ctx(), _u()), ev)


def test_off_without_selection():
    # Table present but the module not selected: identity (like pack_dodge without selected)
    lab = reg.LAB["dodge"]
    ev = np.zeros((H * W, 1), np.float32)
    pe = np.ones((1, H // 4, W // 4), np.float32)
    off = {"modules": {"dodge": {"selected": False, "values": {}}}}
    assert lab.print_ev(ev, _ctx(), _u(arrays={"print_ev": pe}, manifest=off)) is ev
    assert lab.print_ev(ev, _ctx(), _u(arrays={"print_ev": pe}, manifest={})) is ev


def test_ev_added_from_texture():
    # Table (1, H/4, W/4) in EV: +1 on the left, −0.5 on the right; stretched onto the output image and added to the start value
    pe = np.zeros((1, H // 4, W // 4), np.float32)
    pe[0, :, : W // 8] = 1.0
    pe[0, :, W // 8:] = -0.5
    ev = np.full((H * W, 1), 0.25, np.float32)
    out = reg.apply_hook("print.ev", ev, _ctx(), _u(arrays={"print_ev": pe})).reshape(H, W)
    np.testing.assert_allclose(out[:, 0], 1.25, atol=1e-6)
    np.testing.assert_allclose(out[:, -1], -0.25, atol=1e-6)
    # Table in full size: exactly the values, without zoom
    full = np.random.default_rng(1).normal(size=(1, H, W)).astype(np.float32)
    out = reg.apply_hook("print.ev", np.zeros((H * W, 1), np.float32), _ctx(), _u(arrays={"print_ev": full}))
    assert out.shape == (H * W, 1)
    np.testing.assert_array_equal(out[:, 0], full[0].reshape(-1))


# Baking: image 1440 × 1080 px at 25 µm, table at ¼ resolution (270 × 360, 0.1 mm per pixel)
BAKE_CTX = BakeContext(width_px=1440, height_px=1080, um_per_px=25.0)


def _bake(values: dict, **kw) -> tuple[dict, dict]:
    m, arrays = {"modules": {}}, {}
    reg.LAB["dodge"].bake_from_pack(BAKE_CTX, values, BakeOut("dodge", m, arrays, **kw))
    return m, arrays


def test_bake_writes_declared_only():
    values = {"edgeEv": 0.7, "edgeWidthMm": 6.0, "edges": "all", "strokes": []}
    with pytest.raises(ValueError, match="dodge.print_ev"):
        _bake(values, out={}, writes=())
    m, arrays = _bake(values)
    assert set(arrays) == {"print_ev"} and arrays["print_ev"].shape == (1, 270, 360)
    assert m["modules"]["dodge"] == {"selected": True, "values": {}}


def test_edge_burn_table_from_values():
    # Edge falloff +0.7 EV (rand-nachbelichten): full at the edge, 0 in the middle; the same map as masks.edge_falloff
    _, arrays = _bake({"edgeEv": 0.7, "edgeWidthMm": 6.0, "edges": "all", "strokes": []})
    pe = arrays["print_ev"][0].astype(float)
    want = 0.7 * masks.edge_falloff(270, 360, 100.0, width_mm=6.0, edges="all")
    np.testing.assert_allclose(pe, want, atol=1e-3)
    assert pe[0, 180] == pytest.approx(0.7, abs=1e-3) and pe[135, 180] == 0.0
    # top only (himmel-nachbelichten): the bottom edge stays 0
    _, top = _bake({"edgeEv": 1.0, "edgeWidthMm": 9.0, "edges": "top", "strokes": []})
    assert top["print_ev"][0, 0, 180] > 0.99 and top["print_ev"][0, -1, 180] == 0.0
    # Brush stroke around the image center, −0.5 EV (dodging): −0.5 in the middle, 0 in the corners
    stroke = {"points": [[0.0, 0.0], [2.0, 0.0]], "radiusMm": 3.0, "edgeMm": 2.0, "ev": -0.5}
    _, s = _bake({"edgeEv": 0.0, "edgeWidthMm": 6.0, "edges": "all", "strokes": [stroke]})
    assert s["print_ev"][0, 135, 180] == pytest.approx(-0.5, abs=1e-3) and s["print_ev"][0, 0, 0] == 0.0
    # Stroke 5 mm above the middle, from (0, 5) to (2, 5) mm, +0.5 EV: y points up, the stroke lies in the upper
    # image half (row 85: y = +4.95 mm) and not mirrored below it (row 185: y = −5.05 mm); column 190: x = 1.05 mm
    up = {"points": [[0.0, 5.0], [2.0, 5.0]], "radiusMm": 3.0, "edgeMm": 2.0, "ev": 0.5}
    _, u = _bake({"edgeEv": 0.0, "edgeWidthMm": 6.0, "edges": "all", "strokes": [up]})
    pe = u["print_ev"][0].astype(float)
    assert pe[85, 190] == pytest.approx(0.5, abs=1e-3)
    assert pe[185, 190] == 0.0 and pe[135, 190] == 0.0  # nothing mirrored below and nothing in the middle (5 mm > 4 mm)
    assert pe[:135].sum() > 0.0 and pe[135:].sum() == 0.0
