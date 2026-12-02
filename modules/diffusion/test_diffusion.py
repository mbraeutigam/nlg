"""Lab test of the diffusion filter (modules/diffusion/lab.py, via the generated registry nlglab.gen.modules): pure
bake module that appends an entry to sceneOptics."""

import numpy as np
import pytest

from nlglab import LAB_ROOT
from nlglab.gen import modules as reg
from nlglab.module_bake import BakeContext, BakeOut
from nlglab.plugin_base import validate_values

VALUES = {"strength": 0.12, "radiusUm": 40.0, "tail": 2.4, "levels": 5.0, "focalLengthMm": 50.0}


def _bake(values: dict, m: dict | None = None, **kw) -> list:
    m = {"modules": {}} if m is None else m
    reg.LAB["diffusion"].bake_from_pack(BakeContext(), values, BakeOut("diffusion", m, {}, **kw))
    return m["sceneOptics"]


def test_bake_writes_declared_only():
    with pytest.raises(ValueError, match="diffusion.scene_ops"):
        _bake(VALUES, out={}, writes=())
    m = {"modules": {}}
    _bake(VALUES, m=m)
    assert m["modules"]["diffusion"] == {"selected": True, "values": {}}  # no baked values


def test_weights_sum_to_one():
    (op,) = _bake(VALUES)
    assert op["op"] == "diffusion" and op["amount"] == 0.12
    # Radii radiusUm · f/50 · 3^i, weights ∝ r^(2 − tail) with sum 1: small kernels carry more (tail > 2)
    np.testing.assert_allclose(op["radiiUm"], [40.0 * 3.0**i for i in range(5)])
    w = np.asarray(op["weights"])
    assert w.sum() == pytest.approx(1.0, abs=1e-12) and np.all(np.diff(w) < 0)
    np.testing.assert_allclose(w[1:] / w[:-1], 3.0 ** (2.0 - 2.4))
    (tele,) = _bake(dict(VALUES, focalLengthMm=100.0, levels=3.0))
    np.testing.assert_allclose(tele["radiiUm"], [80.0, 240.0, 720.0])
    assert sum(tele["weights"]) == pytest.approx(1.0, abs=1e-12)
    # Exact path (Plugin.kernel) and pack path compute the same
    plugin = reg.LAB["diffusion"].PLUGIN(validate_values(reg.LAB["diffusion"].PLUGIN.schema, VALUES), LAB_ROOT)
    radii, wts = plugin.kernel()
    assert radii == op["radiiUm"] and wts.tolist() == op["weights"]
