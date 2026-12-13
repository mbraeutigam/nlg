"""Preset packs (docs/12 §5): baking from the pack gives the same preview tables as preview.bake."""

from __future__ import annotations

import numpy as np
import pytest

from nlglab import LAB_ROOT
from nlglab.pack import export_all
from nlglab.pack_bake import Pack, bake_from_pack, d_series, filter_transmission, illuminant_from_cct
from nlglab.presets import PresetLibrary
from nlglab.preview import PreviewRenderer, bake
from nlglab.sources import chart
from nlglab.spectral import WL, illuminant

from helpers import delta_e

LIB = PresetLibrary(LAB_ROOT)


@pytest.fixture(scope="module")
def pack(tmp_path_factory):
    out = tmp_path_factory.mktemp("packs")
    export_all(LIB, out, ["nlg.film.warm400", "nlg.film.cinemanight400", "nlg.film.bwneutral400",
                          "nlg.film.teal100", "nlg.film.standard"], log=lambda *_: None)
    return Pack(out)


@pytest.mark.parametrize("cct", [3200.0, 5503.0, 6500.0, 9000.0])
def test_illuminant_from_cct_matches_lab(pack, cct):
    assert np.allclose(illuminant_from_cct(cct, pack), illuminant(f"{cct:g}K"), rtol=1e-6, atol=1e-9)


@pytest.mark.parametrize("film,output,output_id,cct", [
    ("warm400", "neutral", "nlg.scan.neutral", 5503.0),
    ("warm400", "baryta-glossy", "nlg.paper.baryta-glossy", 5503.0),
    ("warm400", "print-glossy", "nlg.print.print-glossy", 5503.0),
    ("teal100", "lighttable", "nlg.view.lighttable", 5503.0),
    ("cinemanight400", "cinema", "nlg.print.cinema", 3200.0),
    ("bwneutral400", "neutral", "nlg.scan.neutral", 4300.0),
    ("standard", "farbtreu", "nlg.view.farbtreu", 3200.0),
    ("standard", "farbtreu", "nlg.view.farbtreu", 6500.0),
])
def test_pack_bake_matches_lab_bake(pack, film, output, output_id, cct):
    ref = bake(LIB, film, output_id, illuminant=f"{cct:g}K")
    got = bake_from_pack(pack, film, output, cct)
    for name, arr in ref.arrays.items():
        assert name in got.arrays, name
        assert np.abs(arr.astype(float) - got.arrays[name].astype(float)).max() <= 0.01, name
    scene, _ = chart.scene(illuminant(f"{cct:g}K"))
    a = PreviewRenderer(ref).render(scene, settings={"grain.strength": 0.0})
    b = PreviewRenderer(got).render(scene, settings={"grain.strength": 0.0})
    d = delta_e(a, b)
    assert d.mean() < 0.01 and d.max() < 0.1


@pytest.mark.parametrize("film,output,output_id,filters,aging", [
    ("bwneutral400", "neutral", "nlg.scan.neutral", ["rot"], None),
    ("warm400", "neutral", "nlg.scan.neutral", ["warm112", "grau-nd8"], None),
    ("warm400", "neutral", "nlg.scan.neutral", ["didym"], None),
    ("warm400", "neutral", "nlg.scan.neutral", [], "zimmer10"),
    ("cinemanight400", "cinema", "nlg.print.cinema", ["gruen"], "dachboden20"),
])
def test_pack_bake_creative_matches_lab_bake(pack, film, output, output_id, filters, aging):
    """Lens-attachment filters and aging from the pack like the plugins in the lab."""
    extras = {}
    if filters:
        extras["filter"] = [f"nlg.filter.{f}" for f in filters]
    if aging:
        extras["lab"] = [f"nlg.lab.{aging}"]
    ref = bake(LIB, film, output_id, illuminant="5503K", extras=extras)
    got = bake_from_pack(pack, film, output, 5503.0, filters=filters, aging=aging)
    for name, arr in ref.arrays.items():
        assert np.abs(arr.astype(float) - got.arrays[name].astype(float)).max() <= 0.01, name
    for key in ("shift", "gain", "fog"):
        assert np.allclose(ref.manifest["develop"]["mods"][key], got.manifest["develop"]["mods"][key], atol=1e-9), key
    assert np.allclose(ref.manifest["output"]["amountMax"], got.manifest["output"]["amountMax"], rtol=1e-6)


def test_filter_curve_needs_one_value_per_wavelength():
    with pytest.raises(ValueError, match="transmission needs 81 values"):
        filter_transmission({"kind": "kurve"}, WL)


def test_creative_presets_in_pack(pack):
    ids = {f["id"] for f in pack.creative["filters"]}
    assert {"gelb", "orange", "rot", "dunkelrot", "gruen", "blau", "warm112", "kalt131", "grau-nd8", "didym"} <= ids
    assert not any(i.startswith(("verlauf", "flou", "stern")) for i in ids)
    assert {"zimmer10", "kuehlschrank10", "dachboden20", "handschuhfach3"} <= {a["id"] for a in pack.creative["aging"]}
    # Creative blocks: every entry names its module (field module after plugin, as add_schema adds it)
    from nlglab.gen.modules import PLUGIN_MODULE, SELECTABLE

    for e in pack.creative["modules"]:
        assert e["module"] == PLUGIN_MODULE[e["plugin"]] and SELECTABLE[e["module"]], e["id"]
        assert list(e) == ["id", "ref", "name", "plugin", "module", "role", "values", "dataStatus"], e["id"]


CREATIVE_IDS = {"doppel", "dreifach", "eisenblau", "himmel-nachbelichten", "pinsel", "rand-nachbelichten",
                "sabattier-film", "sabattier-papier", "selen", "sepia", "sepia-teil", "flou-noir1-4", "flou1", "flou1-2",
                "flou1-4", "flou1-8", "verlauf-tabak", "verlauf-umgekehrt", "verlauf2-weich", "verlauf3-hart", "balgen",
                "filmanfang", "rueckwand", "aura135", "patina35"}


def test_creative_roles_cover_presets(pack):
    """Every preset with exactly one plugin from a selectable module ends up in creative.json, with the role from
    creative_role of the module: the same 25 entries as before Plan 3, task 9 (fixed plugin list)."""
    from nlglab.gen.modules import PLUGIN_MODULE
    from nlglab.modules_schema import module_spec

    want = set()
    for ref in LIB.ids():
        chain = LIB.find(ref).get("chain", [])
        if len(chain) != 1:
            continue
        mod = PLUGIN_MODULE.get(chain[0]["plugin"].split("@")[0].split(".")[-1])
        if mod is None or not module_spec(mod).selectable:
            continue
        assert ref.split(".")[1] == module_spec(mod).creative_role, ref  # preset is located under its role
        want.add(ref.split(".")[-1])
    got = {e["id"] for e in pack.creative["modules"]}
    assert got == want == CREATIVE_IDS
    assert {e["id"]: e["role"] for e in pack.creative["modules"]} == {
        e["id"]: module_spec(e["module"]).creative_role for e in pack.creative["modules"]}


@pytest.mark.parametrize("film,output,output_id,aging", [
    ("teal100", "neutral", "nlg.scan.neutral", None),
    ("teal100", "cinema", "nlg.print.cinema", None),
    ("warm400", "lighttable", "nlg.view.lighttable", None),
    ("warm400", "lighttable", "nlg.view.lighttable", "zimmer10"),
])
def test_pack_bake_cross_matches_lab_bake(pack, film, output, output_id, aging):
    """Cross processing from the pack as in the lab: mirrored curves, process activity, crossed calibration."""
    extras = {"lab": ["nlg.lab.cross"] + ([f"nlg.lab.{aging}"] if aging else [])}
    ref = bake(LIB, film, output_id, illuminant="5503K", extras=extras)
    got = bake_from_pack(pack, film, output, 5503.0, aging=aging, cross=True)
    for name, arr in ref.arrays.items():
        assert np.abs(arr.astype(float) - got.arrays[name].astype(float)).max() <= 0.01, name
    for key in ("shift", "gain", "fog"):
        assert np.allclose(ref.manifest["develop"]["mods"][key], got.manifest["develop"]["mods"][key], atol=1e-9), key


def test_cross_rejects_bw_and_wrong_output(pack):
    assert pack.pairs.get("bwneutral400|neutral|cross") is None
    with pytest.raises(ValueError):
        bake_from_pack(pack, "warm400", "neutral", 5503.0, cross=True)


# --- Schema and adjustments (docs/12 M5) -------------------------------------------------------------------


def test_pack_has_schema_and_values(pack):
    import json

    schema = json.loads((pack.root / "schema.json").read_text(encoding="utf-8"))
    assert {"halation", "sharpness", "grain", "reciprocity"} <= set(schema["mixable"])
    params = {f"{k}.{p['path']}": p for k, v in resolve_schema(schema)["plugins"].items() for p in v["params"]}
    assert params["develop.pushPull"]["device"] == "live:push"
    assert params["halation.radiusUm"]["device"] == "bake" and params["halation.radiusUm"]["unit"] == "µm"
    assert params["grain.rmsGranularity"]["device"] == "lab" and params["grain.rmsGranularity"]["level"] == "expert"
    finfo, _ = pack.film("warm400")
    assert finfo["values"]["halation.radiusUm"] == finfo["halation"]["radiusUm"]


def test_film_defaults_from_preset(pack):
    """Factory settings in film.json: block `settings` of the film YAML under qualified names; without a block no
    field."""
    warm, _ = pack.film("warm400")
    assert warm["defaults"] == {"lateral_ca.strength": 12.0, "lateral_ca.center": 0.03, "lateral_ca.type": 1.0,
                                "lateral_ca.profile": 0.5, "scene_optics.bloom": 0.1,
                                "scene_optics.bloom_neutral": 1.0}
    assert pack.film("bwneutral400")[0]["defaults"] == {"halation.strength": 0.0, "scene_optics.bloom": 0.1,
                                                        "scene_optics.bloom_neutral": 1.0}
    assert pack.film("standard")[0]["defaults"] == {"scene_optics.bloom": 0.1, "scene_optics.bloom_neutral": 1.0}
    assert all(k not in pack.film(f)[0] for f in ("warm400", "bwneutral400") for k in ("off", "lens", "settings"))


def test_film_defaults_use_qualified_names():
    """Every key in "defaults" of every film in the app pack is a live control in the catalog."""
    import json
    from pathlib import Path

    from nlglab.modules_schema import live_settings

    live = set(live_settings())
    films = sorted((Path(__file__).resolve().parents[2] / "core/presets/src/main/assets/packs/films").glob("*/film.json"))
    assert films
    for path in films:
        defaults = json.loads(path.read_text(encoding="utf-8")).get("defaults", {})
        assert set(defaults) <= live, (path.parent.name, sorted(set(defaults) - live))


def test_yaml_settings_rejects_unknown_name(tmp_path):
    """Unknown names in the block `settings` of a film YAML are an error on loading, with file and name; the old
    block `lens` as well."""
    folder = tmp_path / "presets" / "film"
    folder.mkdir(parents=True)
    head = "preset: nlg.film.probe\nversion: 0.1.0\nkind: film\nchain: []\n"
    (folder / "probe.yaml").write_text(head + "settings:\n  scene_optics.bloom: 0.1\n", encoding="utf-8")
    assert PresetLibrary(tmp_path).find("probe")["settings"] == {"scene_optics.bloom": 0.1}
    (folder / "probe.yaml").write_text(head + "settings:\n  lateralCa: 12.0\n", encoding="utf-8")
    with pytest.raises(ValueError, match=r"probe\.yaml.*lateralCa"):
        PresetLibrary(tmp_path)
    (folder / "probe.yaml").write_text(head + "settings:\n  scene_optics.bloom: hell\n", encoding="utf-8")
    with pytest.raises(ValueError, match=r"probe\.yaml.*scene_optics\.bloom"):
        PresetLibrary(tmp_path)
    (folder / "probe.yaml").write_text(head + "lens:\n  bloom: 0.1\n", encoding="utf-8")
    with pytest.raises(ValueError, match=r"probe\.yaml.*lens"):
        PresetLibrary(tmp_path)


def test_index_has_families_and_order(pack):
    """index.json: family, speed, variant, bar order and black-and-white as data (docs/21)."""
    import json

    index = json.loads((pack.root / "index.json").read_text(encoding="utf-8"))
    assert index["defaultFilm"] == "standard"
    got = {f["id"]: (f["family"], f["speed"], f["variantOf"], f["order"], f["monochrome"]) for f in index["films"]}
    assert got == {"standard": ("Standard", None, None, 0, False), "warm400": ("Warm", 400, None, 1, False),
                   "teal100": ("Teal", 100, None, 2, False), "cinemanight400": ("Cinema Night", 400, None, 3, False),
                   "bwneutral400": ("B&W Neutral", 400, None, 4, True)}


def test_family_fields_all_films():
    """All films: variants belong to the family of the base film, order by FAMILY_ORDER, within it by ISO."""
    from nlglab.pack import FAMILY_ORDER, film_family_fields

    ids = [i for i in LIB.ids() if i.startswith("nlg.film.")]
    f = film_family_fields(LIB, ids)
    assert sorted(e["order"] for e in f.values()) == list(range(len(ids)))
    assert f["cinemaday200"]["family"] == "Cinema Day" and f["cinemanight800"]["speed"] == 800
    assert f["cinemanight400-halo"] == {"family": "Cinema Night", "speed": None, "variantOf": "cinemanight400",
                                    "order": f["cinemanight800"]["order"] + 3, "monochrome": False}
    assert {e["family"] for e in f.values()} <= set(FAMILY_ORDER)
    assert {k for k, e in f.items() if e["monochrome"]} == {k for k in f if k.startswith(("bwcool", "bwneutral", "bwwarm"))}
    firsts = sorted({e["family"]: e["order"] for e in sorted(f.values(), key=lambda e: -e["order"])}.items(),
                    key=lambda kv: kv[1])
    assert [k for k, _ in firsts] == list(FAMILY_ORDER)


def resolve_schema(schema: dict) -> dict:
    """Python counterpart of PluginSchema.parse (core/presets, Kotlin): per plugin the parameters in schema order;
    if a plugin refers to a module (format 2), they come from modules[module].params."""
    plugins = {}
    for short, p in schema["plugins"].items():
        params = schema["modules"][p["module"]]["params"] if "module" in p else p["params"]
        plugins[short] = {"id": p["id"], "group": p["group"], "params": [
            {"path": q["path"], "kind": q["kind"], "level": q.get("level", "basic"), "device": q.get("device", "lab"),
             "unit": q.get("unit", ""), "range": q.get("range"), "choices": q.get("choices", []),
             "doc": q.get("doc", "")} for q in params]}
    return {"groups": schema["groups"], "mixable": schema.get("mixable", []), "order": list(plugins),
            "plugins": plugins}


def test_schema_v2_resolves_like_v1():
    """Format 2 (modules carry their parameters) resolves to the same as the schema at the start of Plan 3 (format 1):
    plugins, paths, kind, level, effect, unit, range, choices, text and order."""
    import json
    from pathlib import Path

    from nlglab.pack_adjust import SCHEMA_VERSION, export_schema

    repo = Path(__file__).resolve().parents[2]
    app = repo / "core/presets/src/main/assets/packs"
    index = json.loads((app / "index.json").read_text(encoding="utf-8"))
    refs = [json.loads((app / "films" / f["id"] / "film.json").read_text(encoding="utf-8"))["id"] for f in index["films"]]
    refs += [json.loads((app / "outputs" / o["id"] / "output.json").read_text(encoding="utf-8"))["id"]
             for o in index["outputs"]]
    v2 = export_schema(LIB, refs)
    assert v2["formatVersion"] == SCHEMA_VERSION == 2
    v1 = json.loads((repo / "core/presets/src/test/resources/packs/schema_v1.json").read_text(encoding="utf-8"))
    assert v2["groupFiles"] == v1["groupFiles"]
    assert resolve_schema(v2) == resolve_schema(v1)


def test_schema_rejects_selectable_module_in_chain():
    """A selectable module (here dodge-burn) in the chain of a film: export_schema reports an error (BAKE_KEYS)."""
    import copy

    from nlglab.pack_adjust import export_schema
    from nlglab.presets import ChainEntry

    class _Lib:
        def resolve(self, ref):
            r = copy.deepcopy(LIB.resolve(ref))
            r.chain.append(ChainEntry("nlg.op.dodge-burn@^0", "darkroom", {}))
            return r

    export_schema(LIB, ["nlg.film.warm400"])  # without a block: works
    with pytest.raises(ValueError, match="selectable module dodge .plugin dodge-burn."):
        export_schema(_Lib(), ["nlg.film.warm400"])


def test_core_device_has_no_module_plugins():
    """CORE_DEVICE describes only core plugins; module plugins come from module.yaml. Baked values as before (13): the
    selectable modules (graduated filter, light leak, multiple exposure, dodge, Sabattier, toning, light sources) bake from
    adjust.moduleValues and do not belong to it."""
    from nlglab.gen.modules import PLUGIN_MODULE
    from nlglab.modules_schema import module_spec
    from nlglab.pack_adjust import BAKE_KEYS, CORE_DEVICE

    # Plugins of the modules with an engine part; the lab-only modules (lab_only, Plan 5a task 7) have no baked values.
    # New modules with a plugin are added without manual work (R56): today's plugins are a superset of the known list.
    assert {p for p, m in PLUGIN_MODULE.items() if not module_spec(m).lab_only} >= {
        "halation", "adjacency", "grain", "graduated", "light-leak", "multi-exposure", "dodge-burn", "second-exposure",
        "second-exposure-paper", "toning", "glow", "diffusion", "veil"}
    assert [k for k in CORE_DEVICE if k.split(".")[0] in PLUGIN_MODULE] == []
    assert sorted(BAKE_KEYS) == sorted([
        "halation.radiusUm", "halation.strength.red", "halation.strength.green", "halation.strength.blue",
        "adjacency.amount.red", "adjacency.amount.green", "adjacency.amount.blue", "adjacency.radiusUm.red",
        "adjacency.radiusUm.green", "adjacency.radiusUm.blue", "grain.sizeFactor", "grain.animatePreview",
        "reciprocity.amount"])


def test_schema_carries_bake_keys_and_groups(pack):
    """The engine reads baked values and groups from schema.json: the same as the rules in pack_adjust."""
    import json

    from nlglab.pack_adjust import BAKE_KEYS, MIXABLE_GROUPS

    schema = json.loads((pack.root / "schema.json").read_text(encoding="utf-8"))
    assert schema["formatVersion"] == 2
    bake = {f"{k}.{p['path']}" for k, v in resolve_schema(schema)["plugins"].items() for p in v["params"]
            if p["device"] == "bake"}
    assert bake == set(BAKE_KEYS)
    assert set(schema["modules"]) == {"halation", "adjacency", "grain"}
    for mod in schema["modules"].values():  # modules with baked values carry their parameters themselves
        assert all(p["device"] == "bake" for p in mod["params"] if f"{mod['plugin']}.{p['path']}" in BAKE_KEYS)
        assert schema["plugins"][mod["plugin"]].get("params") is None
    assert schema["mixable"] == list(MIXABLE_GROUPS)
    for group, (keys, files) in MIXABLE_GROUPS.items():
        plugins = tuple(k for k, v in schema["plugins"].items() if v["group"] == group)
        assert plugins == keys  # objects in film.json are named like the plugins
        assert schema["groupFiles"][group] == list(files)


@pytest.mark.parametrize("film,groups,values,overrides,groups_from", [
    ("warm400", None, {"halation.radiusUm": 260.0, "halation.strength.red": 0.05}, 
     {"film/halation.radiusUm": 260.0, "film/halation.strength.red": 0.05}, None),
    ("warm400", None, {"adjacency.amount.green": 0.3, "adjacency.radiusUm.blue": 80.0},
     {"film/adjacency.amount.green": 0.3, "film/adjacency.radiusUm.blue": 80.0}, None),
    ("warm400", {"sharpness": "bwneutral400"}, None, None, {"film/sharpness": "nlg.film.bwneutral400"}),
    ("warm400", {"halation": "cinemanight400"}, {"halation.radiusUm": 150.0},
     {"film/halation.radiusUm": 150.0}, {"film/halation": "nlg.film.cinemanight400"}),
    ("bwneutral400", {"reciprocity": "teal100"}, {"reciprocity.amount": 1.5},
     {"film/reciprocity.amount": 1.5}, {"film/reciprocity": "nlg.film.teal100"}),
    ("warm400", {"grain": "teal100"}, None, None, {"film/grain": "nlg.film.teal100"}),  # reversal grain, negative film
    ("teal100", {"grain": "warm400"}, None, None, {"film/grain": "nlg.film.warm400"}),  # negative grain, slide film
])
def test_pack_adjust_matches_lab_bake(pack, film, groups, values, overrides, groups_from):
    """Take over groups and change values: from the pack like the preset resolution in the lab."""
    output, output_id = ("lighttable", "nlg.view.lighttable") if film == "teal100" else ("neutral", "nlg.scan.neutral")
    ref = bake(LIB, film, output_id, illuminant="5503K", overrides=overrides, groups_from=groups_from)
    got = bake_from_pack(pack, film, output, 5503.0, groups=groups, values=values)
    for name, arr in ref.arrays.items():
        assert np.abs(arr.astype(float) - got.arrays[name].astype(float)).max() <= 0.01, name
    for key in ("halation", "adjacency"):  # block modules (since Plan 5b)
        want, have = ref.manifest["modules"].get(key), got.manifest["modules"].get(key)
        assert (want is None) == (have is None), key
        for k, v in (want or {}).get("values", {}).items():
            assert np.allclose(v, have["values"][k], rtol=1e-6), (key, k)
    if "grain" in (groups or {}):  # the film keeps its own process (02 §7); the donor's grain stays
        want, have = ref.manifest["modules"]["grain"]["values"], got.manifest["modules"]["grain"]["values"]
        for k in ("reversal", "monochrome", "shared", "n", "clump_um", "cloud_um", "split", "size_factor"):
            assert np.array_equal(want[k], have[k]), k
        assert np.allclose(want["layer_dmax"], have["layer_dmax"], rtol=1e-9)
        # masses: analytic variance instead of the lab's calibration by simulation (pack_adjust._fit_grain_process)
        assert np.allclose(want["layer_mass"], have["layer_mass"], rtol=0.1)
    if "reciprocity" in ref.manifest:
        for k, v in ref.manifest["reciprocity"].items():
            if isinstance(v, (int, float, list)) and k != "logERange":
                assert np.allclose(v, got.manifest["reciprocity"][k], rtol=1e-6), k
    else:
        assert "reciprocity" not in got.manifest


def test_pack_grain_group_uses_donor_grain(pack):
    """Grain from B&W Neutral 400 onto Warm 400: grain characteristics of the donor, density range of the own film (02 §7)."""
    own = bake_from_pack(pack, "warm400", "neutral", 5503.0)
    mixed = bake_from_pack(pack, "warm400", "neutral", 5503.0, groups={"grain": "bwneutral400"})
    donor = bake_from_pack(pack, "bwneutral400", "neutral", 5503.0)
    # Layer structure of the color film stays: the same black-and-white grain pattern in all three layers (baked values of the
    # module grain: always three layers, black-and-white repeats its single one)
    g_mixed, g_donor, g_own = (t.manifest["modules"]["grain"]["values"] for t in (mixed, donor, own))
    assert g_mixed["monochrome"] == 0.0 and g_mixed["shared"] == 1.0 and g_donor["monochrome"] == 1.0
    for k in ("layer_dmax", "layer_mass"):
        assert g_mixed[k] == g_donor[k] == g_donor[k][:2] * 3, k
    assert np.array_equal(mixed.arrays["b_lut"], own.arrays["b_lut"])  # axes of B as in the own film
    # Colors stay, only the grain is different: without grain the same image, with grain noise like the donor
    from nlglab.preview import PreviewRenderer
    scene = np.full((128, 128, 3), 0.18)
    a, b = PreviewRenderer(own), PreviewRenderer(mixed)
    assert np.allclose(a.render(scene, settings={"grain.strength": 0.0}), b.render(scene, settings={"grain.strength": 0.0}))
    noise_mixed = np.std(b.render(scene, settings={"grain.strength": 1.0}) - b.render(scene, settings={"grain.strength": 0.0}))
    noise_own = np.std(a.render(scene, settings={"grain.strength": 1.0}) - a.render(scene, settings={"grain.strength": 0.0}))
    assert noise_own < noise_mixed < 20 * noise_own
    # conversely: color grain on black-and-white takes the green layer
    bw = bake_from_pack(pack, "bwneutral400", "neutral", 5503.0, groups={"grain": "warm400"})
    g_bw = bw.manifest["modules"]["grain"]["values"]
    assert g_bw["monochrome"] == 1.0
    for k in ("layer_dmax", "layer_mass"):  # one layer (the green one of the color film), three times
        assert g_bw[k] == g_own[k][2:4] * 3, k
    bigger = bake_from_pack(pack, "warm400", "neutral", 5503.0, values={"grain.sizeFactor": 2.0})
    # Grain size acts on the grains (mass, clumps, clouds), not on the geometry of the preview (docs/20)
    assert bigger.manifest["modules"]["grain"]["values"]["size_factor"] == pytest.approx(2.0)
    noise_big = np.std(PreviewRenderer(bigger).render(scene, settings={"grain.strength": 1.0}) - a.render(scene, settings={"grain.strength": 0.0}))
    assert noise_big > 1.3 * noise_own
    assert bigger.manifest["geometry"]["umPerPx"] == pytest.approx(own.manifest["geometry"]["umPerPx"])


def test_pack_adjust_rejects_unknown(pack):
    with pytest.raises(ValueError):
        bake_from_pack(pack, "warm400", "neutral", 5503.0, values={"grain.rmsGranularity": 20.0})
    with pytest.raises(ValueError):
        bake_from_pack(pack, "warm400", "neutral", 5503.0, groups={"color": "bwneutral400"})


def test_lab_grain_group_keeps_layer_structure():
    """The exact preset resolution too does not turn the color film into a silver image when the grain comes from black-and-white."""
    ref = bake(LIB, "warm400", "nlg.scan.neutral", illuminant="5503K",
               groups_from={"film/grain": "nlg.film.bwneutral400"})
    g = ref.manifest["modules"]["grain"]["values"]
    assert g["monochrome"] == 0.0 and len(g["layer_dmax"]) == 6


# --- Creative blocks in the viewfinder (docs/13 §7): graduated filter, light sources, light leak, darkroom -------------------

MODULE_CASES = [  # film, output (pack), output (lab), module, role
    ("warm400", "neutral", "nlg.scan.neutral", "verlauf2-weich", "filter"),
    ("warm400", "neutral", "nlg.scan.neutral", "verlauf-tabak", "filter"),
    ("warm400", "neutral", "nlg.scan.neutral", "verlauf-umgekehrt", "filter"),
    ("warm400", "neutral", "nlg.scan.neutral", "aura135", "lens"),
    ("warm400", "neutral", "nlg.scan.neutral", "flou1-4", "filter"),
    ("cinemanight400", "cinema", "nlg.print.cinema", "patina35", "lens"),
    ("warm400", "neutral", "nlg.scan.neutral", "rueckwand", "lab"),
    ("cinemanight400", "cinema", "nlg.print.cinema", "rueckwand", "lab"),
    ("teal100", "lighttable", "nlg.view.lighttable", "filmanfang", "lab"),
    ("warm400", "neutral", "nlg.scan.neutral", "balgen", "lab"),
    ("warm400", "neutral", "nlg.scan.neutral", "rand-nachbelichten", "darkroom"),
    ("bwneutral400", "baryta-glossy", "nlg.paper.baryta-glossy", "himmel-nachbelichten", "darkroom"),
    ("bwneutral400", "baryta-glossy", "nlg.paper.baryta-glossy", "selen", "darkroom"),
    ("bwneutral400", "baryta-glossy", "nlg.paper.baryta-glossy", "sepia-teil", "darkroom"),
    ("bwneutral400", "baryta-glossy", "nlg.paper.baryta-glossy", "eisenblau", "darkroom"),
    ("warm400", "neutral", "nlg.scan.neutral", "sabattier-film", "darkroom"),
    ("bwneutral400", "baryta-glossy", "nlg.paper.baryta-glossy", "sabattier-papier", "darkroom"),
    ("warm400", "neutral", "nlg.scan.neutral", "doppel", "capture"),
]


def _manifest_close(a, b, path=""):
    if isinstance(a, dict):
        for k in a:
            if k in ("note", "mix") or (isinstance(a[k], str) and k != "stage"):
                continue
            assert k in b, path + k
            _manifest_close(a[k], b[k], path + k + ".")
    elif isinstance(a, list):
        assert len(a) == len(b), path
        for x, y in zip(a, b):
            _manifest_close(x, y, path)
    elif isinstance(a, (int, float)) and not isinstance(a, bool):
        assert abs(a - b) <= 1e-6 * max(1.0, abs(a)), (path, a, b)
    else:
        assert a == b, (path, a, b)


# Baked values of the grain that the pack deliberately sets like the app (GRAIN_APP_GAIN, layerShare) and the lab differently
GRAIN_APP_VALUES = ("strength", "layer_share")


def _without_grain_app_values(modules: dict) -> dict:
    """modules block without the app values of the grain (GRAIN_APP_VALUES); all other grain values stay in the comparison."""
    if "grain" not in modules:
        return modules
    grain = dict(modules["grain"])
    grain["values"] = {k: v for k, v in grain.get("values", {}).items() if k not in GRAIN_APP_VALUES}
    return dict(modules, grain=grain)


@pytest.mark.parametrize("film,output,output_id,module,role", MODULE_CASES)
def test_pack_bake_modules_match_lab_bake(pack, film, output, output_id, module, role):
    ref = bake(LIB, film, output_id, illuminant="5503K", extras={role: [f"nlg.{role}.{module}"]})
    got = bake_from_pack(pack, film, output, 5503.0, modules=[module])
    for name, arr in ref.arrays.items():
        assert name in got.arrays, name
        diff = np.abs(arr.astype(float) - got.arrays[name].astype(float))
        assert diff.max() <= 0.01 * max(1.0, float(np.abs(arr.astype(float)).max())), (name, diff.max())
    for key in ("modules", "sceneOptics"):
        assert (key in ref.manifest) == (key in got.manifest), key
        if key in ref.manifest:
            want, have = ref.manifest[key], got.manifest[key]
            if key == "modules":  # grain: strength (GRAIN_APP_GAIN) and layer_share in the pack as in the app, deliberately different
                # from the lab; the test still compares layers, n, clump_um etc.
                want, have = (_without_grain_app_values(d) for d in (want, have))
            _manifest_close(want, have, key + ".")
    scene, _ = chart.scene(illuminant("5503K"))
    kw = {}
    if module in ("doppel",):
        kw["exposures"] = [scene[::-1].copy()]
    a = PreviewRenderer(ref).render(scene, **kw, settings={"grain.strength": 0.0})
    b = PreviewRenderer(got).render(scene, **kw, settings={"grain.strength": 0.0})
    d = delta_e(a, b)
    assert d.mean() < 0.05 and d.max() < 0.5, (d.mean(), d.max())


def test_light_leak_rng_is_portable():
    from nlglab.masks import Rng

    r = Rng(1)
    assert r.next() == 0x910A2DEC89025CC1  # SplitMix64, seed 1
    a = [Rng(7).uniform() for _ in range(2)]
    assert a[0] == a[1] and 0.0 <= a[0] < 1.0


def test_export_output_via_cross_film(tmp_path):
    """A slide offers the negative scan only crossed: the output is then prepared with cross processing."""
    export_all(LIB, tmp_path, ["nlg.film.blue100"], log=lambda *_: None)
    assert (tmp_path / "outputs" / "neutral" / "output.json").exists()


def test_yaml_settings_checked_only_for_films(tmp_path):
    """The check of the factory settings applies only to films (kind: film); other kinds may carry their own blocks
    `settings`, `lens` or `off`."""
    folder = tmp_path / "presets" / "lens"
    folder.mkdir(parents=True)
    (folder / "probe.yaml").write_text("preset: nlg.lens.probe\nversion: 0.1.0\nkind: lens\nchain: []\n"
                                       "settings:\n  irgendwas: 3\nlens: {}\n", encoding="utf-8")
    assert PresetLibrary(tmp_path).find("probe")["settings"] == {"irgendwas": 3}
