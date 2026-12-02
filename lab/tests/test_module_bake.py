"""Dispatcher of the modules in baking (module_bake.py, Plan 3 task 3), the same cases as engine/tests/test_pack.cpp.

The tests check the rules with their own bake tables (TABLES, without the light sources) and with the generated ones (from task 5).
"""

from __future__ import annotations

import json

import numpy as np
import pytest

from nlglab import LAB_ROOT
from nlglab.module_bake import BakeContext, BakeOut, bake_modules, baked_plugins, resolve_selection
from nlglab.pack_bake import Pack

CREATIVE = LAB_ROOT.parent / "core/presets/src/main/assets/packs/creative.json"

TABLES = {
    "plugin_module": {"graduated": "graduated", "light-leak": "light_leak", "second-exposure": "sabattier_film",
                      "dodge-burn": "dodge", "second-exposure-paper": "sabattier_paper", "toning": "toning"},
    "bake_site": {"graduated": "exposure", "light_leak": "exposure", "sabattier_film": "film", "dodge": "output",
                  "sabattier_paper": "output", "toning": "output"},
    "exclusive": {"sabattier_film": "sabattier", "sabattier_paper": "sabattier"},
    "bake_out": {"graduated": {"angle_deg": 1, "rgb": 3}},
    "bake_writes": {"light_leak": ("leak",)},
    "bakes": {"exposure": {"graduated": lambda ctx, v, out: out.set("angle_deg", v["angleDeg"])}, "film": {},
              "output": {}},
    # Module IDs without a variant (Plan 4b, task 2): selectable or not, default values of selectable modules
    "selectable": {"graduated": True, "light_leak": True, "halation": False},
    "module_defaults": {"graduated": {"angleDeg": 5.0, "reverse": False}, "light_leak": {"seed": 1.0}},
}


class _Creative:
    """Only creative.json of the app pack (resolve_selection needs only Pack.module)."""

    creative = json.loads(CREATIVE.read_text(encoding="utf-8"))
    module = Pack.module


PACK = _Creative()


def _bake(selection):
    m, arrays = {"modules": {}}, {}
    for site in ("exposure", "film", "output"):
        bake_modules(site, BakeContext(), selection, m, arrays, tables=TABLES)
    return m, arrays


def test_resolve_selection_maps_plugins():
    sel = resolve_selection(PACK, ["verlauf2-weich"], tables=TABLES)
    assert [mod for mod, _ in sel] == ["graduated"]
    with pytest.raises(ValueError, match="Block aura135: module glow does not match plugin glow"):
        resolve_selection(PACK, ["verlauf2-weich", "aura135"], tables=TABLES)  # glow is missing in TABLES
    m, _ = _bake(sel)
    assert m["modules"] == {"graduated": {"selected": True, "values": {"angle_deg": sel[0][1]["angleDeg"]}}}
    # With the generated tables (from task 8): all blocks from creative.json have a module with bake
    # Since Plan 5b, task 1, the non-selectable film modules (halation, adjacency, grain) bake too
    # New modules with bake are added without manual work (R56): today's plugins are a superset of the known list.
    assert baked_plugins() >= {"graduated", "light-leak", "multi-exposure", "dodge-burn", "second-exposure",
                               "second-exposure-paper", "toning", "glow", "diffusion", "veil", "halation", "adjacency",
                               "grain"}
    assert {e["plugin"] for e in PACK.creative["modules"]} <= baked_plugins()
    gen = resolve_selection(PACK, ["verlauf2-weich", "aura135", "rueckwand", "doppel", "rand-nachbelichten"])
    assert [mod for mod, _ in gen] == ["graduated", "glow", "light_leak", "multi_exposure", "dodge"]


def test_unselectable_film_modules_always_bake():
    """Plan 5b, task 1: Non-selectable modules with bake (halation, adjacency, grain) bake at their site on every
    bake, without a selection; they are selected only if their section is in film.json. Selectable modules of the site
    (sabattier_film) bake only with a selection."""
    film = json.loads((CREATIVE.parent / "films/warm400/film.json").read_text(encoding="utf-8"))
    m, arrays = {"modules": {}}, {}
    bake_modules("film", BakeContext(film=film), [], m, arrays)
    assert set(m["modules"]) == {"halation", "adjacency", "grain"} and arrays == {}
    assert all(e["selected"] is True for e in m["modules"].values())
    without = {k: v for k, v in film.items() if k not in ("halation", "grain")}
    m = {"modules": {}}
    bake_modules("film", BakeContext(film=without), [], m, arrays)
    assert set(m["modules"]) == {"adjacency"}
    for site in ("exposure", "output"):  # other sites: nothing without a selection
        m = {"modules": {}}
        bake_modules(site, BakeContext(film=film), [], m, arrays)
        assert m["modules"] == {}


@pytest.mark.parametrize("order", [["sabattier-film", "sabattier-papier"], ["sabattier-papier", "sabattier-film"]])
def test_resolve_selection_exclusive_generated(order):
    # Generated tables (from task 7): exclusive sabattier from module.yaml, the paper Sabattier wins
    assert [mod for mod, _ in resolve_selection(PACK, order)] == ["sabattier_paper"]
    assert [mod for mod, _ in resolve_selection(PACK, ["sabattier-film"])] == ["sabattier_film"]


@pytest.mark.parametrize("order", [["sabattier-film", "sabattier-papier"], ["sabattier-papier", "sabattier-film"]])
def test_resolve_selection_order_and_exclusive(order):
    sel = resolve_selection(PACK, order, tables=TABLES)
    assert [mod for mod, _ in sel] == ["sabattier_paper"]
    m, _ = _bake(sel)
    assert list(m["modules"]) == ["sabattier_paper"]
    assert [mod for mod, _ in resolve_selection(PACK, ["sabattier-film"], tables=TABLES)] == ["sabattier_film"]


@pytest.mark.parametrize("order,module,key,want", [
    (["selen", "sepia"], "toning", "toner", "selen"),
    (["sepia", "selen"], "toning", "toner", "sepia"),
    (["rand-nachbelichten", "himmel-nachbelichten"], "dodge", "edges", "all"),
    (["himmel-nachbelichten", "rand-nachbelichten"], "dodge", "edges", "top"),
])
def test_resolve_selection_duplicate_first_wins(order, module, key, want):
    sel = resolve_selection(PACK, order, tables=TABLES)
    assert len(sel) == 1 and sel[0][0] == module and sel[0][1][key] == want


def test_resolve_selection_exposure_keeps_every_entry():
    sel = resolve_selection(PACK, ["verlauf2-weich", "verlauf3-hart"], tables=TABLES)
    assert [v["hardness"] for _, v in sel] == ["weich", "hart"]
    m, _ = _bake(sel)  # the last entry overwrites the baked values, as in the engine
    assert m["modules"]["graduated"]["values"]["angle_deg"] == sel[1][1]["angleDeg"]


def test_unknown_module_value_rejected():
    with pytest.raises(ValueError) as e:
        resolve_selection(PACK, ["verlauf2-weich"], {"graduated.gibtsnicht": 1.0}, tables=TABLES)
    assert str(e.value) == "graduated.gibtsnicht: unknown value"
    with pytest.raises(ValueError) as e:
        resolve_selection(PACK, ["gibtsnicht"], tables=TABLES)
    assert str(e.value) == "Creative block gibtsnicht not in pack"
    sel = resolve_selection(PACK, ["verlauf2-weich"], {"graduated.reverse": 1.0, "graduated.angleDeg": 30.0},
                            tables=TABLES)
    assert sel[0][1]["reverse"] is True and sel[0][1]["angleDeg"] == 30.0  # switches stay switches


def test_resolve_selection_selectable_falls_back_to_registry():
    """Own tables without the key selectable: selectable or not comes from the registry (SELECTABLE), as the
    engine takes it from module_table() (review Plan 4b, task 2)."""
    tables = {k: v for k, v in TABLES.items() if k != "selectable"}
    with pytest.raises(ValueError, match="^Module halation is not selectable$"):
        resolve_selection(PACK, ["halation"], tables=tables)
    with pytest.raises(ValueError, match="Creative block gibtsnicht not in pack"):
        resolve_selection(PACK, ["gibtsnicht"], tables=tables)


def test_resolve_selection_module_id():
    """A module ID instead of a variant (Plan 4b, task 2): values = default values of the module (MODULE_DEFAULTS),
    with moduleValues with the prefix plugin applied on top; multiple mentions and recipe order as with variants."""
    from nlglab.gen.modules import MODULE_DEFAULTS

    sel = resolve_selection(PACK, ["graduated"])
    assert sel == [("graduated", MODULE_DEFAULTS["graduated"])]
    assert sel[0][1] is not MODULE_DEFAULTS["graduated"]  # copy, the table stays untouched
    sel = resolve_selection(PACK, ["graduated"], {"graduated.angleDeg": 30, "graduated.reverse": 1})
    assert sel[0][1] == dict(MODULE_DEFAULTS["graduated"], angleDeg=30, reverse=True)
    assert MODULE_DEFAULTS["graduated"]["angleDeg"] == 0.0 and MODULE_DEFAULTS["graduated"]["reverse"] is False
    # dotted path and null in the default values as in a variant
    sel = resolve_selection(PACK, ["light_leak", "multi_exposure"], {"light-leak.attenuation.green": 0.5,
                                                                     "multi-exposure.shutterS": 2.0})
    assert [mod for mod, _ in sel] == ["light_leak", "multi_exposure"]
    assert sel[0][1]["attenuation"]["green"] == 0.5 and sel[1][1]["shutterS"] == 2.0
    assert MODULE_DEFAULTS["multi_exposure"]["shutterS"] is None
    # at exposure every entry in recipe order, at film/output the first one wins (variant or module ID)
    sel = resolve_selection(PACK, ["verlauf2-weich", "graduated"])
    assert [v["hardness"] for _, v in sel] == ["weich", "weich"] and sel[1][1]["angleDeg"] == 0.0
    assert resolve_selection(PACK, ["toning", "selen"])[0][1] == MODULE_DEFAULTS["toning"]
    assert resolve_selection(PACK, ["selen", "toning"])[0][1]["toner"] == "selen"
    # exclusive also with module IDs: the paper Sabattier wins
    assert [m for m, _ in resolve_selection(PACK, ["sabattier_paper", "sabattier-film"])] == ["sabattier_paper"]
    # own tables (tables): default values and selectability from there
    sel = resolve_selection(PACK, ["graduated"], {"graduated.angleDeg": 7.0}, tables=TABLES)
    assert sel == [("graduated", {"angleDeg": 7.0, "reverse": False})]
    assert TABLES["module_defaults"]["graduated"]["angleDeg"] == 5.0


def test_module_defaults_match_plugin_schema():
    """MODULE_DEFAULTS (generated) equal the default values from plugin_schema for every selectable module; SELECTABLE
    names all modules except the core."""
    from nlglab.gen.modules import MODULE_DEFAULTS, SELECTABLE
    from nlglab.modules_schema import plugin_schema

    def defaults(schema: dict) -> dict:
        return {k: defaults(p.fields) if p.kind == "object" else p.default for k, p in schema.items()}

    wanted = [mid for mid, sel in SELECTABLE.items() if sel]
    # the ten selectable modules at the start of Plan 5b; new selectable modules are added without manual work (R56)
    assert set(wanted) >= {"graduated", "multi_exposure", "light_leak", "sabattier_film", "dodge", "sabattier_paper",
                           "diffusion", "glow", "toning", "veil"}
    assert "core" not in SELECTABLE and SELECTABLE["halation"] is False
    assert set(MODULE_DEFAULTS) == set(wanted)
    for mid in wanted:
        want = defaults(plugin_schema(mid))
        assert MODULE_DEFAULTS[mid] == want, mid
        assert json.dumps(MODULE_DEFAULTS[mid]) == json.dumps(want), mid  # also order and kinds


def test_resolve_selection_messages():
    """Non-selectable module and unknown ID: messages word for word the same as in the engine (pack_module_selection_without_variant)."""
    for modules, msg in ((["halation"], "Module halation is not selectable"),
                         (["gibtsnicht"], "Creative block gibtsnicht not in pack"),
                         (["core"], "Creative block core not in pack")):
        for tables in (None, TABLES):
            with pytest.raises(ValueError) as e:
                resolve_selection(PACK, modules, tables=tables)
            assert str(e.value) == msg, (modules, tables is None)


def test_module_field_checked():
    """Every block names its module (creative.json "module"); wrong or missing is an error, as in the engine
    (pack_modules_listed_and_checked)."""
    import copy

    class _Edited:
        creative = copy.deepcopy(PACK.creative)
        module = Pack.module

    edited = _Edited()
    entry = next(e for e in edited.creative["modules"] if e["id"] == "selen")
    assert [mod for mod, _ in resolve_selection(edited, ["selen"])] == ["toning"]
    entry["module"] = "dodge"
    with pytest.raises(ValueError, match="Block selen: module dodge does not match plugin toning"):
        resolve_selection(edited, ["selen"])
    del entry["module"]
    with pytest.raises(ValueError, match="Block selen: field module is missing"):
        resolve_selection(edited, ["selen"])


def test_bake_out_rejects_undeclared_table():
    m, arrays = {}, {}
    out = BakeOut("light_leak", m, arrays, out={}, writes=("leak",))
    with pytest.raises(ValueError, match="light_leak.print_ev"):
        out.put_table("print_ev", np.zeros((1, 1, 1)))
    with pytest.raises(ValueError, match="scene_ops"):
        out.scene_ops
    out.put_table("leak", np.ones((1, 1, 2)))
    assert arrays["leak"].dtype == np.float16 and m["modules"]["light_leak"]["selected"] is True
    g = BakeOut("graduated", m, arrays, out={"angle_deg": 1, "rgb": 3}, writes=())
    g.set("rgb", [1, 2, 3])
    assert m["modules"]["graduated"]["values"]["rgb"] == [1.0, 2.0, 3.0]
    with pytest.raises(ValueError, match="graduated.gibtsnicht"):
        g.set("gibtsnicht", 1.0)
    with pytest.raises(ValueError, match="graduated.rgb"):
        g.set("rgb", 1.0)


@pytest.mark.parametrize("order,want", [(["selen", "sepia"], "selen"), (["sepia", "selen"], "sepia")])
def test_toning_first_variant_wins_generated(order, want):
    """Generated tables (from task 8): toning bakes at the site output, the first variant takes effect (like the engine,
    pack_module_selection_toning_and_lights)."""
    sel = resolve_selection(PACK, order)
    assert [mod for mod, _ in sel] == ["toning"] and sel[0][1]["toner"] == want


def test_lights_keep_every_entry_in_recipe_order_generated():
    """Generated tables (from task 8): glow, diffusion and veil bake at the site exposure, every entry in
    recipe order, even the same variant twice; sceneOptics follows this order."""
    order = ["patina35", "flou1-4", "aura135", "aura135"]
    sel = resolve_selection(PACK, order)
    assert [mod for mod, _ in sel] == ["veil", "diffusion", "glow", "glow"]
    m, arrays = {"modules": {}}, {}
    bake_modules("exposure", BakeContext(f_number=None), sel, m, arrays)
    assert [op["op"] for op in m["sceneOptics"]] == ["veil", "diffusion", "glow", "glow"]
    assert m["sceneOptics"][2] == m["sceneOptics"][3] and arrays == {}
    assert set(m["modules"]) == {"veil", "diffusion", "glow"}
    assert all(e == {"selected": True, "values": {}} for e in m["modules"].values())


# --- Block values of all kinds (R46): shared cases with the engine (pack_module_values_all_kinds_match_lab) -------

CASES_PATH = LAB_ROOT / "tests/data/module_values_cases.json"
CASES = json.loads(CASES_PATH.read_text(encoding="utf-8"))["cases"]


def _contains(got, want, where: str) -> None:
    """want is part of got: objects recursive (only the named keys), everything else equal (lists whole)."""
    if isinstance(want, dict):
        assert isinstance(got, dict), where
        for k, v in want.items():
            assert k in got, f"{where}.{k} is missing"
            _contains(got[k], v, f"{where}.{k}")
    else:
        assert isinstance(got, bool) == isinstance(want, bool), f"{where}: {got!r} instead of {want!r}"
        assert got == want, f"{where}: {got!r} instead of {want!r}"


def test_module_values_all_kinds(tmp_path):
    """Number, switch from number, text, dotted path, list with one brush stroke and number for null of the variant. Writes
    the resolution of all cases like run_tests.sh for the engine (there to out/pack_ref/module_values), here to
    tmp_path."""
    from nlglab.module_bake import resolve_cases, write_resolved_cases

    ok = {n: c for n, c in CASES.items() if "expect" in c}
    assert len(ok) >= 6
    for name, case in ok.items():
        sel = resolve_selection(PACK, case["modules"], case["moduleValues"])
        assert [mod for mod, _ in sel] == list(case["expect"]), name
        for (mod, vals), want in zip(sel, case["expect"].values()):
            _contains(vals, want, f"{name}: {mod}")
    # creative.json stays untouched (deep copy): dotted path and list change only the resolved values
    assert PACK.module("balgen")["values"]["attenuation"]["green"] == 0.35
    assert PACK.module("pinsel")["values"]["strokes"] == []
    out = tmp_path / "module_values" / "resolved.json"
    write_resolved_cases(PACK, CASES_PATH, out)
    resolved = json.loads(out.read_text(encoding="utf-8"))
    assert json.loads((out.parent / "cases.json").read_text(encoding="utf-8"))["cases"] == CASES
    assert resolved == json.loads(json.dumps(resolve_cases(PACK, CASES)))
    assert set(resolved) == set(CASES)


def test_module_values_rejects_bad_keys_and_types():
    """Key without a dot (also without a block), unknown path, path to an object, wrong kind, null and object
    as value: the same messages as the engine."""
    bad = {n: c for n, c in CASES.items() if "error" in c}
    assert len(bad) >= 5
    for name, case in bad.items():
        with pytest.raises(ValueError) as e:
            resolve_selection(PACK, case["modules"], case["moduleValues"])
        assert case["error"] in str(e.value), f"{name}: {e.value}"
    with pytest.raises(ValueError, match="Value graduated.angleDeg: number expected"):
        resolve_selection(PACK, ["verlauf2-weich"], {"graduated.angleDeg": float("nan")})
    # Huge integer (beyond the range of double): infinite as in the engine, no OverflowError (not in the
    # shared case file, because the JSON reader of the app rejects infinite numbers)
    with pytest.raises(ValueError, match="Value graduated.angleDeg: number expected"):
        resolve_selection(PACK, ["verlauf2-weich"], {"graduated.angleDeg": 10 ** 400})
    stroke = {"points": [[10 ** 400, 0]]}
    with pytest.raises(ValueError, match=r"points\[0\]: point"):
        resolve_selection(PACK, ["pinsel"], {"dodge-burn.strokes": [stroke]})


def test_module_content_choices_cover_creative_and_reject_rest():
    """Every text of the blocks in creative.json is in the choices of its parameter (VALUE_CHOICES), otherwise the
    content check would reject its own value. Text without an enum parameter and lists other than the brush strokes are errors,
    the same in engine and Kotlin (ModuleValueCheck)."""
    from nlglab.gen.modules import VALUE_CHOICES
    from nlglab.module_bake import check_module_content

    def texts(prefix, v):
        if isinstance(v, dict):
            for k, x in v.items():
                yield from texts(f"{prefix}.{k}", x)
        elif isinstance(v, str):
            yield prefix, v

    creative = json.loads((LAB_ROOT.parent / "core/presets/src/main/assets/packs/creative.json").read_text("utf-8"))
    seen = 0
    for m in creative["modules"]:
        for key, text in texts(m["plugin"], m["values"]):
            assert text in VALUE_CHOICES.get(key, ()), f"{m['id']}: {key}={text}"
            check_module_content(key, text)
            seen += 1
    assert seen >= 10
    with pytest.raises(ValueError, match=r"^glow\.mode: choice x not allowed$"):
        check_module_content("glow.mode", "x")
    with pytest.raises(ValueError, match=r"^light-leak\.edge: list not allowed$"):
        check_module_content("light-leak.edge", ["top"])
