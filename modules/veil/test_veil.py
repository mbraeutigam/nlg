"""Lab test of the veil (modules/veil/lab.py, via the generated registry nlglab.gen.modules): pure bake module that
appends an entry to sceneOptics."""

import numpy as np
import pytest

from nlglab.gen import modules as reg
from nlglab.module_bake import BakeContext, BakeOut

_scene_op = reg.LAB["scene_optics"].scene_op  # light sources of the film (module scene_optics)

VALUES = {"amount": 0.035, "radiusUm": 6000.0}


def _bake(values: dict, m: dict | None = None, **kw) -> list:
    m = {"modules": {}} if m is None else m
    reg.LAB["veil"].bake_from_pack(BakeContext(), values, BakeOut("veil", m, {}, **kw))
    return m["sceneOptics"]


def test_bake_writes_declared_only():
    with pytest.raises(ValueError, match="veil.scene_ops"):
        _bake(VALUES, out={}, writes=())
    m = {"modules": {}}
    _bake(VALUES, m=m)
    assert m["modules"]["veil"] == {"selected": True, "values": {}}  # no baked values


def test_single_kernel():
    (op,) = _bake(VALUES)
    assert op == {"op": "veil", "amount": 0.035, "radiusUm": 6000.0}
    # Effect in the renderer (one kernel, PSF = (1 − a) · δ + a · K): uniform light stays, a point of light gives the
    # share a to its surroundings
    flat = np.full((32, 32, 3), 2.0)
    np.testing.assert_allclose(_scene_op(flat, op, 500.0), flat, rtol=1e-6)  # 12 px width
    img = np.zeros((32, 32, 3))
    img[16, 16] = 100.0
    out = _scene_op(img, op, 500.0)
    assert 100.0 * (1.0 - 0.035) <= out[16, 16, 0] < 100.0 and out[0, 0, 0] > 0.0
