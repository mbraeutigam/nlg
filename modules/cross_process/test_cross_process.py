"""Lab test of cross processing (modules/cross_process/lab.py, via the generated registry nlglab.gen.modules)."""

from types import SimpleNamespace

import numpy as np

from nlglab.gen import modules as reg
from nlglab.plugin_base import validate_values


def test_registered():
    assert reg.PLUGIN_MODULE["cross-process"] == "cross_process"
    assert reg.PLUGIN_CLASSES["nlg.op.cross-process"] is reg.LAB["cross_process"].CrossProcess


def test_prepare_hands_activity_and_fog_to_develop():
    cls = reg.LAB["cross_process"].PLUGIN
    p = cls(validate_values(cls.schema, {"activity": 1.2, "fog": {"blue": 0.1}}), ".")
    ctx = SimpleNamespace(extras={})
    p.prepare(ctx)
    cross = ctx.extras["cross"]
    assert cross["activity"] == 1.2 and np.allclose(cross["fog"], [0.04, 0.03, 0.1])
