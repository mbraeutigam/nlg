"""Parameter schema and adjustments in the preset pack (docs/01 §2, 12 M5).

The pack carries the complete schema of the plugins (type, unit, range, level, group) and, per film or output,
the preset values. Each parameter says where it takes effect on the device:

- ``live``: uniform value of the film pass, changes without rebaking (push, contrast, grain strength …).
- ``bake``: takes effect when baking on the device (halation radius, adjacency effects per layer, grain size …).
- ``lab``: needs data precomputed in the lab (spectra, curves, grain microstructure); visible in the app,
  but not changeable.

Adjustments when baking (:func:`adjust_film`) act on the film data of the pack before A, D and B are created:
``groups`` takes over a whole group from another film, ``values`` changes individual ``bake`` values. The engine
implements the same rules (engine/src/film/pack.cpp).
"""

from __future__ import annotations

import copy
import json
import math
from pathlib import Path
from typing import Any, Callable

import numpy as np

from .gen.modules import PLUGIN_MODULE
from .modules_schema import ModuleSpec, module_spec, pack_key
from .modules_schema import device as module_device
from .plugins import get_plugin_class
from .plugins.base import Param, iter_params, validate_values
from .presets import PresetLibrary, film_settings

# Format 2: a plugin of a module (module.yaml plugin) refers with "module" to its entry in "modules", which
# carries the parameters (name in the module, path in the plugin). Core plugins still describe their parameters themselves.
SCHEMA_VERSION = 2
LAYERS = ("red", "green", "blue")

# Groups that can be taken over between films: group → objects in film.json, files. "color" is the
# identity of the film (sensitivity, curves, dyes) and is changed by choosing the film itself.
MIXABLE_GROUPS: dict[str, tuple[tuple[str, ...], tuple[str, ...]]] = {
    "halation": (("halation",), ()),
    "sharpness": (("adjacency",), ()),
    "grain": (("grain",), ()),
    "reciprocity": (("reciprocity",), ("recip",)),
}


def _lab_only(short: str) -> bool:
    """Plugin of a lab-only module (module.yaml lab_only, e.g. Irradiation, decision of 2026-11-26): not in the
    schema and preset values of the pack."""
    mod_id = PLUGIN_MODULE.get(short)
    return mod_id is not None and module_spec(mod_id).lab_only


# Effect on the device per parameter of a core plugin ("plugin.path"). live: name of the uniform value; factors (rel)
# apply relative to the preset value. What is missing here is "lab". The plugins of the modules (halation, adjacency effects, grain)
# are described by their module.yaml (art and pack, modules_schema.device).
CORE_DEVICE: dict[str, str] = {
    "develop.pushPull": "live:push",
    "develop.contrast": "live:contrast",
    "scan.brightnessEv": "live:brightnessEv",
    "projection.brightnessEv": "live:brightnessEv",
    "reflection.brightnessEv": "live:brightnessEv",
    "scan.filtration.c": "live:filtrationCc:0",
    "scan.filtration.m": "live:filtrationCc:1",
    "scan.filtration.y": "live:filtrationCc:2",
    "print.printerPoints.red": "live:printerPoints:0",
    "print.printerPoints.green": "live:printerPoints:1",
    "print.printerPoints.blue": "live:printerPoints:2",
    "reciprocity.amount": "bake",
}
# Baked values of the film (adjust.values): parameters with art baked of the module plugins (<plugin>.<pack.path>), then those
# of the core. Selectable modules (creative blocks like graduated) bake their values from adjust.moduleValues, not from
# film.json; they do not belong here.
BAKE_KEYS = tuple(pack_key(spec, name) for spec in (module_spec(m) for m in PLUGIN_MODULE.values())
                  if not spec.selectable
                  for name, p in spec.params.items() if p.pack is not None and p.art == "baked") + tuple(
    k for k, v in CORE_DEVICE.items() if v == "bake")

# Order of the groups in the app (04 §7)
GROUP_ORDER = ("color", "reciprocity", "halation", "sharpness", "grain", "output", "print", "paper", "viewing")


def _param_doc(path: str, p: Param, device: str) -> dict:
    d: dict[str, Any] = {"path": path, "kind": p.kind, "level": p.level, "device": device}
    if p.unit:
        d["unit"] = p.unit
    if p.range:
        d["range"] = [float(p.range[0]), float(p.range[1])]
    if p.choices:
        d["choices"] = list(p.choices)
    if p.doc:
        d["doc"] = p.doc
    return d


def _module_param_doc(spec: ModuleSpec, name: str) -> dict:
    """Parameter of a module in the schema: name in the module, path in the plugin, otherwise like _param_doc (text from help.de)."""
    p = spec.params[name]
    doc = Param(p.kind, unit=p.unit, range=p.range, choices=p.choices, level=p.level, doc=p.help.get("de", ""))
    return {"name": name, **_param_doc(p.pack.path, doc, module_device(spec, name))}


def export_schema(lib: PresetLibrary, refs: list[str]) -> dict:
    """Schema of all plugins that occur in the presets; group from the chain of the preset. A plugin of a module
    refers to its entry in "modules" (all parameters with pack, in YAML order). A selectable module
    (creative block) in the chain of a film or an output is an error: its values would not be baked values
    (BAKE_KEYS) and would be lost when baking."""
    plugins: dict[str, dict] = {}
    modules: dict[str, dict] = {}
    for ref in refs:
        for e in lib.resolve(ref).chain:
            if e.short in plugins or _lab_only(e.short):
                continue
            mod_id = PLUGIN_MODULE.get(e.short)
            if mod_id is not None:
                spec = module_spec(mod_id)
                if spec.selectable:  # BAKE_KEYS: block values come from adjust.moduleValues, never from film.json
                    raise ValueError(f"{ref}: selectable module {mod_id} (plugin {e.short}) in a film chain "
                                     "or an output; creative blocks belong in creative.json")
                params = [_module_param_doc(spec, n) for n, p in spec.params.items() if p.pack is not None]
                modules[mod_id] = {"plugin": e.short, "params": params}
                plugins[e.short] = {"id": e.plugin_id, "group": e.group, "module": mod_id}
                continue
            cls = get_plugin_class(e.plugin)
            params = [_param_doc(path, p, CORE_DEVICE.get(f"{e.short}.{path}", "lab"))
                      for path, p in iter_params(cls.schema)]
            plugins[e.short] = {"id": e.plugin_id, "group": e.group, "params": params}
    groups = [g for g in GROUP_ORDER if any(p["group"] == g for p in plugins.values())]
    groups += sorted({p["group"] for p in plugins.values()} - set(groups))
    # groupFiles: files of the film that change with a group (the objects in film.json are named like the plugins)
    return {"formatVersion": SCHEMA_VERSION, "groups": groups, "mixable": list(MIXABLE_GROUPS),
            "groupFiles": {g: list(files) for g, (_keys, files) in MIXABLE_GROUPS.items()}, "modules": modules,
            "plugins": plugins}


def preset_values(lib: PresetLibrary, ref: str) -> dict[str, Any]:
    """Preset values as a flat list "plugin.path" → value (numbers, switches, choices; spectra and curves as a reference)."""
    out: dict[str, Any] = {}
    for e in lib.resolve(ref).chain:
        if _lab_only(e.short):
            continue
        cls = get_plugin_class(e.plugin)
        full = validate_values(cls.schema, e.values, f"{e.short}.")
        for path, p in iter_params(cls.schema):
            v: Any = full
            for part in path.split("."):
                v = v.get(part) if isinstance(v, dict) else None
            if p.kind == "number" and v is not None:
                v = float(v)
            elif p.kind in ("list",):
                continue
            out[f"{e.short}.{path}"] = v
    return out


def add_schema(lib: PresetLibrary, pack: Path, log=print, target: Path | None = None) -> None:
    """Write schema, preset values, factory settings of the films (film.json "defaults") and the modules of the blocks
    (creative.json `module`) into an existing pack (without recomputing the data). `target`: final
    folder when `pack` is an intermediate folder of the export (for the check whether it becomes the app's pack)."""
    pack = Path(pack)
    index = json.loads((pack / "index.json").read_text(encoding="utf-8"))
    refs, writes = [], []  # everything is computed first, so a failure leaves the pack unchanged
    for f in index["films"]:
        path = pack / "films" / f["id"] / "film.json"
        info = json.loads(path.read_text(encoding="utf-8"))
        info["values"] = preset_values(lib, info["id"])
        defaults = film_settings(lib.find(info["id"]))  # factory settings like export_film, without recomputing
        if defaults:
            info["defaults"] = defaults
        else:
            info.pop("defaults", None)
        writes.append((path, info))
        refs.append(info["id"])
    for o in index["outputs"]:
        path = pack / "outputs" / o["id"] / "output.json"
        info = json.loads(path.read_text(encoding="utf-8"))
        info["values"] = preset_values(lib, info["id"])
        writes.append((path, info))
        refs.append(info["id"])
    schema = export_schema(lib, refs)
    writes.append((pack / "schema.json", schema))
    if (creative := _with_module_field(pack / "creative.json")) is not None:
        writes.append((pack / "creative.json", creative))
    texts = [(path, json.dumps(doc, indent=2, ensure_ascii=False, allow_nan=False)) for path, doc in writes]
    for path, text in texts:
        path.write_text(text, encoding="utf-8", newline="\n")
    n_values = sum(len(p.get("params", [])) for p in schema["plugins"].values())
    n_values += sum(len(m["params"]) for m in schema["modules"].values())
    log(f"Schema: {len(schema['plugins'])} plugins, {n_values} values")
    from .pack_sign import sign_if_key

    sign_if_key(pack, log, target=target)  # sign again after every change


def _with_module_field(path: Path) -> dict | None:
    """Each block in creative.json (`modules`) gets its module (field `module` after `plugin`, from
    creative_plugins), without recomputing the values; as export_modules writes it."""
    from .pack_creative import creative_plugins

    if not path.exists():
        return None
    plugins = creative_plugins()
    creative = json.loads(path.read_text(encoding="utf-8"))
    entries = []
    for e in creative.get("modules", []):
        mod = plugins.get(e["plugin"], (None,))[0]
        if mod is None:
            raise ValueError(f"creative.json: block {e['id']}: no module for plugin {e['plugin']}")
        rest = {k: v for k, v in e.items() if k != "module"}
        entry = {}
        for k, v in rest.items():
            entry[k] = v
            if k == "plugin":
                entry["module"] = mod
        entries.append(entry)
    if "modules" in creative:
        creative["modules"] = entries
    return creative


def _fit_grain_layers(grain: dict, arrays: dict, own_mono: bool) -> None:
    """Taken-over grain keeps the layer structure of the film's own preset (02 §7): black-and-white grain on a color film
    applies to all three dye layers (instead of turning the layers into one silver image), color grain on a
    black-and-white film takes the middle (green) layer."""
    donor_mono = bool(grain["monochrome"])
    if donor_mono == own_mono:
        return
    dmax, layers = list(grain["densityMax"]), list(grain["layers"])
    if donor_mono:
        grain["layers"] = [copy.deepcopy(layers[0]) for _ in range(3)]
        grain["densityMax"] = dmax * 3
        grain["sharedPattern"] = True  # the same grains in all layers, like a silver image
    else:
        grain["layers"] = [layers[1]]
        grain["densityMax"] = [dmax[1]]
        grain.pop("sharedPattern", None)
    grain["monochrome"] = own_mono


def _grain_split(d: float, split, reversal: bool) -> tuple[float, float]:
    """Coarse and fine part of the density d, like Grain.split in modules/grain/lab.py."""
    lo, hi, d0 = split
    e = math.exp(-max(d, 0.0) / d0)
    share = hi + (lo - hi) * ((1.0 - e) if reversal else e)
    coarse = d * share
    return coarse, d - coarse


def _fit_grain_process(grain: dict, own: dict) -> None:
    """Taken-over grain keeps the process of the film's own preset (02 §7). For a donor of the other process
    (negative/reversal) the process-dependent values are derived again: D-max per layer from the own film's D-max
    (allDensityMax) with the split of the own process, the grain masses scaled so that the analytic grain variance at
    D = 1 (Grain.prepare) stays that of the donor. Same process: no change."""
    rev = bool(own.get("reversal", False))
    donor_rev = bool(grain.get("reversal", False))
    if rev == donor_rev:
        return
    split, n, all_dmax = grain["split"], float(grain["n"]), own["allDensityMax"]
    c0, f0 = _grain_split(1.0, split, donor_rev)
    c1, f1 = _grain_split(1.0, split, rev)
    for slot, k in enumerate([1] if grain["monochrome"] else [0, 1, 2]):
        lay = grain["layers"][slot]
        (dc0, df0), (mc, mf) = lay["dmax"], lay["mass"]
        dc, df = _grain_split(float(all_dmax[k]), split, rev)
        v0 = mc * c0 * (1.0 + n * c0 / max(dc0, 1e-6)) + mf * f0 * (1.0 + n * f0 / max(df0, 1e-6))
        v1 = mc * c1 * (1.0 + n * c1 / max(dc, 1e-6)) + mf * f1 * (1.0 + n * f1 / max(df, 1e-6))
        q = v0 / max(v1, 1e-12)
        grain["layers"][slot] = {**lay, "dmax": [dc, df], "mass": [mc * q, mf * q]}
    grain["reversal"] = rev


RECIP_MAX_STOPS = 8.0  # like plugins.reciprocity.MAX_STOPS


def shift_reciprocity(table: np.ndarray, log_e_range, delta: float) -> np.ndarray:
    """Reciprocity table for a film of a different speed: the table is stored over the illuminance,
    but the measured values apply per exposure time. For the faster film the same time lies at a
    lower illuminance: f'(log E) = f(log E − Δ), Δ = log10 H_mid(new) − log10 H_mid(donor).
    Beyond the grid continued linearly (like extrapolate), limited to 0 … 8 stops."""
    t = np.asarray(table, dtype=float)
    n = t.shape[1]
    x = np.linspace(float(log_e_range[0]), float(log_e_range[1]), n)
    step = x[1] - x[0]
    out = np.empty_like(t)
    for i in range(t.shape[0]):
        q = (x - delta - x[0]) / step  # index in the grid of the donor
        j = np.clip(np.floor(q).astype(int), 0, n - 2)
        f = q - j
        out[i] = t[i, j] * (1.0 - f) + t[i, j + 1] * f
    return np.clip(out, 0.0, RECIP_MAX_STOPS)


def adjust_film(finfo: dict, farr: Callable[[str], np.ndarray], groups: dict[str, str] | None,
                values: dict[str, Any] | None, load_film: Callable[[str], tuple[dict, Callable[[str], np.ndarray]]]):
    """Take over groups and change ``bake`` values. Returns (film.json, array reader) of the adjusted film.

    The characteristics of a taken-over grain group (grain masses, D-max, clumps, clouds) come from the other film;
    there is no grain bank anymore (cell grain, docs/11 §3.4). The density range for the axes of B, the layer structure
    and the process stay those of the film's own (for a donor of the other process: _fit_grain_process).
    """
    if not groups and not values:
        return finfo, farr
    info = copy.deepcopy(finfo)
    own = info.setdefault("values", {})
    arrays: dict[str, np.ndarray] = {}
    for group, donor_id in (groups or {}).items():
        if group not in MIXABLE_GROUPS:
            raise ValueError(f"Group '{group}' cannot be applied. Possible: {', '.join(MIXABLE_GROUPS)}")
        donor, darr = load_film(donor_id)
        keys, files = MIXABLE_GROUPS[group]
        for key in keys:
            if key in donor:
                info[key] = copy.deepcopy(donor[key])
            else:
                info.pop(key, None)
        for name in files:
            if name in donor.get("files", {}):
                arrays[name] = darr(name)
        if group == "grain" and "grain" in info and "grain" in finfo:
            info["grain"]["allDensityMax"] = list(finfo["grain"]["allDensityMax"])
            _fit_grain_layers(info["grain"], arrays, bool(finfo["grain"]["monochrome"]))
            _fit_grain_process(info["grain"], finfo["grain"])
        if group == "reciprocity" and "recip" in arrays:
            arrays["recip"] = shift_reciprocity(arrays["recip"], info["reciprocity"]["logERange"],
                                                finfo["log10HMidBox"] - donor["log10HMidBox"])
        dv = donor.get("values", {})
        for plugin in MIXABLE_GROUPS[group][0]:  # objects in film.json are named like the plugins
            for k in [k for k in own if k.startswith(plugin + ".")]:
                del own[k]
            own.update({k: v for k, v in dv.items() if k.startswith(plugin + ".")})
        if group == "grain" and "grain" in info:
            own["grain.monochrome"] = info["grain"]["monochrome"]
            if "grain.process" in finfo.get("values", {}):
                own["grain.process"] = finfo["values"]["grain.process"]
    for key, v in (values or {}).items():
        if key not in BAKE_KEYS:
            raise ValueError(f"'{key}' cannot be changed on the device (only in the lab or live).")
        plugin, _, rest = key.partition(".")
        obj = info.get(plugin)
        if obj is None:
            raise ValueError(f"'{key}': the film has no {plugin}.")
        if key == "grain.sizeFactor":  # grain size: mass ∝ size², clumps and clouds ∝ size (cell grain)
            obj["sizeFactor"] = float(v)
        elif key == "grain.animatePreview":
            obj["animate"] = bool(v)
        elif key.startswith("adjacency.amount."):  # multiplied by the preset scale in the pack
            obj["amount"][LAYERS.index(rest.split(".")[1])] = float(v) * float(own.get("adjacency.scale", 1.0))
        elif "." in rest:  # value per layer
            name, layer = rest.split(".")
            obj[name][LAYERS.index(layer)] = float(v)
        else:
            obj[rest] = float(v)
        own[key] = v

    def read(name: str) -> np.ndarray:
        return arrays[name] if name in arrays else farr(name)

    return info, read
