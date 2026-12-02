"""Lab test of the starbursts (modules/starburst/lab.py, via the generated registry nlglab.gen.modules)."""

from types import SimpleNamespace

import numpy as np

from nlglab.gen import modules as reg
from nlglab.plugin_base import validate_values


def _plugin(**values):
    cls = reg.LAB["starburst"].PLUGIN
    return cls(validate_values(cls.schema, values), ".")


def _ctx(f_number=None, um=20.0):
    return SimpleNamespace(um_per_px=um, camera=SimpleNamespace(f_number=f_number))


def test_registered_with_bake_exact():
    assert reg.PLUGIN_CLASSES["nlg.op.starburst"] is reg.LAB["starburst"].Starburst
    assert ("starburst", reg.LAB["starburst"].bake_exact) in reg.EXACT_BAKES


def test_directions_even_and_odd_blades():
    assert len(_plugin(blades=8).directions()) == 8
    assert len(_plugin(blades=7).directions()) == 14  # odd: both edge normals
    assert len(_plugin(kind="sternfilter", points="4").directions()) == 4


def test_spikes_longer_when_stopped_down():
    k8, s8 = _plugin().kernels(_ctx(8.0))
    k16, s16 = _plugin().kernels(_ctx(16.0))
    assert k16[0].shape[0] > k8[0].shape[0] and np.all(s16 > s8)


def test_zero_strength_is_identity():
    data = np.ones((6, 6, 3))
    assert _plugin(strength=0.0).apply(data, _ctx()) is data


def test_bake_exact_entry_for_scene_optics():
    p = _plugin(strength=2.0)
    bctx = SimpleNamespace(context=SimpleNamespace(camera=SimpleNamespace(f_number=11.0)))
    m = {"sceneOptics": [{"op": "glow"}]}
    reg.LAB["starburst"].bake_exact(p, bctx, m, None)
    assert m["sceneOptics"][1] == {"op": "starburst", "values": dict(p.values), "fNumber": 11.0, "amount": 2.0}
    k_mod, s_mod = reg.LAB["starburst"].starburst_kernels(p.values, 20.0, 11.0)
    k_plug, s_plug = p.kernels(_ctx(11.0))
    assert np.array_equal(s_mod, s_plug) and all(np.array_equal(a, b) for a, b in zip(k_mod, k_plug))
