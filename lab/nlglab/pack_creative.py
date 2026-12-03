"""Creative blocks in the viewfinder (docs/13 §7, docs/12 M2): parameters in the pack, baking on the device.

Since Plan 3, all blocks bake their modules (bake_from_pack in modules/<id>/lab.py, via module_bake.bake_modules):
graduated filter (`graduated`), light leak (`light-leak`), multiple exposure (`multi-exposure`), dodge and burn
(`dodge-burn`), Sabattier (`second-exposure`, `second-exposure-paper`), toning (`toning`) and the light sources (`glow`,
`diffusion`, `veil`). What remains here is the selection of presets for creative.json (export_modules). The baking
helpers of the blocks live in their modules: `toner_spectra` and `toning_components` in modules/toning/lab.py,
`paper_density` in modules/sabattier_paper/lab.py (since Plan 5b, task 5; counterpart to
`engine/src/film/creative.cpp`), the transmission of the graduated filter `tinted_density` in modules/graduated/lab.py,
the development progress p(τ) of Sabattier in `nlglab.effects.sabattier`.

Sandwich (two finished negatives on top of each other) belongs in the development space: the lab re-measures the scan
with a double backing, so every pair would need its own calibration.
"""

from __future__ import annotations


def creative_plugins() -> dict[str, tuple[str, str]]:
    """Short name of the plugin → (module, role of the preset) for the selectable modules with baking (module.yaml
    `selectable`, `bake`, `creative_role`; presets under presets/<role>/…)."""
    from .gen.modules import PLUGIN_MODULE
    from .modules_schema import module_spec

    return {plug: (mod, module_spec(mod).creative_role) for plug, mod in PLUGIN_MODULE.items()
            if module_spec(mod).selectable and module_spec(mod).bake is not None}


def export_modules(lib) -> list[dict]:
    """Presets with exactly one plugin from a selectable module (role = creative_role), with complete values and
    the module (field `module`)."""
    from .pipeline import build

    plugins = creative_plugins()
    out = []
    for ref in lib.ids():
        role = ref.split(".")[1] if ref.count(".") >= 2 else ""
        doc = lib.find(ref)
        chain = doc.get("chain", [])
        if len(chain) != 1:
            continue
        short = chain[0]["plugin"].split("@")[0].split(".")[-1]
        if short not in plugins or plugins[short][1] != role:
            continue
        film = "nlg.film.bwneutral400" if short in ("toning", "second-exposure-paper") else "nlg.film.warm400"
        output = "nlg.paper.baryta-glossy" if film.endswith("bwneutral400") else None
        pipe = build(lib, film, output, None, None, {role: [ref]})
        plugin = next(p for p in pipe.plugins if p.short == short)
        out.append({"id": ref.split(".")[-1], "ref": ref, "name": doc.get("name", ref), "plugin": short,
                    "module": plugins[short][0], "role": role, "values": dict(plugin.values),
                    "dataStatus": doc.get("dataStatus", "")})
    return out
