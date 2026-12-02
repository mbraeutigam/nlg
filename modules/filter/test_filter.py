"""Lab test of the lens filter (modules/filter/lab.py, via the generated registry nlglab.gen.modules)."""

from types import SimpleNamespace

import numpy as np
import pytest

from nlglab.gen import modules as reg
from nlglab.plugin_base import validate_values
from nlglab.spectral import WL


def _plugin(**values):
    cls = reg.LAB["filter"].PLUGIN
    return cls(validate_values(cls.schema, values), ".")


def test_registered_under_old_id():
    # The identifier stays nlg.mod.filter (presets, order); short name and field plugin: filter
    cls = reg.PLUGIN_CLASSES["nlg.mod.filter"]
    assert cls is reg.LAB["filter"].FilterMod and reg.PLUGIN_MODULE["filter"] == "filter"


def test_edge_filters_block_short_wavelengths():
    t = reg.LAB["filter"].transmission("rot")
    assert t[WL < 550].max() < 0.05 and t[WL > 650].min() > 0.8
    assert np.all((t >= 0) & (t <= 1))


def test_neutral_density_and_unknown_kind():
    lab = reg.LAB["filter"]
    assert np.allclose(lab.transmission("neutral", stops=3.0), 1 / 8)
    with pytest.raises(ValueError, match="Unknown filter"):
        lab.transmission("lila")


def test_prepare_registers_spectral_mod():
    p = _plugin(kind="neutral", stops=1.0, compensate=False)
    ctx = SimpleNamespace(extras={})
    p.prepare(ctx)
    (entry,) = ctx.extras["spectral_mods"].values()
    assert entry["id"] == "nlg.mod.filter" and entry["compensate"] is False and np.allclose(entry["t"], 0.5)
