"""Lab test of irradiation (modules/irradiation/lab.py, via the generated registry nlglab.gen.modules)."""

from types import SimpleNamespace

import numpy as np

from nlglab.gen import modules as reg
from nlglab.plugin_base import validate_values


def _plugin(**values):
    cls = reg.LAB["irradiation"].PLUGIN
    return cls(validate_values(cls.schema, values), ".")


def test_registered_lab_only():
    assert reg.PLUGIN_CLASSES["nlg.op.irradiation"] is reg.LAB["irradiation"].Irradiation
    assert "irradiation" not in reg.BAKE_SITE and "irradiation" not in reg.PARAMS  # no baking, no live controls


def test_blur_per_layer_and_sharpness():
    rng = np.random.default_rng(1)
    data = rng.uniform(0.0, 1.0, (40, 40, 3))
    ctx = SimpleNamespace(um_per_px=1.0)
    soft = _plugin().apply(data, ctx)
    sharp = _plugin(sharpness=4.0).apply(data, ctx)
    assert soft.std() < sharp.std() < data.std()
    only_red = _plugin(sigmaUm={"green": 0.0, "blue": 0.0}).apply(data, ctx)
    assert np.array_equal(only_red[..., 1:], data[..., 1:]) and not np.array_equal(only_red[..., 0], data[..., 0])
