"""Lab test of the film aging (modules/film_aging/lab.py, via the generated registry nlglab.gen.modules)."""

from types import SimpleNamespace

import numpy as np

from nlglab.gen import modules as reg
from nlglab.plugin_base import validate_values


def _prepared(**values):
    cls = reg.LAB["film_aging"].PLUGIN
    p = cls(validate_values(cls.schema, values), ".")
    ctx = SimpleNamespace(extras={}, film=SimpleNamespace(iso=400.0))
    p.prepare(ctx)
    return ctx.extras["aging"]


def test_names_plugin_aging_module_film_aging():
    assert reg.PLUGIN_MODULE["aging"] == "film_aging"
    assert reg.PLUGIN_CLASSES["nlg.op.aging"] is reg.LAB["film_aging"].Aging


def test_storage_choices_match_temperatures():
    lab = reg.LAB["film_aging"]
    assert lab.Aging.schema["storage"].choices == tuple(lab.STORAGE_C)


def test_fog_grows_with_years_and_warmth():
    a10 = _prepared(years=10.0)["dfog"]
    a20 = _prepared(years=20.0)["dfog"]
    attic = _prepared(years=10.0, storage="attic")["dfog"]
    freezer = _prepared(years=10.0, storage="freezer")["dfog"]
    assert np.allclose(a20, 2 * a10) and np.all(attic > a10) and np.all(freezer < a10)
    assert np.allclose(_prepared(years=0.0)["dfog"], 0.0)
