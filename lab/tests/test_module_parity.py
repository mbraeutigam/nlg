"""Parity cases, bake sets and device tests of the modules (module.yaml parity, Plan 5a, task 6).

The rules apply to all modules (R56); fixed lists only as frozen references from before the move (mod_ref_plan4.txt,
parity_cases_plan5.json).
"""

import importlib.util
import json
import math
import re
import shutil
from pathlib import Path

import pytest
import yaml

from nlglab.modules_schema import (
    _PARITY_CASE_NAME, ENGINE_TESTS_DIR, PARITY_FRAME_KEYS, PARITY_INPUTS, PARITY_STATS, PARITY_STATS_KEYS, ModuleError,
    core_parity_case_names, load_modules, pack_key, qualified,
)

REPO = Path(__file__).resolve().parents[2]
DATA = Path(__file__).resolve().parent / "data"
MODS = load_modules(REPO / "modules")


def _modules():
    return [m for m in MODS if m.stage != "core"]


def _copy(tmp_path: Path) -> Path:
    root = tmp_path / "modules"
    shutil.copytree(REPO / "modules", root, ignore=shutil.ignore_patterns("__pycache__"))
    return root


def _edit_parity(root: Path, mid: str, fn) -> None:
    """Change parity of the module.yaml of mid in the test folder (fn receives the dict and changes it)."""
    p = root / mid / "module.yaml"
    d = yaml.safe_load(p.read_text(encoding="utf-8"))
    par = d.setdefault("parity", {})
    if False in par:  # YAML 1.1 reads off as false
        par["off"] = par.pop(False)
    fn(par)
    if not par:
        del d["parity"]
    p.write_text(yaml.safe_dump(d, sort_keys=False, allow_unicode=True), encoding="utf-8")


def test_every_module_has_parity(tmp_path):
    for m in _modules():
        if m.lab_only:  # without an engine part no parity (Plan 5a, task 7), parity is rejected there
            assert m.parity.empty(), m.id
            continue
        assert m.parity.cases or m.parity.sets or m.parity.tests, m.id
    # without an entry, loading rejects it
    root = _copy(tmp_path)
    mid = next(m.id for m in _modules() if m.parity.cases and not m.parity.off)
    _edit_parity(root, mid, lambda par: par.clear())
    with pytest.raises(ModuleError, match=rf"{mid}/module.yaml.*parity.*required"):
        load_modules(root)


def test_parity_case_names_unique(tmp_path):
    names = list(core_parity_case_names()) + [c.name for m in _modules() for c in m.parity.cases]
    assert len(names) == len(set(names))
    sets = [s.name for m in _modules() for s in m.parity.sets]
    assert len(sets) == len(set(sets))
    # a module case with the name of a core case is rejected
    root = _copy(tmp_path)
    mid = next(m.id for m in _modules() if m.parity.cases)
    _edit_parity(root, mid, lambda par: par["cases"].__setitem__(0, dict(par["cases"][0], name="standard")))
    with pytest.raises(ModuleError, match="'standard' already exists"):
        load_modules(root)


def test_parity_settings_known_names(tmp_path):
    live = {qualified(m, n) for m in MODS if m.hooks for n, p in m.params.items() if p.art == "live"}
    for m in _modules():
        for c in m.parity.cases:
            assert set(c.settings) <= live, (m.id, c.name)
    root = _copy(tmp_path)
    mid = next(m.id for m in _modules() if m.parity.cases)
    _edit_parity(root, mid, lambda par: par["cases"][0]["settings"].__setitem__(f"{mid}.gibtsnicht", 1.0))
    with pytest.raises(ModuleError, match="gibtsnicht"):
        load_modules(root)


def test_parity_off_own_live_params(tmp_path):
    for m in _modules():
        for q in m.parity.off:
            own, _, n = q.partition(".")
            assert own == m.id and m.params[n].art == "live", (m.id, q)
    # off with the control of another module is rejected
    root = _copy(tmp_path)
    owner = next(m for m in _modules() if m.parity.off)
    other = next(m.id for m in _modules() if m.parity.cases and m.id != owner.id)
    _edit_parity(root, other, lambda par: par.__setitem__("off", dict(owner.parity.off)))
    with pytest.raises(ModuleError, match=rf"parity.off"):
        load_modules(root)


def test_parity_set_select_is_own_variant_or_module(tmp_path):
    for m in _modules():
        for s in m.parity.sets:
            assert m.selectable and (s.select in m.variants or s.select == m.id), (m.id, s.name)
    root = _copy(tmp_path)
    m = next(m for m in _modules() if m.parity.sets)
    foreign = next(v for o in _modules() if o.id != m.id for v in o.variants)
    _edit_parity(root, m.id, lambda par: par["sets"][0].__setitem__("select", foreign))
    with pytest.raises(ModuleError, match="neither an own variant"):
        load_modules(root)


def test_parity_set_values_own_pack_params(tmp_path):
    for m in _modules():
        for s in m.parity.sets:
            for q in s.values:
                own, _, n = q.partition(".")
                assert own == m.id and m.params[n].pack is not None, (m.id, q)
                pack_key(m, n)
    root = _copy(tmp_path)
    m = next(m for m in _modules() if any(s.values for s in m.parity.sets))
    live = next(qualified(m, n) for m, n, p in ((m, n, p) for m in MODS for n, p in m.params.items())
                if p.pack is None and m.stage != "core")
    _edit_parity(root, m.id, lambda par: par["sets"][0].setdefault("values", {}).__setitem__(live, 1))
    with pytest.raises(ModuleError, match="only parameters with pack of the module itself"):
        load_modules(root)


def test_parity_tests_exist(tmp_path):
    names = set()
    for cpp in ENGINE_TESTS_DIR.glob("*.cpp"):
        names.update(re.findall(r"^\s*TEST\((\w+)\)", cpp.read_text(encoding="utf-8"), re.M))
    for m in _modules():
        assert set(m.parity.tests) <= names, m.id
    root = _copy(tmp_path)
    mid = _modules()[0].id
    _edit_parity(root, mid, lambda par: par.__setitem__("tests", ["film_shader_gibt_es_nicht"]))
    with pytest.raises(ModuleError, match=r"TEST\(film_shader_gibt_es_nicht\)"):
        load_modules(root)


def test_parity_stats_required_for_stats(tmp_path):
    cases = {c.name for m in _modules() for c in m.parity.cases} | set(core_parity_case_names())
    for m in _modules():
        for c in m.parity.cases:
            assert (c.compare == "stats") == bool(c.stats), (m.id, c.name)
            if c.stats:
                assert c.stats["base"] in cases
    root = _copy(tmp_path)
    m = next(m for m in _modules() if any(c.compare == "stats" for c in m.parity.cases))
    i = next(i for i, c in enumerate(m.parity.cases) if c.compare == "stats")
    _edit_parity(root, m.id, lambda par: par["cases"][i].pop("stats"))
    with pytest.raises(ModuleError, match="required for compare: stats"):
        load_modules(root)


def test_parity_when_manifest_known(tmp_path):
    root = _copy(tmp_path)
    mid = next(m.id for m in _modules() if m.parity.cases)
    _edit_parity(root, mid, lambda par: par["cases"][0].__setitem__("when", {"manifest": "gibtsnicht"}))
    with pytest.raises(ModuleError, match="is not written to the manifest by preview.bake"):
        load_modules(root)


def _tsv_calls() -> list[str]:
    """pack-bake calls of the loop in run_tests.sh (mod_ref) from the generated .tsv, as a mod_ref line."""
    out = []
    for line in (REPO / "engine" / "tests" / "gen" / "module_parity_sets.tsv").read_text(encoding="utf-8").splitlines():
        name, film, output, cct, select, *rest = line.split("\t")
        values = (rest[0] if rest else "").split()
        out.append(" ".join(["mod_ref", name, film, output, cct, select] + [f"--module-set {v}" for v in values]))
    return out


def _new_set_errors(call: str, m, before_names: set) -> list[str]:
    """Shape of a pack-bake call (mod_ref line) of a module that is missing in the copy from Plan 4 (R56), from the
    schema (ParitySet, _parse_parity_set, _parse_parity): name unique, required fields present, values in the schema and equal
    to the entry in parity.sets."""
    from nlglab.modules_schema import _PACK_TEXT, _PARITY_SET_NAME

    parts = call.split()
    if m is None or len(parts) < 6 or parts[0] != "mod_ref":
        return [f"Module {getattr(m, 'id', None)!r}, fields {parts!r}"]
    _, name, film, output, cct, select, *rest = parts
    err = []
    if not _PARITY_SET_NAME.fullmatch(name) or name in before_names:
        err.append(f"Name {name!r} is not valid or already exists")
    if not all(_PACK_TEXT.fullmatch(t) for t in (film, output, select)):
        err.append("film, output or select is not text without whitespace")
    try:
        cct_value = float(cct)
    except ValueError:
        return err + [f"cct {cct!r} is not a number"]
    if not (m.selectable and (select in m.variants or select == m.id)):
        err.append(f"select {select!r} is neither an own variant nor the module")
    if len(rest) % 2 or any(f != "--module-set" for f in rest[::2]):
        return err + [f"Block values {rest!r}"]
    keys = {pack_key(m, n) for n, p in m.params.items() if p.pack is not None}
    values = dict(v.partition("=")[::2] for v in rest[1::2])
    if set(values) - keys or not all(_PACK_TEXT.fullmatch(v) for v in values.values()):
        err.append(f"Block values {values!r} (allowed: pack keys {sorted(keys)})")
    spec = next((s for s in m.parity.sets if s.name == name), None)
    if spec is None or (spec.film, spec.output, float(spec.cct), spec.select) != (film, output, cct_value, select) \
            or {pack_key(m, q.partition(".")[2]) for q in spec.values} != set(values):
        err.append(f"differs from parity.sets in {m.id}/module.yaml")
    return err


def _check_sets_against_before(calls: list[str], mods: dict) -> None:
    """pack-bake calls of the modules from Plan 4 exactly like the 22 mod_ref lines (order free), those of new modules
    only for shape (_new_set_errors)."""
    before = [" ".join(line.split()) for line in (DATA / "mod_ref_plan4.txt").read_text(encoding="utf-8").splitlines()
              if line.strip()]
    before_names = {line.split()[1] for line in before}
    owner = {s.name: m.id for m in mods.values() for s in m.parity.sets}
    known = {owner[n] for n in before_names if n in owner}
    assert sorted(c for c in calls if owner.get(c.split()[1]) in known) == sorted(before)
    for c in calls:
        if owner.get(c.split()[1]) not in known:
            err = _new_set_errors(c, mods.get(owner.get(c.split()[1])), before_names)
            assert not err, (c, err)


def test_parity_sets_match_previous_mod_ref():
    """The same pack-bake calls as the 22 mod_ref lines from Plan 4 for the modules from Plan 4; bake sets of new
    modules only for shape (R56)."""
    from nlglab.gen import modules as gen_modules

    _check_sets_against_before(_tsv_calls(), {m.id: m for m in load_modules(gen_modules.MODULES_DIR)})


def test_parity_sets_new_module_only_form():
    """A new module with its own bake set passes the comparison without manual work (R56); a bake set with a foreign
    pack key and a changed number for an old module break it."""
    import dataclasses

    from nlglab.gen import modules as gen_modules

    mods = {m.id: m for m in load_modules(gen_modules.MODULES_DIR)}
    base = next(m for m in mods.values() if m.parity.sets)
    s = dataclasses.replace(base.parity.sets[0], name="spiel_backset", values={})
    play = dataclasses.replace(base, id="play", parity=dataclasses.replace(base.parity, sets=(s,)))
    mods["play"] = play
    new = " ".join(["mod_ref", s.name, s.film, s.output, str(s.cct), s.select])
    _check_sets_against_before(_tsv_calls() + [new], mods)
    with pytest.raises(AssertionError, match="Block values"):
        _check_sets_against_before(_tsv_calls() + [new + " --module-set gibts.nicht=1"], mods)
    calls = _tsv_calls()
    i = next(i for i, c in enumerate(calls) if "--module-set" in c)
    calls[i] = calls[i].rsplit("=", 1)[0] + "=12345"
    with pytest.raises(AssertionError):
        _check_sets_against_before(calls, {m.id: m for m in load_modules(gen_modules.MODULES_DIR)})


def test_new_set_form_holds_for_current_modules():
    """The shape check for new bake sets fits the schema: every call today would pass it."""
    from nlglab.gen import modules as gen_modules

    mods = {m.id: m for m in load_modules(gen_modules.MODULES_DIR)}
    owner = {s.name: m.id for m in mods.values() for s in m.parity.sets}
    calls = _tsv_calls()
    assert calls
    for c in calls:
        assert not _new_set_errors(c, mods[owner[c.split()[1]]], set()), c
    m = mods[owner[calls[0].split()[1]]]
    assert _new_set_errors(calls[0] + " --module-set gibts.nicht=1", m, set())
    assert _new_set_errors(calls[0], m, {calls[0].split()[1]})


def test_parity_sets_in_run_tests_loop():
    """run_tests.sh bakes the sets in a loop over the .tsv, no fixed mod_ref lines anymore."""
    sh = (REPO / "engine" / "run_tests.sh").read_text(encoding="utf-8")
    assert not re.search(r"^mod_ref [a-z]", sh, re.M)
    assert "engine/tests/gen/module_parity_sets.tsv" in sh


def _manifest(frozen: dict) -> dict:
    """Manifest from the frozen copy: keys (empty), output and selection of the modules."""
    m = {k: {} for k in frozen["keys"]}
    m["output"] = dict(frozen["output"])
    m["modules"] = {k: dict(v) for k, v in frozen["modules"].items()}
    return m


def _frozen_parity_sets() -> dict:
    """Frozen copy from before the move plus the intended cases since the copy (set -> case -> set with the same case
    in the copy, same values expected)."""
    frozen = json.loads((DATA / "parity_cases_plan5.json").read_text(encoding="utf-8"))["sets"]
    assert len(frozen) == 27  # five base sets and 22 bake sets
    # Plan 5a, task 8 (R40): grain also for the neutral output (film "Standard")
    added = {"preview/standard": {"grain": "preview/warm400"}}
    for set_name, cases in added.items():
        for name, like in cases.items():
            assert name not in frozen[set_name]["cases"] and name in frozen[like]["cases"]
            frozen[set_name]["cases"][name] = frozen[like]["cases"][name]
    # Further cases of old modules (audit 2026-12): like the case `like` of the same set, with other values
    variants = {"lateral_ca_singlet": ("lateral_ca", {"lateral_ca.type": 0.0}),
                "lateral_ca_apochromat": ("lateral_ca", {"lateral_ca.type": 2.0}),
                "aging_dark": ("aging", {"aging.fade_light": 0.0}),
                "shadows": ("standard", {"core.shadows": 2.0})}  # core case of docs/49 TST-16
    for ref in frozen.values():
        for name, (like, values) in variants.items():
            assert name not in ref["cases"] and like in ref["cases"]
            ref["cases"][name] = dict(ref["cases"][like], settings=ref["cases"][like]["settings"] | values)
    # Grain at photo scale (docs/49 TST-09): like grain, with the pixel size of a 12 MP frame and lags up to 8 px
    for ref in frozen.values():
        if "grain" in ref["cases"]:
            g = ref["cases"]["grain"]
            ref["cases"]["grain_fine"] = dict(g, frame={"um_per_px": 9.0},
                                              lags=g["lags"] + [[4, 0], [0, 4], [8, 0], [0, 8]])
    return frozen


def _is_number(v) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool) and math.isfinite(v)


def _new_case_errors(name: str, c: dict, got: dict, mods, off: dict, frozen_names: set) -> list[str]:
    """Shape of a case of a module that is missing in the frozen copy (R56: new module without manual work), from the
    schema of module.yaml (ParityCase, _parse_parity_case, _check_parity) and parity_cases: name unique,
    required fields present, values in the schema. Additional entries from parity_info of lab.py are free."""
    err = []
    if not _PARITY_CASE_NAME.fullmatch(name):
        err.append(f"Name {name!r} does not match [a-z][a-z0-9_.]*")
    if name in frozen_names or name in core_parity_case_names():
        err.append(f"Name {name!r} already exists (copy or core case)")
    missing = {"module", "uniforms", "frame", "input"} - set(c)
    if missing:
        return err + [f"Required fields missing: {sorted(missing)}"]
    owner = next((m for m in mods if m.id == c["module"]), None)
    spec = next((pc for pc in owner.parity.cases if pc.name == name), None) if owner else None
    if spec is None:
        return err + [f"Case is not in parity.cases of module {c['module']!r}"]
    live = {qualified(m, n): p for m in mods for n, p in m.params.items() if p.art == "live"}
    for q, v in c["uniforms"].items():
        p = live.get(q)
        if p is None:
            err.append(f"{q}: not a live control")
        elif not _is_number(v):
            err.append(f"{q}: not a finite number ({v!r})")
        elif p.range is not None and not p.range[0] <= v <= p.range[1]:
            err.append(f"{q}: {v} outside of {p.range}")
        elif q in spec.settings:
            if v != spec.settings[q]:
                err.append(f"{q}: {v} instead of {spec.settings[q]} from parity.cases")
        elif v != off.get(q):
            err.append(f"{q}: {v} is neither an own value nor parity.off of another module")
    if set(spec.settings) - set(c["uniforms"]):
        err.append(f"Values from parity.cases are missing: {sorted(set(spec.settings) - set(c['uniforms']))}")
    if set(c["frame"]) - set(PARITY_FRAME_KEYS) or c["frame"] != spec.frame:
        err.append(f"frame {c['frame']!r} (expected {spec.frame!r}, keys from {PARITY_FRAME_KEYS})")
    if c["input"] not in PARITY_INPUTS or c["input"] != spec.input:
        err.append(f"input {c['input']!r} (expected {spec.input!r} from {PARITY_INPUTS})")
    if spec.compare == "stats":
        if c.get("compare") != "stats" or c.get("stat") not in PARITY_STATS:
            err.append(f"compare/stat {c.get('compare')!r}/{c.get('stat')!r}")
        if c.get("base") not in got:
            err.append(f"base {c.get('base')!r} is not a case of this set")
        if not _is_number(c.get("tolerance")):
            err.append("tolerance is missing")
        if any(c.get(k) != spec.stats.get(k) for k in PARITY_STATS_KEYS):
            err.append("statistics fields differ from parity.cases")
    elif "compare" in c or any(k in c for k in PARITY_STATS_KEYS):
        err.append("statistics fields without compare: stats")
    return err


def _check_parity_cases_against_frozen(mods) -> None:
    """Per set of the copy: cases of the core and of the modules from the copy exactly as there (values passed to render, frame entries,
    inputs, statistics limits); cases of new modules only for shape (_new_case_errors). parity.off of a new module may
    be added in the old cases, with exactly the value from parity.off."""
    from nlglab.cli import PARITY_INPUT_FILES, _parity_second_exposure, parity_cases
    from nlglab.gen import modules as gen_modules

    frozen = _frozen_parity_sets()
    frozen_names = {n for ref in frozen.values() for n in ref["cases"]}
    owner = {n: c["module"] for n, c in gen_modules.PARITY_CASES.items()}
    # Modules of the copy: owners of their cases and all modules whose controls appear in a case there
    known = {"core"} | {owner[n] for n in frozen_names if n in owner}
    known |= {q.partition(".")[0] for ref in frozen.values() for c in ref["cases"].values() for q in c["settings"]}
    off = dict(gen_modules.PARITY_OFF)
    for set_name, ref in frozen.items():
        manifest = _manifest(ref["manifest"])
        got = parity_cases(manifest)
        old = {n: c for n, c in got.items() if c["module"] in known}
        assert set(old) == set(ref["cases"]), set_name
        assert _parity_second_exposure(manifest) == bool(ref["exposures"]), set_name
        for name, c in old.items():
            uniforms = {}
            for q, v in c["uniforms"].items():
                if q.partition(".")[0] in known:
                    uniforms[q] = v
                else:  # parity.off of a new module
                    assert q in off and v == off[q], (set_name, name, q)
            e = {"settings": uniforms, "input": PARITY_INPUT_FILES.get(c["input"], "input.bin")}
            if c["frame"]:
                e["frame"] = c["frame"]
            e.update({k: v for k, v in c.items() if k not in ("module", "uniforms", "frame", "input")})
            assert e == ref["cases"][name], (set_name, name)
        for name, c in got.items():
            if c["module"] not in known:
                err = _new_case_errors(name, c, got, mods, off, frozen_names)
                assert not err, (set_name, name, err)


def test_parity_cases_match_previous():
    """Core cases plus module cases give, per set, the same cases with the same values (passed to render), frame entries,
    inputs and statistics limits as the old _write_parity (frozen copy from before the move). The test checks cases of
    new modules only for shape (R56)."""
    from nlglab.gen import modules as gen_modules

    _check_parity_cases_against_frozen(load_modules(gen_modules.MODULES_DIR))


def test_new_case_form_holds_for_current_modules():
    """The shape check for new cases fits the schema: every module case today would pass it."""
    from nlglab.cli import parity_cases
    from nlglab.gen import modules as gen_modules

    mods = load_modules(gen_modules.MODULES_DIR)
    for ref in _frozen_parity_sets().values():
        got = parity_cases(_manifest(ref["manifest"]))
        for name, c in got.items():
            if c["module"] != "core":
                assert not _new_case_errors(name, c, got, mods, gen_modules.PARITY_OFF, set()), name


def _with_play_module(tmp_path: Path, monkeypatch, case: dict, off: dict | None = None) -> list:
    """Copy of modules/ with the toy module play (own parity case case, parity.off off) in tmp_path and the
    registry (PARITY_CASES, PARITY_OFF, lab_module) as gen_modules.py would write it for this folder."""
    from nlglab.gen import modules as gen_modules

    root = tmp_path / "modules"
    shutil.copytree(gen_modules.MODULES_DIR, root, ignore=shutil.ignore_patterns("__pycache__"))
    d = root / "play"
    d.mkdir()
    parity = {"cases": [case]} | ({"off": off} if off else {})
    used = {m.hooks.get("print.color") for m in load_modules(root)}
    order = next(o for o in range(400, 1000) if o not in used)
    yml = {"id": "play", "version": 1, "stage": "print", "hooks": {"print.color": order}, "uniforms": 1,
           "params": {"amount": {"kind": "number", "art": "live", "default": 0.0, "range": [0.0, 1.0],
                                 "level": "basic", "label": {"de": "Stärke", "en": "Amount"},
                                 "help": {"de": "Spielregler.", "en": "Play control."}}},
           "title": {"de": "Spiel", "en": "Play"}, "viewfinder": "same", "parity": parity}
    (d / "module.yaml").write_text(yaml.safe_dump(yml, sort_keys=False, allow_unicode=True), encoding="utf-8")
    (d / "stage.glsl").write_text("vec3 play_print_color(vec3 c, vec2 px) {\n    return c;\n}\n", encoding="utf-8")
    (d / "engine.cpp").write_text('#include "film/film_pass.h"\n#include "film/module.h"\n\nnamespace nlg::preview {\n\n'
                                  "void pack_play(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {\n"
                                  "    v[0][0] = s.play_amount;\n}\n\n}  // namespace nlg::preview\n", encoding="utf-8")
    (d / "lab.py").write_text("def print_color(c, ctx, u):\n    return c\n", encoding="utf-8")
    (d / "test_play.py").write_text("def test_play():\n    pass\n", encoding="utf-8")
    (d / "README.md").write_text("# play\n\n## Source and License\n\nOwn work.\n", encoding="utf-8")
    mods = load_modules(root)
    spec = importlib.util.spec_from_file_location("gen_modules_tool", REPO / "lab" / "tools" / "gen_modules.py")
    gen = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(gen)
    monkeypatch.setattr(gen_modules, "PARITY_CASES", gen.parity_cases(mods))
    monkeypatch.setattr(gen_modules, "PARITY_OFF", gen.parity_off(mods))
    lab_module = gen_modules.lab_module
    monkeypatch.setattr(gen_modules, "lab_module", lambda mid: object() if mid == "play" else lab_module(mid))
    return mods


def test_parity_cases_new_module_only_form(tmp_path, monkeypatch):
    """A new module with its own parity case and parity.off passes the comparison with the copy without manual work
    (R56); a changed number for an old module still breaks it."""
    from nlglab.cli import parity_cases
    from nlglab.gen import modules as gen_modules

    mods = _with_play_module(tmp_path, monkeypatch, {"name": "play", "settings": {"play.amount": 0.5}},
                             off={"play.amount": 0.0})
    got = parity_cases(_manifest(_frozen_parity_sets()["preview/warm400"]["manifest"]))
    assert got["play"]["uniforms"]["play.amount"] == 0.5 and got["standard"]["uniforms"]["play.amount"] == 0.0
    _check_parity_cases_against_frozen(mods)
    cases = {n: dict(c) for n, c in gen_modules.PARITY_CASES.items()}
    cases["matte"]["settings"] = {"matte.amount": 0.9}  # 1.0 in the copy
    monkeypatch.setattr(gen_modules, "PARITY_CASES", cases)
    with pytest.raises(AssertionError, match="matte"):
        _check_parity_cases_against_frozen(mods)


@pytest.mark.parametrize("case, why", [
    ({"name": "play", "settings": {"play.amount": 2.0}}, "outside"),
    ({"name": "play", "settings": {"play.amount": 0.5}, "input": "lamp", "frame": {"frame_w": 0.8}}, None),
    ({"name": "play", "settings": {"play.amount": 0.5}, "compare": "stats",
      "stats": {"stat": "factor", "base": "standard", "tolerance": 0.02}}, None),
])
def test_new_case_form_checks(tmp_path, monkeypatch, case, why):
    """Shape check of a new case: values outside the range are caught, inputs, frame entries and
    statistics cases from the schema pass; missing own values and old names are caught."""
    from nlglab.cli import parity_cases
    from nlglab.gen import modules as gen_modules

    mods = _with_play_module(tmp_path, monkeypatch, case)
    got = parity_cases(_manifest(_frozen_parity_sets()["preview/warm400"]["manifest"]))
    err = _new_case_errors("play", got["play"], got, mods, gen_modules.PARITY_OFF, set())
    assert (not err) if why is None else any(why in e for e in err), err
    broken = dict(got["play"], uniforms={})
    assert any("missing" in e for e in _new_case_errors("play", broken, got, mods, gen_modules.PARITY_OFF, set()))
    assert any("already exists" in e for e in _new_case_errors("play", got["play"], got, mods, gen_modules.PARITY_OFF,
                                                      {"play"}))
