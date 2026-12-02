"""Load and resolve presets (01, §2).

Precedence of a value: plugin default → preset (incl. base presets) → group takeover
→ change. Every group takeover or change makes the preset "adjusted".
"""

from __future__ import annotations

import copy
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import yaml

from .plugins import get_plugin_class
from .plugins.base import validate_values
from .refs import parse_ref, version_matches


@dataclass
class ChainEntry:
    plugin: str  # e.g. "nlg.op.develop@^0"
    group: str
    values: dict

    @property
    def plugin_id(self) -> str:
        return parse_ref(self.plugin)[0]

    @property
    def short(self) -> str:
        return self.plugin_id.split(".", 2)[-1]


@dataclass
class ResolvedPreset:
    id: str
    version: str
    kind: str
    name: str
    data_status: str
    chain: list[ChainEntry]
    defaults: dict
    changes: list[str] = field(default_factory=list)

    @property
    def ref(self) -> str:
        return f"{self.id}@{self.version}"

    @property
    def status(self) -> str:
        return "angepasst" if self.changes else "original"


def _split_key(key: str) -> tuple[str, list[str]]:
    target, _, rest = key.partition(".")
    if not rest:
        raise ValueError(f"Change '{key}': form 'target.parameter' expected, e.g. 'develop.contrast'.")
    return target, rest.split(".")


def _find_entry(chain: list[ChainEntry], target: str, top: str) -> ChainEntry:
    """Target is a plugin short name (develop) or a group (color); unambiguous via the parameter."""
    candidates = [e for e in chain if e.short == target or e.group == target]
    if not candidates:
        raise KeyError(f"No plugin and no group '{target}'. Available: "
                       + ", ".join(sorted({e.short for e in chain} | {e.group for e in chain})))
    hits = [e for e in candidates if top in get_plugin_class(e.plugin).schema]
    if len(hits) != 1:
        raise KeyError(f"Parameter '{top}' in '{target}' is {'unknown' if not hits else 'ambiguous'}.")
    return hits[0]


def set_value(chain: list[ChainEntry], key: str, value: Any) -> ChainEntry:
    target, path = _split_key(key)
    entry = _find_entry(chain, target, path[0])
    node = entry.values
    for part in path[:-1]:
        node = node.setdefault(part, {})
        if not isinstance(node, dict):
            raise KeyError(f"'{key}': '{part}' is not an object.")
    node[path[-1]] = value
    return entry


def _flatten(prefix: str, values: dict):
    for k, v in values.items():
        if isinstance(v, dict):
            yield from _flatten(f"{prefix}{k}.", v)
        else:
            yield f"{prefix}{k}", v


def _check_settings(doc: dict, path: Path) -> None:
    """Factory settings of a film (block `settings`): qualified names of live controls in the catalog, values numbers.
    The lab is the source of the values, so unknown names are an error. The old blocks `lens` and `off` no longer
    exist."""
    for old in ("lens", "off"):
        if old in doc:
            raise ValueError(f"{path}: block '{old}' no longer exists, factory settings are in 'settings' "
                             f"(qualified names, e.g. scene_optics.bloom).")
    settings = doc.get("settings")
    if settings is None:
        return
    if not isinstance(settings, dict):
        raise ValueError(f"{path}: block 'settings' is not a name → value mapping.")
    from .modules_schema import live_settings

    live = set(live_settings())
    for name, value in settings.items():
        if name not in live:
            raise ValueError(f"{path}: unknown factory setting {name} (expected: live control <module>.<control>).")
        if isinstance(value, bool) or not isinstance(value, (int, float)):
            raise ValueError(f"{path}: factory setting {name} is not a number: {value!r}.")


def film_settings(doc: dict) -> dict[str, float]:
    """Factory settings of the film (film.json "defaults") from the block `settings` of its YAML."""
    return {str(k): float(v) for k, v in (doc.get("settings") or {}).items()}


class PresetLibrary:
    """All presets under <root>/presets (and optionally further folders)."""

    def __init__(self, root: Path, extra_dirs: tuple[Path, ...] = ()):
        self.root = Path(root)
        self._docs: dict[str, dict] = {}
        for folder in (self.root / "presets", *map(Path, extra_dirs)):
            for path in sorted(folder.rglob("*.yaml")):
                doc = yaml.safe_load(path.read_text(encoding="utf-8"))
                if isinstance(doc, dict) and "preset" in doc:
                    if doc.get("kind") == "film":  # factory settings exist only for films
                        _check_settings(doc, path)
                    doc["_path"] = path
                    if (other := self._docs.get(doc["preset"])) is not None:
                        raise ValueError(f"Preset {doc['preset']} is defined twice: {other['_path']} and {path}")
                    self._docs[doc["preset"]] = doc

    def ids(self) -> list[str]:
        return sorted(self._docs)

    def find(self, ref: str) -> dict:
        ident, constraint = parse_ref(ref)
        if ident not in self._docs:
            matches = [k for k in self._docs if k.split(".")[-1] == ident]
            if len(matches) != 1:
                raise KeyError(f"Preset '{ref}' not found. Available: {', '.join(self.ids())}")
            ident = matches[0]
        doc = self._docs[ident]
        if not version_matches(str(doc["version"]), constraint):
            raise KeyError(f"Preset {ident} has version {doc['version']}, {constraint} is required.")
        return doc

    def resolve(self, ref: str) -> ResolvedPreset:
        doc = self.find(ref)
        if doc.get("base"):
            base = self.resolve(doc["base"])
            chain = copy.deepcopy(base.chain)
            for target, params in (doc.get("overrides") or {}).items():
                for key, value in _flatten(f"{target}.", params):
                    set_value(chain, key, value)
            defaults = {**base.defaults, **(doc.get("defaults") or {})}
            data_status = doc.get("dataStatus", base.data_status)
        else:
            chain = [
                ChainEntry(e["plugin"], e.get("group", ""), copy.deepcopy(e.get("values") or {}))
                for e in doc.get("chain", [])
            ]
            defaults = dict(doc.get("defaults") or {})
            data_status = doc.get("dataStatus", "unbekannt")
        for e in chain:
            e.values = validate_values(get_plugin_class(e.plugin).schema, e.values, f"{doc['preset']}/{e.short}.")
        return ResolvedPreset(
            id=doc["preset"], version=str(doc["version"]), kind=doc.get("kind", ""),
            name=doc.get("name", ""), data_status=data_status, chain=chain, defaults=defaults,
        )


def apply_overrides(preset: ResolvedPreset, overrides: dict[str, Any]) -> None:
    """Change individual values, e.g. {'develop.contrast': 1.1}. Validates immediately."""
    for key, value in overrides.items():
        entry = set_value(preset.chain, key, value)
        entry.values = validate_values(get_plugin_class(entry.plugin).schema, entry.values, f"{preset.id}/{entry.short}.")
        preset.changes.append(f"{key} = {value}")


def apply_group_from(preset: ResolvedPreset, group: str, source: ResolvedPreset) -> None:
    """Replace all plugins of a group with the group of the same name from another preset."""
    incoming = [copy.deepcopy(e) for e in source.chain if e.group == group]
    positions = [i for i, e in enumerate(preset.chain) if e.group == group]
    if not incoming or not positions:
        raise KeyError(f"Group '{group}' is missing in {preset.id} or {source.id}.")
    if [e.plugin_id for e in incoming] != [preset.chain[i].plugin_id for i in positions]:
        raise ValueError(f"Group '{group}' is not compatible: different plugins in {source.id}.")
    for i, e in zip(positions, incoming):
        if e.short == "grain":  # grain follows the layer structure and the process of the film's own preset (02 §7)
            own = preset.chain[i].values
            for key in ("monochrome", "process"):
                if key in own:
                    e.values[key] = own[key]
                else:
                    e.values.pop(key, None)
        preset.chain[i] = e
    preset.changes.append(f"Group {group} from {source.ref}")
