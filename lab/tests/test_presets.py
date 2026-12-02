import pytest

from nlglab import LAB_ROOT
from nlglab.pipeline import build, check_domains
from nlglab.plugins import get_plugin_class
from nlglab.presets import PresetLibrary, apply_group_from, apply_overrides


def entry(preset, short):
    return next(e for e in preset.chain if e.short == short)


def test_resolve_film_preset(library):
    p = library.resolve("warm400")
    assert p.id == "nlg.film.warm400"
    shorts = [e.short for e in p.chain]
    assert shorts[0] == "film-exposure" and shorts[-1] == "grain"
    assert {"develop", "dyes", "halation"} <= set(shorts)
    assert p.status == "original"
    assert entry(p, "develop").values["contrast"] == 1.0
    assert p.data_status == "estimate"  # film data comes from the own model (tools/build_film.py)


def test_override_by_plugin_and_group(library):
    p = library.resolve("warm400")
    apply_overrides(p, {"develop.contrast": 1.2, "color.pushPull": 1, "grain.strength": 0.5})
    assert entry(p, "develop").values["contrast"] == 1.2
    assert entry(p, "develop").values["pushPull"] == 1.0
    assert entry(p, "grain").values["strength"] == 0.5
    assert p.status == "angepasst"


def test_override_errors(library):
    p = library.resolve("warm400")
    with pytest.raises(ValueError):
        apply_overrides(p, {"develop.contrast": 5})  # outside the range
    with pytest.raises(KeyError):
        apply_overrides(p, {"develop.nichtda": 1})
    with pytest.raises(KeyError):
        apply_overrides(p, {"bokeh.strength": 1})  # no such group in the film


def test_group_from_other_film(library):
    p = library.resolve("warm400")
    apply_group_from(p, "grain", library.resolve("bwneutral400"))
    assert entry(p, "grain").values["rmsGranularity"] == entry(library.resolve("bwneutral400"), "grain").values["rmsGranularity"]
    assert p.status == "angepasst"


def test_derived_preset_inherits(tmp_path):
    (tmp_path / "derived.yaml").write_text(
        "preset: nlg.film.test-derived\nversion: 0.1.0\nkind: film\nname: Test\n"
        "base: nlg.film.warm400@^0.3\noverrides:\n  develop: { contrast: 1.3 }\n  halation: { amount: 3.0 }\n",
        encoding="utf-8",
    )
    lib = PresetLibrary(LAB_ROOT, extra_dirs=(tmp_path,))
    p = lib.resolve("test-derived")
    assert entry(p, "develop").values["contrast"] == 1.3
    assert entry(p, "halation").values["amount"] == 3.0
    assert p.status == "original"  # values of the preset itself are not a change
    assert p.defaults["output"] == "nlg.scan.neutral"


def test_lab_scan_preset_inherits_neutral_scan(library):
    p = library.resolve("nlg.scan.lab")
    v = p.chain[0].values
    assert v["grayBalance"] == "integrate-to-gray"
    assert v["dynamics"]["algorithm"] == "exposure-fusion" and v["dynamics"]["strength"] == 0.35


def test_domain_order_is_checked(library):
    pipe = build(library, "warm400")
    wrong = [pipe.plugins[3], pipe.plugins[0], *pipe.plugins[4:]]
    with pytest.raises(ValueError):
        check_domains(wrong)


def test_version_constraint():
    with pytest.raises(KeyError):
        get_plugin_class("nlg.op.develop@^1")


def test_all_presets_resolve(library):
    for pid in library.ids():
        library.resolve(pid)


def test_duplicate_preset_id_is_rejected(tmp_path):
    (tmp_path / "presets").mkdir()
    for name in ("a.yaml", "b.yaml"):
        (tmp_path / "presets" / name).write_text("preset: nlg.test.twice\nkind: output\n", encoding="utf-8")
    with pytest.raises(ValueError, match="a.yaml.*b.yaml"):
        PresetLibrary(tmp_path)
