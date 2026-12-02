"""Snapshot of the plugin parameters at the start of Plan 3 of the modular pipeline (task 1).

Plan 3 moves the baking of the creative blocks into the modules. The parameters of the affected plugins (path, kind,
default, range, unit, level, help text, choices, optional) as well as the registry and the order must not change
in the process. The test compares them with tests/data/plugin_schemas_v1.json.
With NLG_SNAPSHOT_RECORD=1 it rewrites the file instead of comparing.
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
from pathlib import Path

import pytest

from nlglab.plugins import ORDER, REGISTRY
from nlglab.plugins.base import iter_params

SNAPSHOT = Path(__file__).parent / "data" / "plugin_schemas_v1.json"

PLUGIN_IDS = (
    "nlg.op.halation", "nlg.op.adjacency", "nlg.op.grain", "nlg.op.graduated", "nlg.op.light-leak",
    "nlg.op.multi-exposure", "nlg.op.dodge-burn", "nlg.op.second-exposure", "nlg.op.second-exposure-paper",
    "nlg.op.toning", "nlg.op.glow", "nlg.op.diffusion", "nlg.op.veil",
    # Plan 5a, task 7 (R47): the eleven lab plugins that become modules (lab_only); schema frozen before the move
    "nlg.mod.filter", "nlg.op.aging", "nlg.op.cross-process", "nlg.op.silver-retention",
    "nlg.op.silver-retention-print", "nlg.op.sandwich", "nlg.op.stack", "nlg.op.pinhole", "nlg.op.defocus",
    "nlg.op.starburst", "nlg.op.irradiation",
)


def _plain(value):
    """Tuples as lists so that the comparison with the loaded JSON succeeds."""
    if isinstance(value, (list, tuple)):
        return [_plain(v) for v in value]
    if isinstance(value, dict):
        return {k: _plain(v) for k, v in value.items()}
    return value


def _check_registry(got: list[str], expected: list[str]) -> None:
    """All entries of the snapshot present; only plugins of modules (PLUGIN in modules/<id>/lab.py) are new, so that
    a new module with a plugin passes the comparison without manual work (R56)."""
    from nlglab.gen.modules import PLUGIN_CLASSES

    assert set(expected) <= set(got), sorted(set(expected) - set(got))
    assert set(got) - set(expected) <= {cls.id for cls in PLUGIN_CLASSES.values()}, sorted(set(got) - set(expected))


def dump_plugin_schemas() -> dict:
    """Leaf parameters of the plugins from PLUGIN_IDS as well as sorted registry and order."""
    plugins = {}
    for ident in PLUGIN_IDS:
        cls = REGISTRY[ident]
        plugins[ident] = [
            {
                "path": path,
                "kind": p.kind,
                "default": _plain(p.default),
                "range": _plain(p.range),
                "unit": p.unit,
                "level": p.level,
                "doc": p.doc,
                "choices": _plain(p.choices),
                "optional": p.optional,
            }
            for path, p in iter_params(cls.schema)
        ]
    return {"plugins": plugins, "registry": sorted(REGISTRY), "order": list(ORDER)}


def test_plugin_schemas_unchanged():
    current = _plain(json.loads(json.dumps(dump_plugin_schemas())))
    if os.environ.get("NLG_SNAPSHOT_RECORD") == "1":
        SNAPSHOT.parent.mkdir(parents=True, exist_ok=True)
        SNAPSHOT.write_text(json.dumps(current, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
        return
    expected = json.loads(SNAPSHOT.read_text(encoding="utf-8"))
    _check_registry(current["registry"], expected["registry"])
    _check_registry(current["order"], expected["order"])
    assert [i for i in current["order"] if i in expected["order"]] == expected["order"]  # old order stays
    assert sorted(current["plugins"]) == sorted(expected["plugins"])
    problems = []  # collect all deviations per plugin and path instead of aborting at the first one
    for ident, params in expected["plugins"].items():
        got = {p["path"]: p for p in current["plugins"][ident]}
        want = {p["path"]: p for p in params}
        for path in sorted(set(want) - set(got)):
            problems.append(f"{ident} {path}: missing")
        for path in sorted(set(got) - set(want)):
            problems.append(f"{ident} {path}: new")
        for path in sorted(set(want) & set(got)):
            for field in sorted(set(want[path]) | set(got[path])):
                if want[path].get(field) != got[path].get(field):
                    problems.append(f"{ident} {path}.{field}: {want[path].get(field)!r} → {got[path].get(field)!r}")
        if [p["path"] for p in params] != [p["path"] for p in current["plugins"][ident]]:
            problems.append(f"{ident}: parameter order changed")
    assert not problems, "\n".join(problems)


def test_plugin_registry_unchanged():
    """The module plugins (PLUGIN in modules/<id>/lab.py) extend REGISTRY: the same keys as at the start of Plan 3."""
    expected = json.loads(SNAPSHOT.read_text(encoding="utf-8"))["registry"]
    _check_registry(sorted(REGISTRY), expected)


# First import: gen.modules loads all lab.py, plugins/__init__.py needs gen.modules, preview loads both
IMPORT_FIRST = ("nlglab.gen.modules", "nlglab.plugins", "nlglab.plugins.base", "nlglab.preview")


@pytest.mark.parametrize("first", IMPORT_FIRST)
def test_import_order_independent(first):
    """Fresh interpreter per entry point: no import cycle, same registry (import rules of the module lab.py)."""
    lab = Path(__file__).resolve().parents[1]
    code = f"import {first}\nimport json\nfrom nlglab.plugins import REGISTRY\nprint(json.dumps(sorted(REGISTRY)))"
    env = {**os.environ, "PYTHONPATH": str(lab)}
    res = subprocess.run([sys.executable, "-c", code], cwd=lab, env=env, capture_output=True, text=True)
    assert res.returncode == 0, res.stderr
    # equal to the registry of this process (test_plugin_registry_unchanged checks that against the snapshot)
    assert json.loads(res.stdout.strip().splitlines()[-1]) == sorted(REGISTRY)


def test_variants_match_creative_presets():
    """Plan 4a: The variants of the selectable modules are exactly the blocks in the modules block of creative.json (app pack),
    per module via the field module."""
    from nlglab.modules_schema import load_modules

    repo = Path(__file__).resolve().parents[2]
    creative = json.loads((repo / "core/presets/src/main/assets/packs/creative.json").read_text(encoding="utf-8"))
    assert len(creative["modules"]) >= 25  # 25 at the start of Plan 4a; new modules bring their own blocks (R56)
    want: dict[str, list[str]] = {}
    for e in creative["modules"]:
        want.setdefault(e["module"], []).append(e["id"])
    got = {m.id: list(m.variants) for m in load_modules(repo / "modules") if m.selectable}
    assert {k: sorted(v) for k, v in got.items()} == {k: sorted(v) for k, v in want.items()}
