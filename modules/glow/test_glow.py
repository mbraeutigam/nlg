"""Lab test of the glow (modules/glow/lab.py, via the generated registry nlglab.gen.modules): pure bake module that appends an
entry to sceneOptics."""

from types import SimpleNamespace

import pytest

from nlglab import LAB_ROOT
from nlglab.gen import modules as reg
from nlglab.module_bake import BakeContext, BakeOut
from nlglab.plugin_base import validate_values

VALUES = {"amount": 0.22, "radiusUm": 450.0, "fNumberRef": 2.8}


def _bake(values: dict, f_number=None, m: dict | None = None, **kw) -> list:
    m = {"modules": {}} if m is None else m
    reg.LAB["glow"].bake_from_pack(BakeContext(f_number=f_number), values, BakeOut("glow", m, {}, **kw))
    return m["sceneOptics"]


def test_bake_writes_declared_only():
    with pytest.raises(ValueError, match="glow.scene_ops"):
        _bake(VALUES, out={}, writes=())
    m = {"modules": {}}
    _bake(VALUES, m=m)
    assert m["modules"]["glow"] == {"selected": True, "values": {}}  # no baked values


def test_stopping_down_shrinks_halo():
    # Reference aperture (f_number None) and wider open: q = 1; stopped down to 5.6 with reference 2.8: q = 0.5, radius ∝ q³,
    # strength ∝ q²
    for f in (None, 2.8, 1.4):
        (op,) = _bake(VALUES, f)
        assert op == {"op": "glow", "amount": 0.22, "radiusUm": 450.0}
    (op,) = _bake(VALUES, 5.6)
    assert op["amount"] == pytest.approx(0.22 * 0.25) and op["radiusUm"] == pytest.approx(450.0 * 0.125)
    # Exact path (plugin) and pack path compute the same
    plugin = reg.LAB["glow"].PLUGIN(validate_values(reg.LAB["glow"].PLUGIN.schema, VALUES), LAB_ROOT)
    assert plugin.effective(SimpleNamespace(camera=SimpleNamespace(f_number=5.6))) == (op["amount"], op["radiusUm"])


def test_entries_append_in_order():
    # Each block in the recipe appends an entry (exposure: every entry), the list stays in order
    m = {"modules": {}, "sceneOptics": [{"op": "veil", "amount": 0.03, "radiusUm": 6000.0}]}
    ops = _bake(VALUES, m=m)
    _bake(dict(VALUES, amount=0.1), m=m)
    assert [o["op"] for o in ops] == ["veil", "glow", "glow"] and ops[2]["amount"] == 0.1
