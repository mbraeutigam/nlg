"""Baking the modules from the pack (Plan 3 of the modular pipeline), counterpart to engine/src/film/module_bake.h/.cpp.

A module with `bake:` in module.yaml bakes its values (`bake.out`) and tables (`bake.writes`) at a bake site of
`pack_bake.bake_from_pack` (exposure, film, output) with `bake_from_pack(ctx, values, out)` from its lab.py. Result in
the manifest: `m["modules"][<id>] = {"selected": True, "values": {<name>: number or list}}`, like
`PreviewTables::modules` in the engine. Hooks read it via `u["manifest"]["modules"]`.

Selection (`resolve_selection`) with the same rules and messages as the engine:
- blocks in recipe order (`adjust.modules`), values from creative.json or, for the ID of a selectable module
  without a variant, its default values (`MODULE_DEFAULTS`); `moduleValues` with the prefix plugin (block values of all
  kinds, R46: dotted paths, text, lists; rules at `resolve_selection`)
- module via plugin, checked against the field `module` of the entry (if it is missing or does not match: error)
- multiple mentions: at film/output the first variant of a module stays, at exposure every entry
- exclusive: of two modules in a group, the one with the later bake site stays, at the same site the later one
"""

from __future__ import annotations

import copy
import math

import numpy as np

SITES = ("exposure", "film", "output")


class BakeContext:
    """What bake_from_pack passes to the modules at the bake sites, plus kind and data
    of the output (kind, oinfo, oarr, pair) and the manifest baked so far (so_far, read only; paper times
    output.times), like BakeContext::so_far in the engine."""

    def __init__(self, **kw):
        self.__dict__.update(kw)

    @property
    def frame_h_mm(self) -> float:
        return self.height_px * self.um_per_px / 1000.0

    def quarter(self) -> tuple[int, int, float]:
        h4, w4 = max(1, self.height_px // 4), max(1, self.width_px // 4)
        return h4, w4, self.um_per_px * self.width_px / w4


def _tables():
    from .gen import modules as reg

    return {"plugin_module": reg.PLUGIN_MODULE, "bake_site": reg.BAKE_SITE, "exclusive": reg.EXCLUSIVE,
            "bake_out": reg.BAKE_OUT, "bake_writes": reg.BAKE_WRITES,
            "bakes": {site: dict(reg.BAKES[site]) for site in SITES},
            "selectable": reg.SELECTABLE, "module_defaults": reg.MODULE_DEFAULTS}


def baked_plugins(tables: dict | None = None) -> set[str]:
    """Short names of the plugins whose module has bake (bake_modules bakes these blocks)."""
    t = tables or _tables()
    return {plug for plug, mod in t["plugin_module"].items() if mod in t["bake_site"]}


class BakeOut:
    """Output of a module while baking: baked values (bake.out) in m["modules"][id]["values"], tables only with names
    from bake.writes. Creates the module's entry as selected."""

    def __init__(self, module_id: str, m: dict, arrays: dict, *, out: dict[str, int] | None = None,
                 writes: tuple[str, ...] | None = None):
        reg = None if out is not None and writes is not None else _tables()
        self.module_id = module_id
        self.out = dict(out if out is not None else reg["bake_out"].get(module_id, {}))
        self.writes = tuple(writes if writes is not None else reg["bake_writes"].get(module_id, ()))
        self._m, self._arrays = m, arrays
        self.entry = m.setdefault("modules", {}).setdefault(module_id, {"selected": True, "values": {}})
        self.entry["selected"] = True

    def set(self, name: str, value) -> None:
        if name not in self.out:
            raise ValueError(f"{self.module_id}.{name}: not a baked value (bake.out)")
        size = self.out[name]
        vals = np.atleast_1d(np.asarray(value, dtype=float))
        if vals.ndim != 1 or len(vals) != size:
            raise ValueError(f"{self.module_id}.{name}: {vals.size} values instead of {size}")
        self.entry["values"][name] = float(vals[0]) if size == 1 else [float(x) for x in vals]

    def clear(self) -> None:
        """Module without data (non-selectable module whose section is missing in film.json): not selected, no entry
        in the modules block; like ModuleBakeOut::clear in the engine."""
        self._m["modules"].pop(self.module_id, None)

    def put_table(self, name: str, arr) -> None:
        if name not in self.writes:
            raise ValueError(f"{self.module_id}.{name}: table not in bake.writes")
        from .modkit import half

        self._arrays[name] = half(arr)

    @property
    def scene_ops(self) -> list:
        """List of the light sources (m["sceneOptics"]), only with writes: [scene_ops]."""
        if "scene_ops" not in self.writes:
            raise ValueError(f"{self.module_id}.scene_ops: not in bake.writes")
        return scene_ops(self._m)


def scene_ops(m: dict) -> list:
    """List of the light sources on the scene light in the manifest (m["sceneOptics"], input of scene_optics); created
    with the first entry. For BakeOut.scene_ops and for bake_exact of the modules starburst and pinhole (lab-only,
    without bake)."""
    return m.setdefault("sceneOptics", [])


def _value_choices() -> dict:
    from .gen import modules as reg

    return reg.VALUE_CHOICES


def _list_schemas() -> dict:
    from .gen import modules as reg

    return reg.LIST_SCHEMAS


def bound_text(x: float) -> str:
    """Bound in messages: at most three decimal places, no trailing zeros (50.0 → 50, -0.5 → -0.5); like
    bound_text in the engine and ModuleValueCheck.boundText. The generator allows only multiples of 0.001."""
    return f"{x:.3f}".rstrip("0").rstrip(".")


def _range_text(rng) -> str:
    return f"{bound_text(rng[0])} to {bound_text(rng[1])}"


def _choices_text(choices) -> str:
    """"both, soft or hard"."""
    return choices[0] if len(choices) == 1 else ", ".join(choices[:-1]) + " or " + choices[-1]


def _check_list_field(item: dict, f: dict, where: str) -> None:
    name = f["name"]
    if name not in item and f["optional"]:
        return  # default of the module
    v = item.get(name)  # if a required field is missing, the check of its kind reports it
    at = f"{where}.{name}"
    if f["kind"] == "number":
        lo, hi = f["range"]
        if not _is_number(v) or not _finite(v) or v < lo or v > hi:
            raise ValueError(f"{at}: number in {_range_text(f['range'])} expected")
    elif f["kind"] == "enum":
        if not isinstance(v, str) or v not in f["choices"]:
            raise ValueError(f"{at}: {_choices_text(f['choices'])} expected")
    else:  # points
        if not isinstance(v, (list, tuple)) or not f["min"] <= len(v) <= f["max"]:
            raise ValueError(f"{at}: {f['min']} to {f['max']} points expected")
        lo, hi = f["range"]
        unit = f" {f['unit']}" if f["unit"] else ""
        for j, p in enumerate(v):
            if not (isinstance(p, (list, tuple)) and len(p) == 2
                    and all(_is_number(c) and _finite(c) and lo <= c <= hi for c in p)):
                raise ValueError(f"{at}[{j}]: point [x, y] in {_range_text(f['range'])}{unit} expected")


def check_list(key: str, value, schema: dict) -> None:
    """List of a block value against its schema (LIST_SCHEMAS, from items in module.yaml; Plan 5b, task 6), like
    check_list in the engine and ModuleValueCheck.checkList: at most schema["max"] elements, each an object, the
    fields in schema order. An optional field may be missing (default of the module), further fields in the element
    are ignored. ValueError with the first message."""
    if len(value) > schema["max"]:
        raise ValueError(f"{key}: at most {schema['max']} {schema['noun_plural']}")
    for i, item in enumerate(value):
        where = f"{key}[{i}]"
        if not isinstance(item, dict):
            raise ValueError(f"{where}: {schema['noun']} must be an object")
        for f in schema["fields"]:
            _check_list_field(item, f, where)


def check_module_content(key: str, value) -> None:
    """Content of a block value whose kind already matches (like check_module_content in the engine): text only from the
    choices of its parameter (VALUE_CHOICES; no text without a parameter), list only with a schema (LIST_SCHEMAS,
    check_list)."""
    if isinstance(value, str):
        if value not in _value_choices().get(key, ()):
            raise ValueError(f"{key}: choice {_echo(value)} not allowed")
    elif isinstance(value, (list, tuple)):
        schema = _list_schemas().get(key)
        if schema is None:
            raise ValueError(f"{key}: list not allowed")
        check_list(key, value, schema)


def check_module_value(key: str, value) -> None:
    """A block value from moduleValues (R46), like parse_adjust/check_module_value in the engine: key
    <plugin>.<path>, value finite number, switch, text or list. check_module_content already checks the content here,
    where the kind matches the parameter (text with choices, list with schema), otherwise after insertion. ValueError
    otherwise."""
    if "." not in key:
        raise ValueError(f"Block value {key}: name without plugin")
    if value is None or isinstance(value, dict):
        raise ValueError(f"Value {key}: type not allowed")
    if _is_number(value) and not _finite(value):
        raise ValueError(f"Value {key}: number expected")
    if not isinstance(value, (bool, int, float, str, list, tuple)):
        raise ValueError(f"Value {key}: type not allowed")
    if ((isinstance(value, str) and key in _value_choices())
            or (isinstance(value, (list, tuple)) and key in _list_schemas())):
        check_module_content(key, value)


def _is_number(v) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool)


def _finite(v) -> bool:
    """Finite number; a huge integer (beyond the range of double) counts as infinite, as in the engine."""
    try:
        return math.isfinite(float(v))
    except OverflowError:
        return False


MAX_ECHO = 40


def _echo(text: str) -> str:
    """Foreign text in messages: at most MAX_ECHO characters, otherwise truncated with "…" (like engine and app)."""
    return text if len(text) <= MAX_ECHO else text[:MAX_ECHO] + "\u2026"


def _set_module_value(vals: dict, key: str, path: str, val) -> None:
    """Insert a block value into the values of the variant (vals is modified; rules at resolve_selection)."""
    *parents, leaf = path.split(".")
    node = vals
    for part in parents:
        node = node.get(part) if isinstance(node, dict) else None
        if not isinstance(node, dict):
            raise ValueError(f"{key}: unknown value")
    if leaf not in node or isinstance(node[leaf], dict):  # missing or does not point to a leaf
        raise ValueError(f"{key}: unknown value")
    cur = node[leaf]
    if isinstance(cur, bool):
        ok, want = isinstance(val, bool) or _is_number(val), "switch"
    elif cur is None:
        ok, want = val is None or _is_number(val), "number"
    elif _is_number(cur):
        ok, want = _is_number(val), "number"
    elif isinstance(cur, str):
        ok, want = isinstance(val, str), "text"
    else:  # list
        ok, want = isinstance(val, (list, tuple)), "list"
    if not ok:
        raise ValueError(f"{key}: type mismatch (expected {want})")
    check_module_content(key, val)
    if isinstance(cur, bool):
        node[leaf] = bool(val)  # switches stay switches, number ≠ 0 = on
    else:
        node[leaf] = copy.deepcopy(list(val) if isinstance(val, tuple) else val)


def resolve_selection(pack, modules, module_values: dict | None = None, *, tables: dict | None = None
                      ) -> list[tuple[str, dict]]:
    """Blocks (short names from creative.json, recipe order) → [(module id, values)] for modules with bake.

    For each entry in modules (order as in the engine): variant in creative.json → its values; otherwise the ID of a
    selectable module → its default values (MODULE_DEFAULTS); otherwise the ID of a non-selectable module → "Module <id>
    is not selectable"; otherwise "Creative block <id> not in pack".

    Block values (R46, same rules and messages as the engine): key <plugin>.<path>, the path runs through the nested
    objects of the variant ("light-leak.attenuation.green") and must point to a leaf, otherwise
    "<key>: unknown value". The type must match: number ↔ number, switch ↔ switch or number (≠ 0 = on), text ↔ text,
    list ↔ list (replaced entirely), null ↔ number or null; otherwise "<key>: type mismatch (expected <type>)".

    tables: own bake tables for tests (plugin_module, bake_site, exclusive, selectable, module_defaults), otherwise the
    generated ones."""
    t = tables or _tables()
    for key, val in (module_values or {}).items():
        check_module_value(key, val)
    found: list[tuple[str, dict]] = []
    for mid in modules:
        try:
            e = pack.module(mid)  # "Creative block … not in pack"
        except ValueError:
            # Own tables without selectable: from the registry, like the engine from module_table()
            selectable = t["selectable"] if "selectable" in t else _tables()["selectable"]
            if mid not in selectable:
                raise
            if not selectable[mid]:
                raise ValueError(f"Module {mid} is not selectable") from None
            # Module ID without a variant: default values of the module, plugin from the bake table
            plugin = next((p for p, m in t["plugin_module"].items() if m == mid), None)
            defaults = t.get("module_defaults", {}).get(mid)
            if plugin is None or mid not in t["bake_site"] or defaults is None:
                raise ValueError(f"Module {mid} has no bake") from None
            e = {"plugin": plugin, "module": mid, "values": defaults}
        vals = copy.deepcopy(e["values"])
        for key, val in (module_values or {}).items():
            plug, _, path = key.partition(".")
            if plug == e["plugin"]:
                _set_module_value(vals, key, path, val)
        # Every block names its module (creative.json "module", spec §5.4: no reading backwards); it must be the
        # module with bake for the plugin
        if not isinstance(e.get("module"), str):
            raise ValueError(f"Block {mid}: field module is missing")
        module = t["plugin_module"].get(e["plugin"])
        if module is None or module not in t["bake_site"] or module != e["module"]:
            raise ValueError(f"Block {mid}: module {e['module']} does not match plugin {e['plugin']}")
        if t["bake_site"][module] != "exposure" and any(f == module for f, _ in found):
            continue  # at film/output only the first variant of a module acts, as in the engine
        found.append((module, vals))
    keep = exclusive_keep([mod for mod, _ in found], tables=t)
    return [entry for entry, k in zip(found, keep) if k]


def resolve_cases(pack, cases: dict) -> dict:
    """Resolve shared cases of the block values (lab/tests/data/module_values_cases.json, "cases"): per case
    {"modules": [[module id, values], …]} or {"error": message}. The engine compares the result (resolved.json) in
    pack_module_values_all_kinds_match_lab with its own resolution."""
    out = {}
    for name, case in cases.items():
        try:
            sel = resolve_selection(pack, case["modules"], case["moduleValues"])
            out[name] = {"modules": [[mod, vals] for mod, vals in sel]}
        except ValueError as e:
            out[name] = {"error": str(e)}
    return out


def write_resolved_cases(pack, cases_path, out_path) -> None:
    """Write resolve_cases for the file cases_path to out_path (JSON), with a copy of the cases next to it
    (cases.json), so that the engine reads both from one folder."""
    import json
    from pathlib import Path

    cases = json.loads(Path(cases_path).read_text(encoding="utf-8"))
    out = Path(out_path)
    out.parent.mkdir(parents=True, exist_ok=True)
    (out.parent / "cases.json").write_text(json.dumps(cases, indent=1, ensure_ascii=False), encoding="utf-8")
    out.write_text(json.dumps(resolve_cases(pack, cases["cases"]), indent=1, ensure_ascii=False), encoding="utf-8")


def exclusive_keep(modules: list[str], *, tables: dict | None = None) -> list[bool]:
    """Exclusion groups (exclusive) for modules in recipe or chain order: per group the module with the later bake site
    stays, at the same site the later one in the list. Returns per entry: stays selected. Used by
    resolve_selection and by the exact path in preview.bake."""
    t = tables or _tables()
    rank = {site: i for i, site in enumerate(SITES)}
    best: dict[str, tuple] = {}
    for i, mod in enumerate(modules):
        group = t["exclusive"].get(mod)
        if group is not None:
            key = (rank[t["bake_site"][mod]], i)
            best[group] = max(best.get(group, key), key)
    return [t["exclusive"].get(mod) is None or best[t["exclusive"][mod]][1] == i for i, mod in enumerate(modules)]


def bake_modules(site: str, ctx: BakeContext, selection: list[tuple[str, dict]], m: dict, arrays: dict, *,
                 tables: dict | None = None) -> None:
    """At the bake site first calls the non-selectable modules with bake in module order (at every bake, with empty
    values; they read ctx.film and call BakeOut.clear when their section is missing), then the selected ones in the
    order of selection. Each gets a BakeOut and is thereby selected in the manifest. Like bake_modules in
    engine/src/film/module_bake.cpp."""
    t = tables or _tables()
    selectable = t["selectable"] if "selectable" in t else _tables()["selectable"]
    for mod, fn in t["bakes"][site].items():
        if selectable.get(mod, True):
            continue
        fn(ctx, {}, BakeOut(mod, m, arrays, out=t["bake_out"].get(mod, {}), writes=t["bake_writes"].get(mod, ())))
    for mod, vals in selection:
        if t["bake_site"][mod] != site:
            continue
        out = BakeOut(mod, m, arrays, out=t["bake_out"].get(mod, {}), writes=t["bake_writes"].get(mod, ()))
        fn = t["bakes"][site].get(mod)
        if fn is not None:
            fn(ctx, vals, out)
