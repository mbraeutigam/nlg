"""Lab test of the silver retention on the print (modules/silver_retention_print/lab.py, via the generated registry
nlglab.gen.modules)."""

from types import SimpleNamespace

import numpy as np
import pytest

from nlglab.gen import modules as reg
from nlglab.plugin_base import validate_values


def _plugin(**values):
    cls = reg.LAB["silver_retention_print"].PLUGIN
    return cls(validate_values(cls.schema, values), ".")


def test_registered():
    cls = reg.PLUGIN_CLASSES["nlg.op.silver-retention-print"]
    assert cls is reg.LAB["silver_retention_print"].SilverRetentionPrint


def test_needs_print_and_retimes_when_compensating():
    with pytest.raises(RuntimeError, match="print copy"):
        _plugin().prepare(SimpleNamespace(extras={}, dyes=SimpleNamespace(silver=None)))
    calls = []
    for compensate in (True, False):
        ctx = SimpleNamespace(dyes=SimpleNamespace(silver=None),
                              extras={"print_fog": [0.1, 0.1, 0.1],
                                      "print_plugin": SimpleNamespace(retime=lambda: calls.append(1))})
        _plugin(compensate=compensate).prepare(ctx)
        assert np.allclose(ctx.dyes.silver.fog, 0.1)
    assert calls == [1]  # only with compensation does the lab re-determine the printing lights
