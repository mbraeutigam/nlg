"""Lab test of the defocus (modules/defocus/lab.py, via the generated registry nlglab.gen.modules). The functional tests
and the guards of the construction rules are in lab/tests/test_bokeh.py."""

from types import SimpleNamespace

import numpy as np

from nlglab.gen import modules as reg
from nlglab.plugin_base import validate_values


def test_registered():
    assert reg.PLUGIN_CLASSES["nlg.op.defocus"] is reg.LAB["defocus"].Defocus


def test_mask_choices_match_engine_order():
    lab = reg.LAB["defocus"]
    assert lab.Defocus.schema["mask"].choices == lab.MASKS  # order as BokehMask of the engine
    assert lab.Defocus.schema["maxKernelPx"].default == lab.MAX_KERNEL_PX


def test_without_depth_no_effect_and_note():
    cls = reg.LAB["defocus"].PLUGIN
    p = cls(validate_values(cls.schema, {}), ".")
    data = np.ones((8, 8, 3))
    ctx = SimpleNamespace(extras={}, notes=[])
    assert p.apply(data, ctx) is data and ctx.notes
