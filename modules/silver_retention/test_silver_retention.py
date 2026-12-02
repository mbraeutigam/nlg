"""Lab test of the silver retention on the negative (modules/silver_retention/lab.py, via the generated registry
nlglab.gen.modules)."""

from types import SimpleNamespace

import numpy as np
import pytest

from nlglab.effects import silver
from nlglab.gen import modules as reg
from nlglab.plugin_base import validate_values
from nlglab.spectral import WL


def _plugin(**values):
    cls = reg.LAB["silver_retention"].PLUGIN
    return cls(validate_values(cls.schema, values), ".")


def test_registered():
    assert reg.PLUGIN_CLASSES["nlg.op.silver-retention"] is reg.LAB["silver_retention"].SilverRetention


def test_silver_spectrum_neutral_at_550():
    s = silver.silver_spectrum()
    assert s[WL == 550][0] == pytest.approx(1.0) and s[0] > s[-1]  # slightly rising toward blue


def test_prepare_installs_silver_with_fog_from_probe():
    p = _plugin(retained=0.5, weights={"red": 0.1})
    ctx = SimpleNamespace(dyes=SimpleNamespace(silver=None),
                          reference_probe=lambda e: np.array([[0.2, 0.3, 0.4]]))
    p.prepare(ctx)
    s = ctx.dyes.silver
    assert s.retained == 0.5 and s.compensate is True
    assert np.allclose(s.weights, [0.1, 0.2, 0.2]) and np.allclose(s.fog, [0.2, 0.3, 0.4])


def test_needs_dye_model():
    p = _plugin()
    with pytest.raises(RuntimeError, match="dye model"):
        p.prepare(SimpleNamespace(dyes=None, reference_probe=lambda e: np.zeros((1, 3))))
