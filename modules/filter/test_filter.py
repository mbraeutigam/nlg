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


def test_didymium_curve():
    """Preset didym (kind kurve): the CSV is what tools/make_didymium.py writes, with the yellow band of neodymium."""
    from pathlib import Path

    from nlglab.pack_bake import filter_transmission
    from nlglab.spectral import read_csv_table

    table = read_csv_table(Path(reg.__file__).parents[2] / "data/filter/didym/transmission.csv")
    assert np.array_equal(table[:, 0], WL)
    t = table[:, 1]
    assert 580 <= WL[t.argmin()] <= 590 and t.min() < 0.05  # almost no light in the yellow
    assert t[WL == 550] > 0.85 and t[(WL >= 620) & (WL <= 660)].min() > 0.85  # green and red pass
    assert t[WL == 525] < 0.45 and t[WL == 445] < 0.5  # second band of neodymium, blue band of praseodymium
    assert np.array_equal(filter_transmission({"kind": "kurve", "transmission": list(t)}, WL), t)
    with pytest.raises(ValueError, match="transmission needs 81 values"):
        filter_transmission({"kind": "kurve"}, WL)
