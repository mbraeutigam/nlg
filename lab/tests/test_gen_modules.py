"""Tests for the module format and generator core (reading and checking)."""

import math
import re
import shutil
import subprocess
import sys
from pathlib import Path

import pytest
import yaml

import importlib.util

from nlglab.modules_schema import (CORE_TEXTURES, MODULE_TEXTURE_SLOTS, SHARED_PREPASS_CLASSES, TEXTURE_BUDGET,
                                   ModuleError, load_modules)

GEN = Path(__file__).resolve().parents[1] / "tools" / "gen_modules.py"


def make(root: Path, name: str, glsl: bool = True, **over) -> Path:
    d = {
        "id": name, "version": 1, "stage": "exposure", "hooks": {"exposure.logh": 10},
        "params": {"strength": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1], "unit": "",
                                 "level": "basic", "label": {"de": "Stärke", "en": "Strength"},
                                 "help": {"de": "Hilfe", "en": "Help"}}},
        "viewfinder": "same", "textures": [], "reads": [], "selectable": False,
    }
    d.update(over)
    if d.get("selectable") and "variants" not in d:  # required for selectable (Plan 4a); empty is enough for toy modules
        d["variants"] = []
    # Toy modules have their own card by default (the default standard requires texts, Plan 4b); ui=None omits
    # the field
    d.setdefault("ui", "none" if d["stage"] == "core" else "own")
    if d["ui"] is None:
        del d["ui"]
    # Required except for the core (Plan 5a, task 6): an entry in parity and the required files; parity=None omits the
    # field, required=False the files
    required = d.pop("required", True)
    # Prepass (Plan 5b, task 2): scope global if not given; scope=None omits the field. The class
    # is in prepass/<id>.h unless it is shared (SHARED_PREPASS_CLASSES); prepass_h=False omits the file
    prepass_h = d.pop("prepass_h", True)
    if isinstance(d.get("prepass"), str):
        d.setdefault("scope", "global")
    if d.get("scope", ...) is None:
        del d["scope"]
    if d["stage"] != "core":
        d.setdefault("parity", {"tests": [PLAY_TEST]})
    if d.get("parity", ...) is None:
        del d["parity"]
    m = root / name
    m.mkdir(parents=True)
    (m / "module.yaml").write_text(yaml.safe_dump(d), encoding="utf-8")
    if glsl:
        (m / "stage.glsl").write_text("// x\n", encoding="utf-8")
    if prepass_h and isinstance(d.get("prepass"), str) and d["prepass"] not in SHARED_PREPASS_CLASSES:
        _prepass_header(m, name, d["prepass"])
    if required and d["stage"] != "core":
        write_required(m, name, d.get("hooks") or {})
    return m


def _prepass_header(m: Path, name: str, cls: str) -> None:
    """prepass/<id>.h with the class of the prepass (required since Plan 5b, task 2)."""
    (m / "prepass").mkdir(exist_ok=True)
    (m / "prepass" / f"{name}.h").write_text(f"class {cls} : public Prepass {{}};\n", encoding="utf-8")


# Device test that the toy modules name in parity.tests (must be a TEST(...) in engine/tests/*.cpp)
PLAY_TEST = "film_shader_matches_lab_preview"


def write_required(m: Path, name: str, hooks: dict) -> None:
    """Required files of a toy module: lab.py (one function per hook that passes the value through), test_<id>.py and
    README.md with the section "## Source and License". Existing files stay."""
    if not (m / "lab.py").exists():
        fns = "".join(f"def {h.replace('.', '_')}(v, ctx, u):\n    return v\n\n\n" for h in hooks)
        (m / "lab.py").write_text(fns.rstrip("\n") + "\n" if fns else "", encoding="utf-8")
    if not (m / f"test_{name}.py").exists():
        (m / f"test_{name}.py").write_text("", encoding="utf-8")
    if not (m / "README.md").exists():
        (m / "README.md").write_text(f"# {name}\n\n## Source and License\n\nToy module.\n", encoding="utf-8")


def test_valid_module_loads(tmp_path):
    make(tmp_path, "vignette", hooks={"exposure.light": 20}, uniforms=2, selectable=True, plugin="vignette",
         creative_role="lens", bake={"site": "exposure", "out": {"n": 1}, "writes": [], "engine": False},
         textures=[{"name": "tab", "source": "baked"}], reads=["scene.xyz"],
         params={"amount": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1], "unit": "EV",
                            "level": "expert", "label": {"de": "Stärke"}, "help": {"de": "h"},
                            "legacy": {"name": "vignette", "c_field": "vig", "p_field": "vg", "inverted": True}}})
    (m,) = load_modules(tmp_path)
    assert (m.id, m.version, m.stage, m.hooks) == ("vignette", 1, "exposure", {"exposure.light": 20})
    assert m.viewfinder == "same" and m.prepass is None and m.selectable and m.uniforms == 2
    assert m.reads == ["scene.xyz"] and [t.name for t in m.textures] == ["tab"]
    p = m.params["amount"]
    assert (p.kind, p.art, p.default, p.range, p.unit, p.level) == ("number", "live", 0.5, (0.0, 1.0), "EV", "expert")
    assert p.label == {"de": "Stärke"} and p.legacy.inverted and p.legacy.c_field == "vig"
    assert m.path == tmp_path / "vignette"


def test_sorted_by_hook_then_order(tmp_path):
    make(tmp_path, "b", hooks={"exposure.logh": 5})
    make(tmp_path, "c", hooks={"exposure.light": 30})
    make(tmp_path, "a", hooks={"exposure.light": 10})
    assert [m.id for m in load_modules(tmp_path)] == ["a", "c", "b"]


def test_unknown_hook_is_rejected(tmp_path):
    make(tmp_path, "halo", hooks={"exposure.foo": 1})
    with pytest.raises(ModuleError) as e:
        load_modules(tmp_path)
    assert "exposure.foo" in str(e.value) and "halo" in str(e.value)


def test_id_must_equal_folder_name(tmp_path):
    make(tmp_path, "b", id="a")
    with pytest.raises(ModuleError, match="folder name"):
        load_modules(tmp_path)


def test_duplicate_order_in_hook_is_rejected(tmp_path):
    make(tmp_path, "a")
    make(tmp_path, "b")
    with pytest.raises(ModuleError, match="order 10"):
        load_modules(tmp_path)


def test_missing_stage_glsl_is_rejected(tmp_path):
    make(tmp_path, "a", glsl=False)
    with pytest.raises(ModuleError, match="stage.glsl"):
        load_modules(tmp_path)


def test_prepass_only_without_glsl_is_accepted(tmp_path):
    make(tmp_path, "a", glsl=False, hooks={}, prepass="Blur")
    assert load_modules(tmp_path)[0].prepass == "Blur"


def test_prepass_must_be_class_name(tmp_path):
    # prepass names the C++ class of the prepass (e.g. Halation), not a folder
    make(tmp_path, "a", glsl=False, hooks={}, prepass="prepass/")
    with pytest.raises(ModuleError, match="prepass"):
        load_modules(tmp_path)


def test_param_default_outside_range_is_rejected(tmp_path):
    make(tmp_path, "a", params={"x": {"kind": "number", "default": 2.0, "range": [0, 1]}})
    with pytest.raises(ModuleError, match="params.x.default"):
        load_modules(tmp_path)


def test_reads_from_later_hook_is_rejected(tmp_path):
    make(tmp_path, "a", hooks={"exposure.light": 1}, reads=["exposure.logh"])
    with pytest.raises(ModuleError, match="exposure.logh"):
        load_modules(tmp_path)


def test_reads_from_earlier_hook_is_accepted(tmp_path):
    make(tmp_path, "a", hooks={"exposure.logh": 1}, reads=["exposure.light"])
    assert load_modules(tmp_path)[0].reads == ["exposure.light"]


def test_texture_budget_over_19_is_rejected(tmp_path):
    n = TEXTURE_BUDGET - CORE_TEXTURES
    make(tmp_path, "ok", textures=[{"name": f"t{i}", "source": "baked"} for i in range(n)])
    assert load_modules(tmp_path)
    make(tmp_path, "more", hooks={"exposure.light": 1}, textures=[{"name": "extra", "source": "baked"}])
    with pytest.raises(ModuleError, match="texture budget"):
        load_modules(tmp_path)


def test_cli_reports_error_with_exit_code(tmp_path):
    make(tmp_path, "halo", hooks={"exposure.foo": 1})
    r = subprocess.run([sys.executable, str(GEN), "--modules-dir", str(tmp_path), "--out-root", str(tmp_path / "out")],
                       capture_output=True, text=True)
    assert r.returncode != 0 and "exposure.foo" in r.stderr and "Errors in the modules" in r.stderr


def test_cli_ok(tmp_path):
    make(tmp_path, "a", glsl=False, stage="core", hooks={}, params={"x": {"kind": "number", "default": 0.5, "range": [0, 1], "legacy": {
        "name": "x", "c_field": "x", "p_field": "x"}}})
    r = subprocess.run([sys.executable, str(GEN), "--modules-dir", str(tmp_path), "--out-root", str(tmp_path / "out")],
                       capture_output=True, text=True)
    assert r.returncode == 0


# --- Hardening of load_modules --------------------------------------------------------------------------------------

def test_missing_modules_dir_is_rejected(tmp_path):
    with pytest.raises(ModuleError, match="module directory"):
        load_modules(tmp_path / "gibt_es_nicht")


def test_unknown_top_level_key_is_rejected(tmp_path):
    make(tmp_path, "a", hook={"x": 1})
    with pytest.raises(ModuleError, match="hook"):
        load_modules(tmp_path)


def test_unknown_param_key_is_rejected(tmp_path):
    make(tmp_path, "a", params={"x": {"kind": "number", "default": 0.5, "rang": [0, 1]}})
    with pytest.raises(ModuleError, match="params.x.rang"):
        load_modules(tmp_path)


def test_unknown_legacy_key_is_rejected(tmp_path):
    lg = {"name": "n", "c_field": "c", "p_field": "p", "invert": True}
    make(tmp_path, "a", params={"x": {"kind": "number", "default": 0.5, "legacy": lg}})
    with pytest.raises(ModuleError, match="params.x.legacy.invert"):
        load_modules(tmp_path)


def test_unknown_texture_key_is_rejected(tmp_path):
    make(tmp_path, "a", textures=[{"name": "t", "source": "baked", "size": 4}])
    with pytest.raises(ModuleError, match=r"textures\[0\].size"):
        load_modules(tmp_path)


def _legacy_param(name, c):
    return {"kind": "number", "default": 0.0, "range": [-1, 1], "legacy": {"name": name, "c_field": c, "p_field": c}}


@pytest.mark.parametrize("second, what", [
    (("n2", "c1"), "c_field"), (("n1", "c2"), "name"),
])
def test_duplicate_legacy_values_are_rejected(tmp_path, second, what):
    make(tmp_path, "a", params={"x": _legacy_param("n1", "c1")})
    make(tmp_path, "b", hooks={"exposure.light": 1}, params={"y": _legacy_param(*second)})
    with pytest.raises(ModuleError, match=f"legacy.{what}"):
        load_modules(tmp_path)


def test_unreadable_module_yaml_is_rejected(tmp_path):
    m = make(tmp_path, "a")
    (m / "module.yaml").write_bytes(b"id: \xff\xfe\n")
    with pytest.raises(ModuleError, match="not readable"):
        load_modules(tmp_path)


def test_core_stage_without_hooks_is_accepted(tmp_path):
    make(tmp_path, "core", glsl=False, stage="core", hooks={})
    assert load_modules(tmp_path)[0].stage == "core"


# --- Control table --------------------------------------------------------------------------------------------------

REPO = Path(__file__).resolve().parents[2]
FIELDS_H = REPO / "engine" / "src" / "film" / "film_settings_fields.h"


def _gen():
    spec = importlib.util.spec_from_file_location("gen_modules", GEN)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def test_settings_fields_match_checked_in():
    gen = _gen()
    mods = load_modules(REPO / "modules")
    assert gen.write_settings_fields(mods) == FIELDS_H.read_text(encoding="utf-8")


def test_settings_fields_header_and_count():
    text = FIELDS_H.read_text(encoding="utf-8")
    assert text.startswith("// Generated by lab/tools/gen_modules.py from modules/ \u2013 do not edit by hand\n")
    # 56 controls at the start; every new module brings its live controls
    assert text.count("\n    X(") == _live_count() >= 56


def test_legacy_index_rejected(tmp_path):
    """legacy.index is dropped with Plan 4: the order of the table comes from the modules."""
    p = _legacy_param("n1", "c1")
    p["legacy"]["index"] = 0
    make(tmp_path, "a", params={"x": p})
    with pytest.raises(ModuleError, match=r"params\.x\.legacy\.index.*dropped with Plan 4"):
        load_modules(tmp_path)


def test_check_detects_stale_output(tmp_path):
    mods = tmp_path / "modules"
    shutil.copytree(REPO / "modules", mods)
    yml = mods / "fringe" / "module.yaml"  # fringe.hue (default 285)
    txt = yml.read_text(encoding="utf-8")
    assert "default: 285.0" in txt
    yml.write_text(txt.replace("default: 285.0", "default: 286.0", 1), encoding="utf-8")
    cmd = [sys.executable, str(GEN), "--modules-dir", str(mods), "--out-root", str(REPO), "--check"]
    r = subprocess.run(cmd, capture_output=True, text=True)
    assert r.returncode == 1 and "film_settings_fields.h" in r.stderr
    # --check writes nothing
    assert "286.0f" not in FIELDS_H.read_text(encoding="utf-8")


def test_check_ok_on_current_state():
    r = subprocess.run([sys.executable, str(GEN), "--check"], capture_output=True, text=True, cwd="/")
    assert r.returncode == 0, r.stderr


# --- Module uniforms, dispatchers and registry ----------------------------------------------------------------------

def _play_fn(name: str, hook: str, suffix: str = "") -> str:
    """GLSL function of a toy module for hook (signature from HOOK_SIGNATURES)."""
    from nlglab.modules_schema import HOOK_SIGNATURES

    sig = HOOK_SIGNATURES[hook]
    params = ", ".join(f"{t} {n}" for t, n in sig.args)
    if sig.kind == "source":
        return f"vec3 {name}_{hook.replace('.', '_')}{suffix}({params}) {{ return vec3(0.5); }}\n"
    return f"{sig.type} {name}_{hook.replace('.', '_')}{suffix}({sig.type} v, {params}) {{ return v; }}\n"


def _play_module(root: Path, name: str, hooks: dict[str, int], uniforms: int) -> None:
    """Toy module with stage.glsl (one function per hook) and engine.cpp."""
    m = make(root, name, hooks=hooks, uniforms=uniforms, glsl=False)
    body = "".join(_play_fn(name, h) for h in hooks)
    (m / "stage.glsl").write_text(f"// Toy module {name}\n{body}", encoding="utf-8")
    (m / "engine.cpp").write_text("// leer\n", encoding="utf-8")


def _play_modules(root: Path):
    # beta comes before alpha in the hook exposure.light (order 10 < 20); alpha additionally attaches to exposure.logh.
    _play_module(root, "alpha", {"exposure.light": 20, "exposure.logh": 5}, uniforms=2)
    _play_module(root, "beta", {"exposure.light": 10}, uniforms=3)
    return load_modules(root)


def _hook_body(text: str, fn: str) -> str:
    start = text.index(fn)
    return text[start:text.index("\n}\n", start)]


def test_hooks_call_modules_in_order(tmp_path):
    text = _gen().write_module_hooks_glsl(_play_modules(tmp_path))
    light = _hook_body(text, "vec3 hook_exposure_light(vec3 v, vec2 p, vec2 px) {")
    calls = [ln.strip() for ln in light.splitlines() if "if (" in ln]
    assert calls == [
        "if (NLG_ON_beta && f.mod_beta[0].x > 0.5) v = beta_exposure_light(v, p, px);",
        "if (NLG_ON_alpha && f.mod_alpha[0].x > 0.5) v = alpha_exposure_light(v, p, px);",
    ]
    logh = _hook_body(text, "vec3 hook_exposure_logh(vec3 v, vec2 px) {")
    assert [ln.strip() for ln in logh.splitlines() if "if (" in ln] == [
        "if (NLG_ON_alpha && f.mod_alpha[0].x > 0.5) v = alpha_exposure_logh(v, px);",
    ]
    # Module functions verbatim, with a source line, before the dispatchers
    assert "// Source: modules/alpha/stage.glsl\n// Toy module alpha\nvec3 alpha_exposure_light(" in text
    assert "// Source: modules/beta/stage.glsl\n// Toy module beta\n" in text
    assert text.index("beta_exposure_light(vec3 v") < text.index("vec3 hook_exposure_light(")


def test_uniform_offsets_are_contiguous(tmp_path):
    gen = _gen()
    mods = _play_modules(tmp_path)
    glsl = gen.write_module_uniforms_glsl(mods)
    assert glsl.index("vec4 mod_beta[3];") < glsl.index("vec4 mod_alpha[2];")
    assert "mod_reserved" not in glsl
    h = gen.write_module_uniforms_h(mods)
    assert "static_assert(sizeof(ModuleUbo) == 16 * 5" in h
    assert "static_assert(offsetof(ModuleUbo, beta) == 16 * 0" in h
    assert "static_assert(offsetof(ModuleUbo, alpha) == 16 * 3" in h
    assert h.index("float beta[3][4];") < h.index("float alpha[2][4];")
    reg = gen.write_module_registry_cpp(mods)
    assert reg.index('{"beta", 0, 3, &pack_beta, false, nullptr}') < reg.index('{"alpha", 3, 2, &pack_alpha, false, nullptr}')
    assert "void pack_beta(const FilmSettings&, const ModuleFrame&, float (*)[4]);" in reg


def test_empty_registry_has_placeholder(tmp_path):
    gen = _gen()
    make(tmp_path, "core", glsl=False, stage="core", hooks={})
    mods = load_modules(tmp_path)
    assert "vec4 mod_reserved;" in gen.write_module_uniforms_glsl(mods)
    h = gen.write_module_uniforms_h(mods)
    assert "float reserved[4];" in h and "static_assert(sizeof(ModuleUbo) == 16 * 1" in h
    hooks = gen.write_module_hooks_glsl(mods)
    assert "vec3 hook_exposure_light(vec3 v, vec2 p, vec2 px) {\n    return v;\n}" in hooks
    assert "vec3 hook_exposure_logh(vec3 v, vec2 px) {\n    return v;\n}" in hooks
    assert "*count = 0;" in gen.write_module_registry_cpp(mods)


def test_hook_module_without_uniforms_is_rejected(tmp_path):
    _play_module(tmp_path, "alpha", {"exposure.light": 20}, uniforms=0)
    with pytest.raises(ModuleError, match="uniforms"):
        _gen().write_module_hooks_glsl(load_modules(tmp_path))


def test_missing_hook_function_is_rejected(tmp_path):
    _play_module(tmp_path, "alpha", {"exposure.light": 20}, uniforms=1)
    (tmp_path / "alpha" / "stage.glsl").write_text("// nothing\n", encoding="utf-8")
    with pytest.raises(ModuleError, match="alpha_exposure_light"):
        _gen().write_module_hooks_glsl(load_modules(tmp_path))


def test_missing_engine_cpp_is_rejected(tmp_path):
    _play_module(tmp_path, "alpha", {"exposure.light": 20}, uniforms=1)
    (tmp_path / "alpha" / "engine.cpp").unlink()
    with pytest.raises(ModuleError, match="engine.cpp"):
        _gen().write_module_hooks_glsl(load_modules(tmp_path))


def test_render_all_covers_module_outputs():
    outs = {str(p) for p in _gen().render_all(load_modules(REPO / "modules"))}
    assert outs == {"engine/src/film/film_settings_fields.h", "engine/include/nlg/gen/film_settings_fields.inc",
                    "engine/src/film/gen/film_settings_params.inc", "engine/src/film/gen/module_uniforms.h",
                    "engine/src/film/gen/module_registry.cpp", "engine/shaders/gen/module_uniforms.glsl",
                    "engine/shaders/gen/module_hooks.glsl", "engine/shaders/gen/module_decls.glsl",
                    "lab/nlglab/gen/modules.py", "engine/src/film/gen/module_ids.h",
                    "core/presets/src/main/kotlin/app/nlg/core/presets/gen/ModuleCatalog.kt",
                    "core/engine/src/main/kotlin/app/nlg/core/engine/gen/FilmSettingFields.kt",
                    "core/engine/src/main/kotlin/app/nlg/core/engine/gen/ModuleInputs.kt",
                    "core/lookui/src/main/res/values/module_strings.xml",
                    "core/lookui/src/main/res/values-de/module_strings.xml",
                    "core/lookui/src/main/kotlin/app/nlg/core/lookui/gen/ModuleStrings.kt",
                    "core/lookui/src/main/kotlin/app/nlg/core/lookui/gen/ModuleOwnCards.kt",
                    "engine/tests/gen/module_parity_sets.h", "engine/tests/gen/module_parity_sets.tsv"}


def test_generated_paths_match_render_all(tmp_path):
    """generated_paths() names the keys of render_all in the same order, without generating content (Plan 5b,
    task 8): for the repo and for toy modules that give other content but the same files."""
    gen = _gen()
    paths = gen.generated_paths()
    assert paths == list(gen.render_all(load_modules(REPO / "modules")))
    assert paths == list(gen.render_all(_play_modules(tmp_path)))
    assert len(set(paths)) == len(paths)


# --- Task 5: reserved ids, packing without pointer arithmetic, lab registry ----------------------------------------

@pytest.mark.parametrize("bad", ["int", "class", "vec3", "sampler2D", "uniform", "mat3x4", "a__b", "when", "val",
                                 "fun", "object"])
def test_reserved_module_id_is_rejected(tmp_path, bad):
    _play_module(tmp_path, bad, {"exposure.light": 20}, uniforms=1)
    with pytest.raises(ModuleError) as e:
        _gen().write_module_uniforms_h(load_modules(tmp_path))
    assert bad in str(e.value) and "'id'" in str(e.value)


def test_pack_modules_calls_members_directly(tmp_path):
    reg = _gen().write_module_registry_cpp(_play_modules(tmp_path))
    body = reg[reg.index("void pack_modules("):]
    assert "reinterpret_cast" not in body
    assert body.index("pack_beta(s, frame, u.beta);") < body.index("pack_alpha(s, frame, u.alpha);")


def test_lab_registry(tmp_path):
    mods = _play_modules(tmp_path)
    for m in ("alpha", "beta"):
        (tmp_path / m / "lab.py").write_text("def exposure_light(v, ctx, u):\n    return v\n\n\n"
                                             "def exposure_logh(v, ctx, u):\n    return v\n", encoding="utf-8")
    text = _gen().write_lab_registry(mods)
    assert '"exposure.light": [("beta", LAB["beta"].exposure_light), ("alpha", LAB["alpha"].exposure_light)]' in text
    assert '"exposure.logh": [("alpha", LAB["alpha"].exposure_logh)]' in text
    assert '"alpha.strength": 0.5' in text


def test_scene_ops_need_explicit_scene_op(tmp_path):
    """R73 (Plan 5b, task 5): SCENE_OPS takes only modules with the assignment SCENE_OP = …, like PLUGIN. A
    function scene_op alone (even with the signature xyz, values, um, f_number) is not enough."""
    _play_modules(tmp_path)
    op = "\n\ndef scene_op(xyz, values, um, f_number):\n    return xyz\n"
    for name in ("alpha", "beta"):
        lab = tmp_path / name / "lab.py"
        lab.write_text(lab.read_text(encoding="utf-8") + op, encoding="utf-8")
    beta = tmp_path / "beta" / "lab.py"
    beta.write_text(beta.read_text(encoding="utf-8") + "\n\nSCENE_OP = scene_op\n", encoding="utf-8")
    text = _gen().write_lab_registry(load_modules(tmp_path))
    assert 'SCENE_OPS: dict[str, Callable] = {"beta": LAB["beta"].SCENE_OP}' in text


def test_lab_registry_needs_lab_py(tmp_path):
    # lab.py is a required file (Plan 5a, task 6): loading already rejects before the registry is built
    _play_modules(tmp_path)
    (tmp_path / "alpha" / "lab.py").unlink()
    with pytest.raises(ModuleError, match="lab.py"):
        _gen().write_lab_registry(load_modules(tmp_path))


# --- Task 6: module textures and prepasses -------------------------------------------------------------------------

def _prepass_module(root: Path, name: str = "alpha", fmt: str = "r16f", order: int = 10) -> Path:
    _play_module(root, name, {"exposure.logh": order}, uniforms=1)
    m = root / name
    d = yaml.safe_load((m / "module.yaml").read_text(encoding="utf-8"))
    d.update(prepass="Blur", scope="global", textures=[{"name": "img", "source": "prepass", "format": fmt}])
    (m / "module.yaml").write_text(yaml.safe_dump(d), encoding="utf-8")
    _prepass_header(m, name, "Blur")
    (m / "engine.cpp").write_text(f"// Blur\nstd::unique_ptr<Prepass> make_prepass_{name}(const vk::Context&, FilmPass&);\n",
                                  encoding="utf-8")
    return m


def test_module_texture_gets_slot_and_prepass_table(tmp_path):
    from nlglab.modules_schema import MODULE_TEXTURE_SLOTS

    _prepass_module(tmp_path)
    gen = _gen()
    mods = load_modules(tmp_path)
    slot = MODULE_TEXTURE_SLOTS[0]
    reg = gen.write_module_registry_cpp(mods)
    assert f'{{"alpha", "img", {slot}, VK_FORMAT_R16_SFLOAT, ModuleTextureSource::Prepass, false, nullptr}},' in reg
    assert '{"alpha", &make_prepass_alpha},' in reg
    assert "std::unique_ptr<Prepass> make_prepass_alpha(const vk::Context&, FilmPass&);  // Blur" in reg
    h = gen.write_module_uniforms_h(mods)
    assert "inline constexpr int kModuleTex_alpha_img = 0;" in h and "kModuleTextureCount = 1;" in h
    decls = gen.write_module_decls_glsl(mods)
    assert f"layout(set = 1, binding = {slot}) uniform texture2D alpha_img_t;" in decls
    assert "alpha_img_t" not in gen.write_module_hooks_glsl(mods)


def test_empty_registry_has_no_textures_or_prepasses(tmp_path):
    make(tmp_path, "core", glsl=False, stage="core", hooks={})
    gen = _gen()
    mods = load_modules(tmp_path)
    reg = gen.write_module_registry_cpp(mods)
    assert "module_texture_table(int* count) {\n    *count = 0;" in reg
    assert "prepass_table(int* count) {\n    *count = 0;" in reg
    assert "kModuleTextureCount = 0;" in gen.write_module_uniforms_h(mods)


def test_prepass_needs_factory_in_engine_cpp(tmp_path):
    m = _prepass_module(tmp_path)
    (m / "engine.cpp").write_text("// Blur, but without factory\n", encoding="utf-8")
    with pytest.raises(ModuleError, match="make_prepass_alpha"):
        _gen().write_module_registry_cpp(load_modules(tmp_path))


def test_prepass_texture_needs_prepass(tmp_path):
    make(tmp_path, "a", textures=[{"name": "img", "source": "prepass"}])
    with pytest.raises(ModuleError, match="prepass"):
        load_modules(tmp_path)


def test_unknown_texture_format_is_rejected(tmp_path):
    make(tmp_path, "a", textures=[{"name": "img", "source": "baked", "format": "rgb8"}])
    with pytest.raises(ModuleError, match=r"textures\[0\].format"):
        load_modules(tmp_path)


def test_more_module_textures_than_slots_is_rejected(tmp_path, monkeypatch):
    # Budget and slots belong together; with one more slot in the budget the slot assignment reports module and texture
    import nlglab.modules_schema as schema

    assert schema.TEXTURE_BUDGET - schema.CORE_TEXTURES == len(schema.MODULE_TEXTURE_SLOTS)
    for i in range(len(schema.MODULE_TEXTURE_SLOTS) + 1):
        _prepass_module(tmp_path, f"m{i}", order=10 + i)
    with pytest.raises(ModuleError, match="texture budget"):
        load_modules(tmp_path)
    monkeypatch.setattr(schema, "TEXTURE_BUDGET", schema.TEXTURE_BUDGET + 1)
    with pytest.raises(ModuleError, match="texture slot"):
        _gen().write_module_registry_cpp(load_modules(tmp_path))


def test_halation_module_in_repo():
    mods = {m.id: m for m in load_modules(REPO / "modules")}
    m = mods["halation"]
    assert m.prepass == "Halation" and m.hooks == {"exposure.logh": 100} and m.viewfinder == "approx"
    assert [(t.name, t.source, t.format, t.dim) for t in m.textures] == [("halo", "prepass", "r16f", "2d")]
    assert m.params["strength"].legacy.name == "halation" and "halation" not in mods["core"].params
    gen = _gen()
    reg = gen.write_module_registry_cpp(list(mods.values()))
    # Binding from the generator: depends on how many module textures come before it (earlier hooks), so it is not
    # counted as fixed. Exactly one texture of the halation on a module slot, and exactly this one is in the table.
    slots = [slot for mm, _, slot in gen._module_textures(list(mods.values())) if mm.id == "halation"]
    assert len(slots) == 1 and slots[0] in MODULE_TEXTURE_SLOTS
    assert (f'{{"halation", "halo", {slots[0]}, VK_FORMAT_R16_SFLOAT, ModuleTextureSource::Prepass, false, nullptr}},'
            in reg)
    assert reg.count('{"halation", "halo", ') == 1
    # halation_src reads the light sources: prepass scene_optics before halation (reads: [scene_optics.light])
    assert m.reads == ["scene_optics.light"]
    assert reg.index('{"scene_optics", &make_prepass_scene_optics},') < reg.index('{"halation", &make_prepass_halation},')


def test_scene_optics_module_in_repo():
    mods = {m.id: m for m in load_modules(REPO / "modules")}
    m = mods["scene_optics"]
    assert m.prepass == "SceneOptics" and m.hooks == {"scene.source": 100} and m.viewfinder == "same"
    assert [(t.name, t.source, t.format, t.dim) for t in m.textures] == [("light", "prepass", "rgba16f", "2d")]
    assert m.uniforms == 1 and m.without_hq == {"bloom": 0.0} and m.reads == []
    assert {n: p.legacy.name for n, p in m.params.items()} == {
        "bloom": "bloom", "bloom_highlights": "bloomHighlights", "bloom_tint": "bloomTint",
        "bloom_tint_hue": "bloomTintHue", "bloom_neutral": "bloomNeutral"}
    assert not any(n.startswith("bloom") for n in mods["core"].params)
    gen = _gen()
    reg = gen.write_module_registry_cpp(list(mods.values()))
    # Binding from the generator (as with the halation): a module with a texture and an earlier hook shifts it
    slots = [slot for mm, _, slot in gen._module_textures(list(mods.values())) if mm.id == "scene_optics"]
    assert len(slots) == 1 and slots[0] in MODULE_TEXTURE_SLOTS
    assert (f'{{"scene_optics", "light", {slots[0]}, VK_FORMAT_R16G16B16A16_SFLOAT, ModuleTextureSource::Prepass, '
            f'false, nullptr}},') in reg
    assert reg.count('{"scene_optics", "light", ') == 1


# --- Plan 2a, task 2: texture slots, baked and foreign textures, inputs -----------------------------------------------

FILM_PASS_CPP = REPO / "engine" / "src" / "film" / "film_pass.cpp"


def _core_nullptr_bindings() -> tuple[int, ...]:
    """Bindings (index + 1) of the nullptr entries in kTextureNames (film_pass.cpp, read as text)."""
    import re

    text = FILM_PASS_CPP.read_text(encoding="utf-8")
    body = re.search(r"kTextureNames\[\]\s*=\s*\{(.*?)\};", text, re.S).group(1)
    names = [x.strip() for x in body.split(",") if x.strip()]
    return tuple(i + 1 for i, n in enumerate(names) if n == "nullptr")


def test_module_slots_match_core_nullptrs():
    from nlglab.modules_schema import MODULE_TEXTURE_SLOTS

    assert MODULE_TEXTURE_SLOTS == (6, 7, 11, 12, 13, 14, 15, 16, 17) and CORE_TEXTURES == 10
    assert _core_nullptr_bindings() == tuple(sorted(MODULE_TEXTURE_SLOTS))
    assert CORE_TEXTURES + len(MODULE_TEXTURE_SLOTS) == TEXTURE_BUDGET


def test_module_slot_colliding_with_core_binding_is_rejected(tmp_path, monkeypatch):
    import nlglab.modules_schema as schema

    _prepass_module(tmp_path)
    monkeypatch.setattr(schema, "MODULE_TEXTURE_SLOTS", (5, 7, 11))  # binding 5 carries recip
    with pytest.raises(ModuleError, match="binding 5"):
        _gen().write_module_registry_cpp(load_modules(tmp_path))


def _with_textures(root: Path, name: str, textures: list, **extra) -> Path:
    """Toy module (hook exposure.logh) with these textures."""
    _play_module(root, name, {"exposure.logh": 10}, uniforms=1)
    m = root / name
    d = yaml.safe_load((m / "module.yaml").read_text(encoding="utf-8"))
    d.update(textures=textures, **extra)
    (m / "module.yaml").write_text(yaml.safe_dump(d), encoding="utf-8")
    return m


def test_baked_texture_needs_bake_fn(tmp_path):
    m = _with_textures(tmp_path, "alpha", [{"name": "lut", "source": "baked"}])
    with pytest.raises(ModuleError) as e:
        _gen().write_module_registry_cpp(load_modules(tmp_path))
    assert "alpha" in str(e.value) and "lut" in str(e.value) and "bake_alpha_lut" in str(e.value)
    (m / "engine.cpp").write_text("bool bake_alpha_lut(const PreviewTables&, ModuleTextureData&) { return false; }\n",
                                  encoding="utf-8")
    reg = _gen().write_module_registry_cpp(load_modules(tmp_path))
    assert "bool bake_alpha_lut(const PreviewTables&, ModuleTextureData&);" in reg
    assert '{"alpha", "lut", 6, VK_FORMAT_R16G16B16A16_SFLOAT, ModuleTextureSource::Baked, false, &bake_alpha_lut},' in reg


def test_external_texture_without_prepass_is_allowed(tmp_path):
    _with_textures(tmp_path, "alpha", [{"name": "sum", "source": "external", "format": "rgba16f"}])
    (m,) = load_modules(tmp_path)
    assert m.prepass is None and m.textures[0].source == "external"
    reg = _gen().write_module_registry_cpp([m])
    assert '{"alpha", "sum", 6, VK_FORMAT_R16G16B16A16_SFLOAT, ModuleTextureSource::External, false, nullptr},' in reg


def test_unknown_texture_dim_is_rejected(tmp_path):
    _with_textures(tmp_path, "alpha", [{"name": "lut", "source": "external", "dim": "4d"}])
    with pytest.raises(ModuleError, match=r"textures\[0\].dim"):
        load_modules(tmp_path)


def test_3d_texture_is_declared_texture3d(tmp_path):
    m = _with_textures(tmp_path, "alpha", [{"name": "lut", "source": "baked", "dim": "3d"}])
    (m / "engine.cpp").write_text("bool bake_alpha_lut(const PreviewTables&, ModuleTextureData&);\n", encoding="utf-8")
    gen = _gen()
    mods = load_modules(tmp_path)
    glsl = gen.write_module_decls_glsl(mods)
    assert "layout(set = 1, binding = 6) uniform texture3D alpha_lut_t;" in glsl
    assert "#define alpha_lut sampler3D(alpha_lut_t, film_smp)" in glsl
    assert "ModuleTextureSource::Baked, true, &bake_alpha_lut}," in gen.write_module_registry_cpp(mods)


def test_module_index_constants(tmp_path):
    gen = _gen()
    mods = _play_modules(tmp_path)
    ids = gen.write_module_ids_h(mods)
    assert ids.index("inline constexpr int kModule_beta = 0;") < ids.index("inline constexpr int kModule_alpha = 1;")
    assert "inline constexpr int kModuleCount = 2;" in ids
    h = gen.write_module_uniforms_h(mods)
    assert "inline constexpr uint32_t kModuleTextureSlots[] = {6, 7, 11, 12, 13, 14, 15, 16, 17};" in h
    assert "inline constexpr int kModuleTextureSlotCount = 9;" in h


def test_real_baked_textures_have_bake_fn():
    # Plan 2b, task 1: graduated filter and light leak as baked module textures (formerly core bindings 13 and 14)
    mods = {m.id: m for m in load_modules(REPO / "modules")}
    baked = sorted((m.id, t.name, t.dim) for m in mods.values() for t in m.textures if t.source == "baked")
    for want in (("graduated", "a_lut", "3d"), ("light_leak", "leak", "2d"), ("dodge", "ev", "2d")):
        assert want in baked
    reg = _gen().write_module_registry_cpp(list(mods.values()))
    for mid, name, dim in baked:
        assert f"bool bake_{mid}_{name}(const PreviewTables&, ModuleTextureData&);" in reg
        assert f"ModuleTextureSource::Baked, {'true' if dim == '3d' else 'false'}, &bake_{mid}_{name}}}," in reg
    assert mods["graduated"].hooks == {"exposure.model": 100} and mods["light_leak"].hooks == {"exposure.sum": 200}
    assert mods["graduated"].uniforms == 2 and mods["light_leak"].uniforms == 1
    # Plan 3, task 5: both selectable, all values baked (order of the plugin schema)
    assert list(mods["graduated"].params) == ["stops", "hardness", "angle_deg", "position", "color", "reverse",
                                              "edge_blur_mm", "f_number_ref", "focal_length_mm"]
    assert list(mods["light_leak"].params) == ["kind", "strength_ev", "edge", "size_mm", "seed", "light_cct_k",
                                               "attenuation_green", "attenuation_blue"]
    for mid in ("graduated", "light_leak"):
        m = mods[mid]
        assert m.selectable and all(p.art == "baked" for p in m.params.values())
        assert m.bake.site == "exposure" and m.bake.engine
    # Task 6: multiple exposure (exposure, three baked values) and dodge (output, table print_ev) selectable
    assert list(mods["multi_exposure"].params) == ["ev_each", "shutter_s", "intermittency"]
    assert list(mods["dodge"].params) == ["edge_ev", "edge_width_mm", "edges", "strokes"]
    assert mods["multi_exposure"].params["shutter_s"].optional and mods["dodge"].params["strokes"].kind == "list"
    for mid, site, role in (("multi_exposure", "exposure", "capture"), ("dodge", "output", "darkroom")):
        m = mods[mid]
        assert m.selectable and m.creative_role == role and all(p.art == "baked" for p in m.params.values())
        assert m.bake.site == site and m.bake.engine
    assert dict(mods["multi_exposure"].bake.out) == {"ev_each": 1, "intermittency": 1, "shutter_s": 1}
    assert not mods["multi_exposure"].bake.writes and list(mods["dodge"].bake.writes) == ["print_ev"]
    assert not mods["dodge"].bake.out
    assert (mods["graduated"].creative_role, mods["light_leak"].creative_role) == ("filter", "lab")
    assert dict(mods["graduated"].bake.out) == {"angle_deg": 1, "offset_mm": 1, "width_mm": 1, "soft": 1, "reverse": 1}
    assert list(mods["graduated"].bake.writes) == ["a_lut_grad"] and list(mods["light_leak"].bake.writes) == ["leak"]
    assert not mods["light_leak"].bake.out
    # Task 7: Sabattier on film (film) and paper (output) selectable, mutually exclusive, baked values only
    assert list(mods["sabattier_film"].params) == ["tau", "strength_ev", "mackie", "mackie_um", "light_cct_k"]
    assert list(mods["sabattier_paper"].params) == ["tau", "strength_ev", "mackie", "mackie_um"]
    for mid, site in (("sabattier_film", "film"), ("sabattier_paper", "output")):
        m = mods[mid]
        assert m.selectable and m.creative_role == "darkroom" and m.exclusive == "sabattier"
        assert all(p.art == "baked" for p in m.params.values())
        assert m.bake.site == site and m.bake.engine and not m.bake.writes
    assert dict(mods["sabattier_film"].bake.out) == {"p": 1, "q": 1, "h2": 3, "mackie": 1, "mackie_um": 1}
    assert dict(mods["sabattier_paper"].bake.out) == {"p": 1, "q": 1, "flash": 4, "t": 2, "mackie": 1, "mackie_um": 1}
    assert (mods["sabattier_film"].plugin, mods["sabattier_paper"].plugin) == ("second-exposure", "second-exposure-paper")


# --- Plan 2a, task 3: all hooks, chains, viewfinder fields, reads check --------------------------------------------

def _yaml_update(m: Path, **over) -> None:
    d = yaml.safe_load((m / "module.yaml").read_text(encoding="utf-8"))
    d.update(over)
    (m / "module.yaml").write_text(yaml.safe_dump(d), encoding="utf-8")


def _stage_module(root: Path, name: str, stage: str, hooks: dict[str, int], body: str = "", **over) -> Path:
    """Toy module of stage stage with one function per hook plus body (further GLSL text) and engine.cpp."""
    m = make(root, name, stage=stage, hooks=hooks, uniforms=1, glsl=False, **over)
    (m / "stage.glsl").write_text("".join(_play_fn(name, h) for h in hooks) + body, encoding="utf-8")
    (m / "engine.cpp").write_text("// leer\n", encoding="utf-8")
    return m


def test_hook_signatures_consistent():
    from nlglab.modules_schema import HOOK_SIGNATURES, HOOKS, STAGES

    assert len(HOOKS) == len(set(HOOKS)) == 13 and set(HOOKS) == set(HOOK_SIGNATURES)
    for h in HOOKS:
        assert h.split(".")[0] in STAGES


def test_all_hooks_have_signature_and_kernel_site():
    from nlglab.modules_schema import HOOK_SIGNATURES, HOOKS

    for h in HOOKS:
        sig = HOOK_SIGNATURES[h]
        assert sig.kind in ("chain", "source") and sig.type and sig.site
        assert all(t and n for t, n in sig.args)
    assert HOOK_SIGNATURES["scene.source"].kind == "source"
    assert HOOK_SIGNATURES["scene.layers"].type == "LensLight"
    assert [n for _, n in HOOK_SIGNATURES["exposure.model"].args] == ["lut", "px"]


def test_hook_without_signature_is_module_error(tmp_path, monkeypatch):
    import nlglab.modules_schema as schema

    monkeypatch.setattr(schema, "HOOKS", schema.HOOKS + ("exposure.extra",))
    make(tmp_path, "halo", hooks={"exposure.extra": 1})
    with pytest.raises(ModuleError) as e:
        load_modules(tmp_path)
    assert "exposure.extra" in str(e.value) and "halo" in str(e.value) and "signature" in str(e.value)


def test_source_hook_allows_one_module(tmp_path):
    _stage_module(tmp_path, "alpha", "scene", {"scene.source": 10})
    text = _gen().write_module_hooks_glsl(load_modules(tmp_path))
    body = _hook_body(text, "vec3 hook_scene_source(vec2 p, vec2 px) {")
    assert "if (NLG_ON_alpha && f.mod_alpha[0].x > 0.5) return alpha_scene_source(p, px);" in body
    assert body.rstrip().endswith("return scene_xyz(p);")
    _stage_module(tmp_path, "beta", "scene", {"scene.source": 20})
    with pytest.raises(ModuleError, match="scene.source"):
        load_modules(tmp_path)


def test_empty_source_hook_reads_scene(tmp_path):
    make(tmp_path, "core", glsl=False, stage="core", hooks={})
    text = _gen().write_module_hooks_glsl(load_modules(tmp_path))
    assert "vec3 hook_scene_source(vec2 p, vec2 px) {\n    return scene_xyz(p);\n}" in text


def test_viewfinder_variant_is_dispatched(tmp_path):
    _stage_module(tmp_path, "alpha", "exposure", {"exposure.light": 10},
                  body=_play_fn("alpha", "exposure.light", "_viewfinder"), viewfinder="approx")
    gen = _gen()
    mods = load_modules(tmp_path)
    text = gen.write_module_hooks_glsl(mods)
    assert ("if (NLG_ON_alpha && f.mod_alpha[0].x > 0.5) v = NLG_VIEWFINDER ? alpha_exposure_light_viewfinder(v, p, px) "
            ": alpha_exposure_light(v, p, px);") in text
    assert "#define NLG_VIEWFINDER (f.expo.z > 0.5)" in gen.write_module_decls_glsl(mods)


def test_viewfinder_variant_needs_approx(tmp_path):
    _stage_module(tmp_path, "alpha", "exposure", {"exposure.light": 10},
                  body=_play_fn("alpha", "exposure.light", "_viewfinder"))
    with pytest.raises(ModuleError, match="approx"):
        load_modules(tmp_path)


def test_approx_without_variant_needs_prepass(tmp_path):
    _stage_module(tmp_path, "alpha", "exposure", {"exposure.light": 10}, viewfinder="approx")
    with pytest.raises(ModuleError, match="prepass"):
        load_modules(tmp_path)


def _halation_like(root: Path, **over) -> Path:
    lg = {"name": "alphaStrength", "c_field": "alpha_strength", "p_field": "alpha_strength"}
    over.setdefault("params", {"strength": {"kind": "number", "default": 0.5, "range": [0, 1], "legacy": lg}})
    return _stage_module(root, "alpha", "exposure", {"exposure.logh": 10}, **over)


def test_without_hq_without_legacy(tmp_path):
    """Live controls without legacy (Plan 4b, task 3) go into without_hq and viewfinder_set; the field is set as
    in set_module_param, i.e. <id>_<control>."""
    params = {"staerke": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1]}}
    _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10}, params=params, without_hq={"staerke": 0},
                  viewfinder_set={"staerke": 0.25})
    (m,) = load_modules(tmp_path)
    assert m.without_hq == {"staerke": 0.0} and m.viewfinder_set == {"staerke": 0.25}
    reg = _gen().write_module_registry_cpp([m])
    hq = reg[reg.index("void apply_module_without_hq("):]
    assert "    s.spiel_staerke = 0.0f;  // spiel.staerke" in hq[:hq.index("\n}\n")]
    vf = reg[reg.index("void apply_module_viewfinder("):]
    assert "    s.spiel_staerke = 0.25f;  // spiel.staerke" in vf[:vf.index("\n}\n")]
    sp = reg[reg.index("bool set_module_param("):]
    assert '    if (name == "spiel.staerke") {\n        s.spiel_staerke = v;' in sp


def test_without_hq_rejects_non_live(tmp_path):
    """Baked values and lab values have no field in FilmSettings: an error in without_hq and viewfinder_set."""
    for key in ("without_hq", "viewfinder_set"):
        for art in ("baked", "lab"):
            params = {"staerke": {"kind": "number", "art": art, "default": 0.5, "range": [0, 1],
                                  "pack": {"path": "staerke"}}}
            m = _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10}, params=params, plugin="spiel",
                              **{key: {"staerke": 0}})
            with pytest.raises(ModuleError, match=rf"{key}\.staerke.*only live controls"):
                load_modules(tmp_path)
            shutil.rmtree(m)


def test_without_hq_param_must_exist(tmp_path):
    _halation_like(tmp_path, without_hq={"nope": 0})
    with pytest.raises(ModuleError, match="without_hq.nope"):
        load_modules(tmp_path)


def test_without_hq_value_in_range(tmp_path):
    _halation_like(tmp_path, without_hq={"strength": 2.0})
    with pytest.raises(ModuleError, match="without_hq.strength.*outside"):
        load_modules(tmp_path)


def test_viewfinder_off_needs_viewfinder_set(tmp_path):
    m = _halation_like(tmp_path, viewfinder="off")
    with pytest.raises(ModuleError, match="viewfinder_set"):
        load_modules(tmp_path)
    _yaml_update(m, viewfinder_set={"strength": 0})
    assert load_modules(tmp_path)[0].viewfinder_set == {"strength": 0.0}


def test_viewfinder_fields_generate_cpp(tmp_path):
    _halation_like(tmp_path, without_hq={"strength": 0}, viewfinder_set={"strength": 0.25})
    reg = _gen().write_module_registry_cpp(load_modules(tmp_path))
    hq = reg[reg.index("void apply_module_without_hq("):]
    assert "s.alpha_strength = 0.0f;" in hq[:hq.index("\n}\n")]
    vf = reg[reg.index("void apply_module_viewfinder("):]
    assert "s.alpha_strength = 0.25f;" in vf[:vf.index("\n}\n")]


def test_chain_functions_in_stage_order():
    import re

    from nlglab.modules_schema import HOOKS

    mods = load_modules(REPO / "modules")
    text = _gen().write_module_hooks_glsl(mods)
    chains = text[text.index("LensLight chain_scene("):]
    names = ["chain_scene", "chain_exposure", "chain_logh", "chain_negative_develop", "chain_negative", "chain_film"]
    assert re.findall(r"^\w+ (chain_\w+)\(", chains, re.M) == names
    by_fn = {h.replace(".", "_"): h for h in HOOKS}
    called = [by_fn[c] for c in re.findall(r"\bhook_(\w+)\(", chains)]
    assert called and called == sorted(called, key=HOOKS.index)
    # Core functions with fixed names
    for core in ("lens_light(", "exposure_layers(", "develop(", "film_out("):
        assert core in chains
    # negative.density calls the chain since Plan 2b, task 4 (color crossover, adjacency effects, grain), no core anymore
    assert "negative_core(" not in chains
    assert "hook_negative_density(chain_negative_develop(log_h, px), log_h, px)" in chains
    # Prototypes of all dispatchers and chains
    decls = _gen().write_module_decls_glsl(mods)
    for n in names:
        assert re.search(rf"^\w+ {n}\(.*\);$", decls, re.M), n
    for h in HOOKS:
        assert re.search(rf"^\w+ hook_{h.replace('.', '_')}\(.*\);$", decls, re.M), h


def test_reads_lint_rejects_undeclared_core_uniform(tmp_path):
    m = _stage_module(tmp_path, "alpha", "print", {"print.color": 10}, body="float alpha_k() { return f.paper.x; }\n")
    with pytest.raises(ModuleError) as e:
        load_modules(tmp_path)
    assert "f.paper" in str(e.value) and "print.paper_params" in str(e.value)
    _yaml_update(m, reads=["print.paper_params"])
    assert load_modules(tmp_path)[0].reads == ["print.paper_params"]


def test_reads_lint_rejects_core_function_pattern(tmp_path):
    _stage_module(tmp_path, "alpha", "exposure", {"exposure.light": 10},
                  body="vec3 alpha_k(vec2 p) { return scene_xyz(p); }\n")
    with pytest.raises(ModuleError, match="scene.xyz"):
        load_modules(tmp_path)


def test_reads_lint_rejects_unknown_core_uniform(tmp_path):
    _stage_module(tmp_path, "alpha", "exposure", {"exposure.light": 10},
                  body="float alpha_k() { return f.grain.x; }\n", reads=["scene.xyz"])
    with pytest.raises(ModuleError, match="f.grain"):
        load_modules(tmp_path)


def test_reads_lint_rejects_foreign_module_uniform(tmp_path):
    _stage_module(tmp_path, "alpha", "exposure", {"exposure.light": 10})
    b = _stage_module(tmp_path, "beta", "exposure", {"exposure.logh": 10},
                      body="float beta_k() { return f.mod_alpha[0].y; }\n")
    with pytest.raises(ModuleError, match="mod_alpha"):
        load_modules(tmp_path)
    _yaml_update(b, reads=["alpha"])
    assert [m.id for m in load_modules(tmp_path)] == ["alpha", "beta"]


def test_reads_module_uniform_not_from_future(tmp_path):
    # Spec §5.6: f.mod_<other> only from a module that runs earlier (earlier hook or smaller order)
    _stage_module(tmp_path, "alpha", "exposure", {"exposure.logh": 10})
    _stage_module(tmp_path, "beta", "exposure", {"exposure.light": 10},
                  body="float beta_k() { return f.mod_alpha[0].y; }\n", reads=["alpha"])
    with pytest.raises(ModuleError, match="future"):
        load_modules(tmp_path)


def test_reads_module_uniform_same_hook_needs_smaller_order(tmp_path):
    a = _stage_module(tmp_path, "alpha", "exposure", {"exposure.light": 20})
    _stage_module(tmp_path, "beta", "exposure", {"exposure.light": 10},
                  body="float beta_k() { return f.mod_alpha[0].y; }\n", reads=["alpha"])
    with pytest.raises(ModuleError, match="future"):
        load_modules(tmp_path)
    _yaml_update(a, hooks={"exposure.light": 5})
    assert [m.id for m in load_modules(tmp_path)] == ["alpha", "beta"]


def test_reads_lint_core_textures_need_reads(tmp_path):
    # Every core texture from film_common.glsl (macro and texture _t) is covered by a read name
    import re

    from nlglab.modules_schema import CORE_READS

    src = (REPO / "engine/shaders/film_common.glsl").read_text(encoding="utf-8")
    textures = re.findall(r"^layout\(set = \d, binding = \d+\) uniform (?:sampler|texture)[23]D (\w+);", src, re.M)
    assert len(textures) == 10  # scene_tex and 9 fixed bindings in set 1 (CORE_TEXTURES, binding 18 = depth_map_t)
    patterns = {p for pats in CORE_READS.values() for p in pats}
    for t in textures:
        assert t in patterns, t
        if t.endswith("_t"):
            assert t[:-2] in patterns, t[:-2]
    names = {x for t in textures for x in (t, t.removesuffix("_t"))}
    checked = 0
    for name, pats in CORE_READS.items():
        for pat in pats:
            if pat not in names:
                continue
            checked += 1
            mid = f"m{checked}"
            body = f"vec4 {mid}_k() {{ return vec4({pat}); }}\n"
            m = _stage_module(tmp_path / mid, mid, "print", {"print.color": 10}, body=body)
            with pytest.raises(ModuleError, match=re.escape(name)):
                load_modules(tmp_path / mid)
            # the depth of the scene also needs the control that switches it on
            _yaml_update(m, reads=[name], **({"depth_when": "strength"} if name == "scene.depth" else {}))
            assert load_modules(tmp_path / mid)
    assert checked == 2 * len(textures) - 1  # scene_tex without macro


def test_reads_lint_allows_helpers(tmp_path):
    body = ("// f.paper in the comment does not count\n"
            "float alpha_k(vec2 px) {\n"
            "    vec3 c = linear_to_srgb(srgb_to_linear(XYZ_TO_SRGB_L * (SRGB_TO_XYZ_L * vec3(1.0))));\n"
            "    float t = tc(0.5, 64.0) + LN10 + LOG10_2 + hash12(px) + vnoise(px) + lens_aspect().x;\n"
            "    return t + c.x + global_px(px).x + f.mod_alpha[0].y + (NLG_VIEWFINDER ? 1.0 : 0.0);\n"
            "}\n")
    _stage_module(tmp_path, "alpha", "exposure", {"exposure.light": 10}, body=body)
    assert load_modules(tmp_path)[0].id == "alpha"


def test_reads_lint_foreign_module_texture(tmp_path):
    _prepass_module(tmp_path, "alpha")
    b = _stage_module(tmp_path, "beta", "exposure", {"exposure.light": 10},
                      body="float beta_k(vec2 p) { return textureLod(alpha_img, p, 0.0).r; }\n")
    with pytest.raises(ModuleError, match="alpha.img"):
        load_modules(tmp_path)
    _yaml_update(b, reads=["alpha.img"])
    assert load_modules(tmp_path)


def test_stage_names_need_module_prefix(tmp_path):
    m = _stage_module(tmp_path, "alpha", "exposure", {"exposure.light": 10},
                      body="const float ALPHA_K = 1.0;\n#define alpha_twice(x) (2.0 * (x))\n"
                           "float alpha_h(float x) {\n    float local = x;\n    return local;\n}\n")
    assert load_modules(tmp_path)
    for bad, name in (("float helper(float x) { return x; }\n", "helper"), ("const float K = 1.0;\n", "K"),
                      ("#define FOO 1\n", "FOO"), ("const float ALPHA_A = 1.0, B = 2.0;\n", "B")):
        (m / "stage.glsl").write_text(_play_fn("alpha", "exposure.light") + bad, encoding="utf-8")
        with pytest.raises(ModuleError) as e:
            load_modules(tmp_path)
        assert f"'{name}'" in str(e.value) and "alpha_" in str(e.value)


def test_module_with_two_hooks(tmp_path):
    m = _stage_module(tmp_path, "alpha", "exposure", {"exposure.light": 10, "print.color": 10})
    (m / "lab.py").write_text("def exposure_light(v, ctx, u):\n    return v\n\n\n"
                              "def print_color(v, ctx, u):\n    return v\n", encoding="utf-8")
    gen = _gen()
    mods = load_modules(tmp_path)
    text = gen.write_module_hooks_glsl(mods)
    assert text.count("vec3 alpha_exposure_light(") == 1 and text.count("vec3 alpha_print_color(") == 1
    assert "if (NLG_ON_alpha && f.mod_alpha[0].x > 0.5) v = alpha_exposure_light(v, p, px);" in text
    assert "if (NLG_ON_alpha && f.mod_alpha[0].x > 0.5) v = alpha_print_color(v, px);" in text
    assert gen.write_module_uniforms_glsl(mods).count("vec4 mod_alpha[") == 1
    lab = gen.write_lab_registry(mods)
    assert '"exposure.light": [("alpha", LAB["alpha"].exposure_light)]' in lab
    assert '"print.color": [("alpha", LAB["alpha"].print_color)]' in lab


def test_hooks_outside_own_stage_need_one_in_stage(tmp_path):
    _stage_module(tmp_path, "alpha", "exposure", {"print.color": 10})
    with pytest.raises(ModuleError, match="stage"):
        load_modules(tmp_path)


def _prepass_order(root: Path) -> list[str]:
    import re

    reg = _gen().write_module_registry_cpp(load_modules(root))
    table = reg[reg.index("kPrepasses[] = {"):]
    return re.findall(r'\{"(\w+)", &make_prepass_', table[:table.index("};")])


def test_prepass_order_follows_texture_reads(tmp_path):
    _prepass_module(tmp_path, "alpha", order=20)
    b = _prepass_module(tmp_path, "beta", order=10)
    assert _prepass_order(tmp_path) == ["beta", "alpha"]
    _yaml_update(b, reads=["alpha.img"])
    assert _prepass_order(tmp_path) == ["alpha", "beta"]


def test_prepass_cycle_is_rejected(tmp_path):
    a = _prepass_module(tmp_path, "alpha", order=20)
    b = _prepass_module(tmp_path, "beta", order=10)
    _yaml_update(a, reads=["beta.img"])
    _yaml_update(b, reads=["alpha.img"])
    with pytest.raises(ModuleError, match="Cycle"):
        _gen().write_module_registry_cpp(load_modules(tmp_path))


def test_reads_unknown_module_texture_is_rejected(tmp_path):
    _prepass_module(tmp_path, "alpha")
    _stage_module(tmp_path, "beta", "exposure", {"exposure.light": 10}, reads=["alpha.nope"])
    with pytest.raises(ModuleError, match="alpha.nope"):
        load_modules(tmp_path)


def test_set_module_param_covers_all_legacy_params():
    mods = load_modules(REPO / "modules")
    reg = _gen().write_module_registry_cpp(mods)
    body = reg[reg.index("bool set_module_param("):]
    body = body[:body.index("\n}\n")]
    n = 0
    for m in mods:
        for pname, p in m.params.items():
            if p.legacy is None:
                continue
            assert (f'    if (name == "{m.id}.{pname}") {{\n        s.{p.legacy.p_field} = v;\n'
                    f'        return true;\n    }}') in body
            n += 1
    assert n == 56 and body.rstrip().endswith("return false;")


def test_halation_without_hq_in_registry():
    reg = (REPO / "engine/src/film/gen/module_registry.cpp").read_text(encoding="utf-8")
    hq = reg[reg.index("void apply_module_without_hq("):]
    assert "s.halation = 0.0f;  // halation.strength" in hq[:hq.index("\n}\n")]


def test_specialization_constants_follow_module_ids():
    """MOD-14: one constant NLG_ON_<id> per module with hooks, constant_id = kModule_<id>; kModuleOnVec4 holds the
    offset of mod_<id>[0] in the same order (the engine reads the on switch there)."""
    decls = (REPO / "engine/shaders/gen/module_decls.glsl").read_text(encoding="utf-8")
    ids = (REPO / "engine/src/film/gen/module_ids.h").read_text(encoding="utf-8")
    uni = (REPO / "engine/src/film/gen/module_uniforms.h").read_text(encoding="utf-8")
    consts = re.findall(r"layout\(constant_id = (\d+)\) const bool NLG_ON_(\w+) = true;", decls)
    index = {m: int(i) for m, i in re.findall(r"kModule_(\w+) = (\d+);", ids)}
    assert consts and all(index[m] == int(i) for i, m in consts)
    assert [int(i) for i, _ in consts] == list(range(len(consts)))
    offs = [int(x) for x in re.search(r"kModuleOnVec4\[\] = \{([^}]*)\}", uni).group(1).split(",")]
    assert len(offs) == len(consts) and f"kModuleHookCount = {len(consts)};" in uni
    for (_, m), off in zip(consts, offs):
        assert f"modules/{m}, from vec4 {off}" in uni


def test_lens_modules_without_hq_in_registry():
    """MOD-04: without the HQ preview the viewfinder switches off anamorphic, lens_ghosts and coma (the most expensive
    lens modules on the Pixel); motion_blur, zoom_burst and prism stay on."""
    reg = (REPO / "engine/src/film/gen/module_registry.cpp").read_text(encoding="utf-8")
    hq = reg[reg.index("void apply_module_without_hq("):]
    hq = hq[:hq.index("\n}\n")]
    for mid in ("anamorphic", "lens_ghosts", "coma"):
        assert f"s.{mid}_amount = 0.0f;  // {mid}.amount" in hq
    for mid in ("motion_blur", "zoom_burst", "prism"):
        assert f"// {mid}." not in hq


def test_no_aliases_emitted():
    """Plan 5a, task 4: The lab registry no longer translates old names; controls are named only <module>.<control>."""
    from nlglab.gen import modules as reg

    text = (REPO / "lab/nlglab/gen/modules.py").read_text(encoding="utf-8")
    assert not [n for n in dir(reg) if n.startswith("ALIAS")] and "ALIAS" not in text
    assert "ALIAS" not in _gen().write_lab_registry(load_modules(REPO / "modules"))


def test_retired_names_cover_all_legacy_p_fields():
    """Every live control with legacy has its old name (legacy.p_field) in RETIRED_NAMES, only for the error message;
    controls without legacy contribute nothing. The lab's own vector names name the individual controls of the core."""
    from nlglab.gen import modules as reg

    mods = load_modules(REPO / "modules")
    want = {}
    for m in mods:
        for n, p in m.params.items():
            if p.art == "live" and p.legacy is not None:
                want[p.legacy.p_field] = (f"{m.id}.{n}",)
    for old, new in want.items():
        assert reg.RETIRED_NAMES[old] == new, old
    core = next(m for m in mods if m.id == "core")
    for lab_name, base in (("filtration", "filtration_cc"), ("printer_points", "printer_points")):
        names = tuple(f"core.{n}" for n, p in core.params.items()
                      if p.art == "live" and p.legacy is not None and p.legacy.p_field.startswith(base + "["))
        assert len(names) == 3 and reg.RETIRED_NAMES[lab_name] == names
    assert set(reg.RETIRED_NAMES) == set(want) | {"filtration", "printer_points"}
    known = set(reg.DEFAULTS) | set(reg.CORE_SETTINGS)
    assert all(q in known for qs in reg.RETIRED_NAMES.values() for q in qs)


def test_core_settings_from_core_module():
    """CORE_SETTINGS: the live controls of modules/core as core.<control>, in the order of module.yaml."""
    from nlglab.gen import modules as reg

    core = next(m for m in load_modules(REPO / "modules") if m.id == "core")
    live = {f"core.{n}": p.default for n, p in core.params.items() if p.art == "live"}
    assert list(reg.CORE_SETTINGS) == list(live) and reg.CORE_SETTINGS == live
    assert not set(reg.CORE_SETTINGS) & set(reg.DEFAULTS)


def test_lab_registry_tables():
    from nlglab.gen import modules as reg

    assert reg.HOOK_ARGS["exposure.light"] == ("p", "px") and reg.HOOK_ARGS["exposure.logh"] == ("px",)
    assert "arrays" in reg.FRAME_KEYS and not hasattr(reg, "HOOK_TAKES_P")


def test_apply_hook_missing_ctx_name_raises():
    import numpy as np

    from nlglab.gen import modules as reg

    xyz = np.ones((2, 2, 3))
    with pytest.raises(ValueError) as e:
        reg.apply_hook("exposure.light", xyz, {"px": np.zeros((2, 2, 2))}, {})
    assert "exposure.light" in str(e.value) and "'p'" in str(e.value)


def test_lateral_ca_declares_light_coupling(tmp_path):
    # The lateral chromatic aberration puts its layers on the light after the lens (L.xyz, i.e. after the light sources and the
    # modules in the hook scene.light). This coupling (relief next to light sources) is visible via reads: [scene.lens_light].
    # Without the declaration the generator aborts.
    from nlglab.modules_schema import strip_comments

    mods = {m.id: m for m in load_modules(REPO / "modules")}
    m = mods["lateral_ca"]
    assert m.hooks == {"scene.layers": 100} and m.viewfinder == "approx"
    assert "scene.lens_light" in m.reads and "scene.xyz" in m.reads
    assert "L.xyz" in strip_comments((m.path / "stage.glsl").read_text(encoding="utf-8"))
    mods_dir = tmp_path / "modules"
    shutil.copytree(REPO / "modules", mods_dir)
    _yaml_update(mods_dir / "lateral_ca", reads=[r for r in m.reads if r != "scene.lens_light"])
    with pytest.raises(ModuleError) as e:
        load_modules(mods_dir)
    assert "L.xyz" in str(e.value) and "scene.lens_light" in str(e.value) and "lateral_ca" in str(e.value)


def test_preview_calls_every_hook():
    """PreviewRenderer calls every hook from HOOKS via apply_hook at the place of the shader (I3)."""
    from nlglab.modules_schema import HOOKS

    text = (Path(__file__).resolve().parents[1] / "nlglab" / "preview.py").read_text(encoding="utf-8")
    missing = [name for name in HOOKS if f'apply_hook("{name}"' not in text]
    assert not missing, f"preview.py does not call these hooks via apply_hook: {', '.join(missing)}"


# --- Final state after Plan 2 (Plan 2b, task 7) ---------------------------------------------------------------------

FILM_COMMON = REPO / "engine" / "shaders" / "film_common.glsl"


def test_core_uniform_block_is_core_only():
    """The Film block contains only the fixed core (Spec §5.1) and the include of the modules as the last field."""
    import re

    from nlglab.modules_schema import strip_comments

    src = strip_comments(FILM_COMMON.read_text(encoding="utf-8"))
    body = re.search(r"uniform Film\s*\{(.*?)\}\s*f\s*;", src, re.S).group(1)
    lines = [x.strip() for x in body.splitlines() if x.strip()]
    assert lines[-1] == '#include "gen/module_uniforms.glsl"'
    names = []
    for decl in lines[:-1]:
        m = re.fullmatch(r"vec4 (.+);", decl)
        assert m, decl
        names += [re.sub(r"\[\d+\]$", "", n.strip()) for n in m.group(1).split(",")]
    assert names == ["m0", "m1", "m2", "expo", "recip", "recip_range", "shift", "gain", "dfog", "fog", "d_lo", "d_hi",
                     "amax", "out_kind", "scan_e_off", "scan_curve", "print_off", "p_lo", "p_hi", "p_amax", "paper",
                     "paper2", "geo", "tile", "strength", "neutral0", "neutral1", "neutral2", "cam_corr",
                     "cam_corr_range"]


def test_core_holds_core_params_only():
    """`core` holds only the controls of the core; all other controls of the table are in modules."""
    mods = {m.id: m for m in load_modules(REPO / "modules")}
    legacy = {p.legacy.name for p in mods["core"].params.values() if p.legacy is not None}
    assert legacy == {"ev", "push", "contrast", "brightnessEv", "filtrationCc[0]", "filtrationCc[1]", "filtrationCc[2]",
                      "printerPoints[0]", "printerPoints[1]", "printerPoints[2]", "shadows", "strength"}
    in_modules = {p.legacy.name for mid, m in mods.items() if mid != "core"
                  for p in m.params.values() if p.legacy is not None}
    assert not legacy & in_modules


def test_budget_after_plan2():
    """Texture budget since Plan 2: in the core scene_tex and bindings 1–5, 8–10 and (since the depth map of the scene)
    18, the module textures in the budget. Since Plan 5b, task 2: the nine module textures stay; the depth map took
    the last free slot."""
    from nlglab.modules_schema import MODULE_TEXTURE_SLOTS

    mods = load_modules(REPO / "modules")
    textures = [f"{m.id}.{t.name}" for m in mods for t in m.textures]
    assert {"scene_optics.light", "halation.halo", "graduated.a_lut", "multi_exposure.sum", "light_leak.leak",
            "sabattier_film.mackie", "adjacency.blurred", "dodge.ev", "sabattier_paper.mackie"} <= set(textures)
    assert CORE_TEXTURES == 10 and TEXTURE_BUDGET == 19
    assert CORE_TEXTURES + len(textures) <= TEXTURE_BUDGET
    assert _core_nullptr_bindings() == tuple(sorted(MODULE_TEXTURE_SLOTS))
    h = (REPO / "engine" / "src" / "film" / "gen" / "module_uniforms.h").read_text(encoding="utf-8")
    count = re.search(r"kFilmTextureCount = (\d+);", h)
    assert count and int(count.group(1)) == CORE_TEXTURES + len(textures)


# --- Plan 3, task 2: baked values, lab values and blocks -----------------------------------------------------------

def _baked(path: str, default=0.5, **extra) -> dict:
    """Parameter art: baked with pack.path."""
    d = {"kind": "number", "art": "baked", "default": default, "range": [0, 1],
         "help": {"de": f"Hilfe {path}", "en": f"Help {path}"},
         "pack": {"path": path}}
    d.update(extra)
    return d


def _bake_module(root: Path, name: str, bake: dict | None = None, params: dict | None = None, *, cpp: bool = True,
                 lab: bool = True, **over) -> Path:
    """Pure bake module (without hooks, without stage.glsl) with engine.cpp and lab.py."""
    bake = {"site": "exposure", "out": {"angle_deg": 1}, "writes": [], "engine": True} if bake is None else bake
    params = {"angle_deg": _baked("angleDeg")} if params is None else params
    over.setdefault("plugin", name.replace("_", "-"))
    if over["plugin"] is None:
        del over["plugin"]
    m = make(root, name, glsl=False, hooks={}, bake=bake, params=params, **over)
    if cpp:
        (m / "engine.cpp").write_text(f"bool bake_from_pack_{name}(const BakeContext&, const json::Value&, "
                                      f"ModuleBakeOut&, std::string&) {{ return true; }}\n", encoding="utf-8")
    if lab:
        (m / "lab.py").write_text("PLUGIN = object\n\n\ndef bake_from_pack(ctx, values, out):\n    pass\n",
                                  encoding="utf-8")
    return m


def _scene_optics(root: Path) -> Path:
    return make(root, "scene_optics", glsl=False, hooks={}, prepass="SceneOptics", params={})


def _fails(root: Path, *parts: str) -> str:
    with pytest.raises(ModuleError) as e:
        load_modules(root)
    msg = str(e.value)
    for p in parts:
        assert p in msg, msg
    return msg


def test_baked_param_needs_pack_path(tmp_path):
    p = _baked("angleDeg")
    del p["pack"]
    _bake_module(tmp_path, "alpha", params={"angle_deg": p})
    _fails(tmp_path, "module.yaml", "params.angle_deg.pack", "required")


def test_lab_param_needs_pack_path(tmp_path):
    _bake_module(tmp_path, "alpha", params={"angle_deg": {"kind": "number", "art": "lab", "default": 0.5}})
    _fails(tmp_path, "params.angle_deg.pack")


def test_pack_path_unique_per_module(tmp_path):
    _bake_module(tmp_path, "alpha", params={"a": _baked("x"), "b": _baked("x")})
    _fails(tmp_path, "params.b.pack.path", "'x'")


def test_pack_path_may_not_nest_under_leaf(tmp_path):
    _bake_module(tmp_path, "alpha", params={"a": _baked("x"), "b": _baked("x.red")})
    _fails(tmp_path, "params.b.pack.path", "'x'")


def test_plugin_unique_across_modules(tmp_path):
    _bake_module(tmp_path, "alpha", plugin="leak")
    _bake_module(tmp_path, "beta", plugin="leak", bake={"site": "film", "out": {}, "writes": [], "engine": True})
    _fails(tmp_path, "beta", "'plugin'", "leak", "alpha")


def test_pack_needs_plugin(tmp_path):
    _bake_module(tmp_path, "alpha", plugin=None)
    _fails(tmp_path, "'plugin'", "alpha")


def _live_legacy(**extra) -> dict:
    d = {"kind": "number", "art": "live", "default": 1.0, "range": [0, 2],
         "legacy": {"name": "halation", "c_field": "halation", "p_field": "halation"}}
    d.update(extra)
    return d


def test_relative_only_on_live_legacy(tmp_path):
    # allowed: live with legacy
    make(tmp_path, "alpha", plugin="halation",
         params={"strength": _live_legacy(pack={"path": "amount", "relative": True})})
    (m,) = load_modules(tmp_path)
    assert m.params["strength"].pack.relative and m.params["strength"].pack.path == "amount"
    # forbidden: baked
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "beta", params={"angle_deg": _baked("angleDeg", pack={"path": "angleDeg",
                                                                                "relative": True})})
    _fails(tmp_path, "params.angle_deg.pack.relative")
    # forbidden: live without legacy
    shutil.rmtree(tmp_path / "beta")
    make(tmp_path, "gamma", plugin="g", params={"x": {"kind": "number", "default": 0.5,
                                                     "pack": {"path": "x", "relative": True}}})
    _fails(tmp_path, "params.x.pack.relative", "legacy")


def test_selectable_needs_plugin_and_role(tmp_path):
    _bake_module(tmp_path, "alpha", selectable=True, creative_role="filter", plugin=None)
    _fails(tmp_path, "'plugin'", "selectable")
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", selectable=True)
    _fails(tmp_path, "'creative_role'", "selectable")
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", selectable=True, creative_role="paint")
    _fails(tmp_path, "'creative_role'", "paint")
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", bake={"site": "film", "out": {"angle_deg": 1}, "writes": [], "engine": True},
                 selectable=True, creative_role="filter", exclusive="sabattier")
    (m,) = load_modules(tmp_path)
    assert (m.selectable, m.plugin, m.creative_role, m.exclusive) == (True, "alpha", "filter", "sabattier")


def test_role_without_selectable_rejected(tmp_path):
    _bake_module(tmp_path, "alpha", creative_role="filter")
    _fails(tmp_path, "'creative_role'", "selectable")


def test_exclusive_only_on_selectable(tmp_path):
    _bake_module(tmp_path, "alpha", exclusive="sabattier")
    _fails(tmp_path, "'exclusive'", "selectable")


# Schema of a toy list (Plan 5b, task 6): mode required choice, pts optional with 0 … 1 points, x required number.
# make() writes the module.yaml with sorted keys, so the fields are in this order. The same
# cases are checked by pack_list_schema_generic (engine) and ModuleValueCheckTest.genericListSchema (app).
PLAY_ITEMS = {"max": 2, "noun": "mark", "noun_plural": "marks", "fields": {
    "x": {"kind": "number", "range": [-1.5, 2.25]},
    "mode": {"kind": "enum", "choices": ["a", "b"]},
    "pts": {"kind": "points", "min": 0, "max": 1, "range": [0.0, 1.0], "unit": "px", "optional": True},
}}


def _list_param(**extra) -> dict:
    d = {"kind": "list", "art": "baked", "default": [], "pack": {"path": "marks"}, "items": PLAY_ITEMS}
    d.update(extra)
    return {k: v for k, v in d.items() if v is not None}


# Lists only in selectable modules (review task 6): fields that a toy module needs for it
LIST_OWNER = {"selectable": True, "creative_role": "filter"}


def test_list_kind_only_baked(tmp_path):
    """kind: list only for art: baked (not live, not lab) and with a list as the default."""
    _bake_module(tmp_path, "alpha", params={"marks": _list_param()}, **LIST_OWNER)
    (m,) = load_modules(tmp_path)
    assert m.params["marks"].kind == "list" and m.params["marks"].default == []
    for art in ("live", "lab"):
        shutil.rmtree(tmp_path / "alpha")
        _bake_module(tmp_path, "alpha", params={"marks": _list_param(art=art)}, **LIST_OWNER)
        _fails(tmp_path, "params.marks.kind", "list", f"art: {art}")
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", params={"marks": _list_param(default=0.5)}, **LIST_OWNER)
    _fails(tmp_path, "params.marks.default", "list")


def test_optional_allows_null_default(tmp_path):
    _bake_module(tmp_path, "alpha", params={"shutter_s": _baked("shutterS", default=None)})
    _fails(tmp_path, "params.shutter_s.default")
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", params={"shutter_s": _baked("shutterS", default=None, optional=True)})
    (m,) = load_modules(tmp_path)
    assert m.params["shutter_s"].optional and m.params["shutter_s"].default is None


def test_bake_fields_parsed(tmp_path):
    _scene_optics(tmp_path)
    _bake_module(tmp_path, "alpha", bake={"site": "output", "out": {"a": 1, "b": 3},
                                          "writes": ["leak", "scene_ops"], "engine": True})
    m = {x.id: x for x in load_modules(tmp_path)}["alpha"]
    assert m.bake.site == "output" and m.bake.out == {"a": 1, "b": 3}
    assert m.bake.writes == ("leak", "scene_ops") and m.bake.engine
    shutil.rmtree(tmp_path / "alpha")
    # defaults; engine: false only for selectable modules (Plan 5b, task 2)
    _bake_module(tmp_path, "alpha", bake={"site": "exposure"}, selectable=True, creative_role="filter")
    m = {x.id: x for x in load_modules(tmp_path)}["alpha"]
    assert (m.bake.out, m.bake.writes, m.bake.engine) == ({}, (), False)
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", bake={"site": "print"})
    _fails(tmp_path, "'bake.site'", "print")


def test_bake_engine_needs_cpp_fn(tmp_path):
    m = _bake_module(tmp_path, "alpha", cpp=False)
    with pytest.raises(ModuleError) as e:
        _gen().write_module_registry_cpp(load_modules(tmp_path))
    assert "bake_from_pack_alpha" in str(e.value) and "engine.cpp" in str(e.value)
    # engine: false needs no C++ function (selectable only, Plan 5b, task 2)
    _yaml_update(m, bake={"site": "exposure", "out": {}, "writes": [], "engine": False}, selectable=True,
                 creative_role="filter", variants=[])
    reg = _gen().write_module_registry_cpp(load_modules(tmp_path))
    assert "BakeSite::Exposure" in reg and "bake_from_pack_alpha" not in reg


def test_film_bake_needs_engine(tmp_path):
    """Plan 5b, task 1: A non-selectable module bakes on every bake, also in the app; it therefore needs
    bake.engine: true, at every bake site (review task 1). Selectable modules may have engine: false."""
    for site in ("film", "exposure", "output"):
        _bake_module(tmp_path, "alpha", bake={"site": site, "out": {"angle_deg": 1}, "writes": [], "engine": False})
        _fails(tmp_path, "'bake.engine'", "alpha", site)
        shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", bake={"site": "film", "out": {"angle_deg": 1}, "writes": [], "engine": True})
    assert [m.id for m in load_modules(tmp_path)] == ["alpha"]
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", selectable=True, creative_role="filter",
                 bake={"site": "film", "out": {"angle_deg": 1}, "writes": [], "engine": False})
    assert [m.id for m in load_modules(tmp_path)] == ["alpha"]


def test_bake_needs_lab_fn(tmp_path):
    m = _bake_module(tmp_path, "alpha")
    (m / "lab.py").write_text("PLUGIN = object\n", encoding="utf-8")
    with pytest.raises(ModuleError) as e:
        _gen().write_lab_registry(load_modules(tmp_path))
    assert "bake_from_pack" in str(e.value) and "lab.py" in str(e.value) and "alpha" in str(e.value)
    (m / "lab.py").unlink()
    with pytest.raises(ModuleError, match="lab.py"):
        _gen().write_lab_registry(load_modules(tmp_path))


def test_plugin_needs_plugin_class_in_lab(tmp_path):
    m = _bake_module(tmp_path, "alpha")
    (m / "lab.py").write_text("def bake_from_pack(ctx, values, out):\n    pass\n", encoding="utf-8")
    with pytest.raises(ModuleError) as e:
        _gen().write_lab_registry(load_modules(tmp_path))
    assert "PLUGIN" in str(e.value) and "alpha" in str(e.value)


@pytest.mark.parametrize("table", ["a_lut", "a_reach", "d_curves", "b_lut", "recip", "c_lut", "print_curves",
                                   "neutral_curves"])
def test_bake_writes_core_table_rejected(tmp_path, table):
    _bake_module(tmp_path, "alpha", bake={"site": "film", "writes": [table], "engine": True})
    _fails(tmp_path, "'bake.writes'", table, "core")


def test_bake_writes_twice_rejected(tmp_path):
    _bake_module(tmp_path, "alpha", bake={"site": "film", "writes": ["leak"], "engine": True})
    _bake_module(tmp_path, "beta", bake={"site": "film", "writes": ["leak"], "engine": True})
    _fails(tmp_path, "'bake.writes'", "leak", "alpha", "beta")


def test_bake_writes_shared_tables_twice_allowed(tmp_path):
    _scene_optics(tmp_path)
    for name in ("alpha", "beta"):
        _bake_module(tmp_path, name, bake={"site": "output", "writes": ["paper_view", "scene_ops"], "engine": True})
    assert len(load_modules(tmp_path)) == 3


def test_scene_ops_writer_needs_scene_optics(tmp_path):
    _bake_module(tmp_path, "glow", bake={"site": "exposure", "writes": ["scene_ops"], "engine": True})
    _fails(tmp_path, "scene_ops", "scene_optics")
    _scene_optics(tmp_path)
    assert {m.id for m in load_modules(tmp_path)} == {"glow", "scene_optics"}


def test_bake_only_module_needs_no_stage_glsl(tmp_path):
    _bake_module(tmp_path, "alpha")
    (m,) = load_modules(tmp_path)
    assert not m.hooks and m.uniforms == 0 and m.bake is not None and not (m.path / "stage.glsl").exists()


def test_bake_only_module_needs_zero_uniforms(tmp_path):
    _bake_module(tmp_path, "alpha", uniforms=1)
    _fails(tmp_path, "'uniforms'", "alpha")


def test_bake_only_module_emits_no_glsl(tmp_path):
    gen = _gen()
    plain = tmp_path / "plain"
    _play_module(plain, "beta", {"exposure.light": 10}, uniforms=3)
    with_bake = tmp_path / "with_bake"
    _play_module(with_bake, "beta", {"exposure.light": 10}, uniforms=3)
    _bake_module(with_bake, "alpha")
    a, b = load_modules(plain), load_modules(with_bake)
    assert [m.id for m in b] == ["beta", "alpha"]
    for fn in (gen.write_module_uniforms_glsl, gen.write_module_decls_glsl, gen.write_module_hooks_glsl):
        assert fn(a) == fn(b)
        assert "alpha" not in fn(b)


def test_hookless_module_without_bake_or_prepass_rejected(tmp_path):
    make(tmp_path, "alpha", glsl=False, hooks={})
    _fails(tmp_path, "'hooks'", "alpha", "bake")


def test_plugin_schema_nests_dotted_paths(tmp_path):
    from nlglab.modules_schema import plugin_schema
    from nlglab.plugins.base import Param, iter_params

    _bake_module(tmp_path, "alpha", params={
        "radius_um": _baked("radiusUm", default=20.0, range=[0, 100], unit="µm", level="expert"),
        "strength_red": _baked("strength.red", default=0.2),
        "strength_green": _baked("strength.green", default=0.3),
        "mode": {"kind": "enum", "art": "lab", "default": "soft", "choices": ["soft", "hard"],
                 "help": {"de": "Art"}, "pack": {"path": "mode"}},
        "shutter_s": _baked("shutterS", default=None, optional=True),
        "live_only": {"kind": "number", "default": 0.5, "range": [0, 1]},  # without pack: not in the plugin
    })
    # make writes the keys sorted; here the order of the YAML file applies
    yml = tmp_path / "alpha" / "module.yaml"
    d = yaml.safe_load(yml.read_text(encoding="utf-8"))
    order = ["radius_um", "strength_red", "strength_green", "mode", "shutter_s", "live_only"]
    d["params"] = {k: d["params"][k] for k in order}
    yml.write_text(yaml.safe_dump(d, sort_keys=False, allow_unicode=True), encoding="utf-8")
    schema = plugin_schema("alpha", root=tmp_path)
    assert list(schema) == ["radiusUm", "strength", "mode", "shutterS"]
    assert schema["radiusUm"] == Param("number", 20.0, unit="µm", range=(0.0, 100.0), level="expert",
                                       doc="Hilfe radiusUm")
    assert schema["strength"].kind == "object" and list(schema["strength"].fields) == ["red", "green"]
    assert schema["strength"].fields["red"] == Param("number", 0.2, range=(0.0, 1.0), doc="Hilfe strength.red")
    assert schema["mode"] == Param("enum", "soft", choices=("soft", "hard"), doc="Art")
    assert schema["shutterS"].optional and schema["shutterS"].default is None
    assert [p for p, _ in iter_params(schema)] == ["radiusUm", "strength.red", "strength.green", "mode", "shutterS"]


def test_pack_key_and_device_strings(tmp_path):
    from nlglab.modules_schema import device, pack_key

    make(tmp_path, "halation", plugin="halation", params={
        "strength": _live_legacy(pack={"path": "amount", "relative": True}),
        "radius_um": _baked("radiusUm"),
        "glow": {"kind": "number", "art": "lab", "default": 0.5, "pack": {"path": "glow.level"}},
        "plain": _live_legacy(legacy={"name": "plainLive", "c_field": "pl", "p_field": "pl"}),
    })
    (m,) = load_modules(tmp_path)
    assert pack_key(m, "strength") == "halation.amount" and pack_key(m, "glow") == "halation.glow.level"
    assert device(m, "strength") == "live:halation:rel"
    assert device(m, "plain") == "live:plainLive"
    assert device(m, "radius_um") == "bake" and device(m, "glow") == "lab"
    with pytest.raises(ModuleError, match="pack"):
        pack_key(m, "plain")


def test_device_strings():
    # Short form of the plan: live:<legacy.name>[:rel], bake, lab
    from nlglab.modules_schema import LegacyField, ModuleSpec, PackRef, ParamSpec, device

    lg = LegacyField("halation", "h", "h", 0)
    params = {"a": ParamSpec("number", "live", 1.0, legacy=lg, pack=PackRef("amount", True)),
              "b": ParamSpec("number", "baked", 1.0, pack=PackRef("radiusUm")),
              "c": ParamSpec("number", "lab", 1.0, pack=PackRef("x"))}
    m = ModuleSpec("halation", 1, "exposure", {}, params, "same", [], None, [], False, Path("."), plugin="halation")
    assert [device(m, n) for n in "abc"] == ["live:halation:rel", "bake", "lab"]


# Indices of kModule_<id> before Plan 3 (module_uniforms.h at a8092859); they must not change
_MODULE_INDICES_PLAN2 = [
    "scene_optics", "misregister", "fringe", "lateral_ca", "vignette", "graduated", "multi_exposure", "light_leak",
    "halation", "sabattier_film", "crossover", "adjacency", "grain", "dodge", "sabattier_paper", "highlights",
    "split_tone", "matte", "aging", "paper_texture", "dust"]


def _subsequence(part: list, whole: list) -> bool:
    """part is in whole in the same order (other entries may be in between, e.g. new modules)."""
    it = iter(whole)
    return all(x in it for x in part)


def _has_entries(actual: dict, planned: dict) -> bool:
    """actual contains all entries of planned with the same value (further entries of new modules allowed)."""
    return all(k in actual and actual[k] == v for k, v in planned.items())


def _live_count() -> int:
    """Number of live controls of all modules in the repo (grows with every new module)."""
    return sum(p.art == "live" for m in load_modules(REPO / "modules") for p in m.params.values())


def test_module_ids_cover_all_modules():
    import re

    mods = load_modules(REPO / "modules")
    gen = _gen()
    h = gen.write_module_ids_h(mods)
    ids = re.findall(r"inline constexpr int kModule_(\w+) = (\d+);", h)
    # Modules only in the lab (lab_only) have no index in the engine
    assert [i for i, _ in ids] == [m.id for m in mods if m.id != "core" and not m.lab_only]
    assert [int(n) for _, n in ids] == list(range(len(ids)))
    # The modules from Plan 2 keep their order; new modules may slot in between (by stage)
    assert _subsequence(_MODULE_INDICES_PLAN2, [i for i, _ in ids])
    assert f"inline constexpr int kModuleCount = {len(ids)};" in h
    u = gen.write_module_uniforms_h(mods)
    assert '#include "film/gen/module_ids.h"' in u and "kModule_" not in u and "kModuleCount" not in u
    assert (REPO / "engine/src/film/gen/module_ids.h").read_text(encoding="utf-8") == h
    reg = gen.write_module_registry_cpp(mods)
    rows = re.findall(r'^    \{"(\w+)", \d+, \d+, ', reg, re.M)
    assert rows == [i for i, _ in ids]


def test_module_ids_put_hookless_modules_last(tmp_path):
    _bake_module(tmp_path, "alpha")
    _play_module(tmp_path, "beta", {"exposure.light": 10}, uniforms=3)
    mods = load_modules(tmp_path)
    gen = _gen()
    h = gen.write_module_ids_h(mods)
    assert "kModule_beta = 0;" in h and "kModule_alpha = 1;" in h and "kModuleCount = 2;" in h
    reg = gen.write_module_registry_cpp(mods)
    # module_table has one entry per kModule_<id>; without uniforms: 0 vec4 and no pack function
    assert reg.index('{"beta", 0, 3, &pack_beta, false, nullptr}') < reg.index('{"alpha", 0, 0, nullptr, false, "alpha"}')
    body = reg[reg.index("void pack_modules("):]
    assert "void pack_alpha(" not in reg and "&pack_alpha" not in reg and "pack_beta(s, frame, u.beta);" in body


def test_baked_offsets_contiguous(tmp_path):
    _bake_module(tmp_path, "alpha", bake={"site": "film", "out": {"angle_deg": 1, "tint": 3, "w": 2},
                                          "engine": True})
    _bake_module(tmp_path, "beta", bake={"site": "exposure", "out": {}, "engine": True})
    gen = _gen()
    mods = load_modules(tmp_path)
    h = gen.write_module_ids_h(mods)
    assert "inline constexpr int kBaked_alpha_angle_deg = 0;" in h
    assert "inline constexpr int kBaked_alpha_tint = 1;" in h
    assert "inline constexpr int kBaked_alpha_w = 4;" in h
    assert "inline constexpr int kBakedSize_alpha = 6;" in h
    assert "inline constexpr int kBakedSize_beta = 0;" in h
    reg = gen.write_module_registry_cpp(mods)
    assert '{"angle_deg", 0, 1}, {"tint", 1, 3}, {"w", 4, 2}' in reg
    # not selectable: no default values (defaults nullptr)
    assert ('{kModule_alpha, "alpha", "alpha", BakeSite::Film, nullptr, kBakeOut_alpha, 3, nullptr, 0, '
            '&bake_from_pack_alpha,\n     nullptr},') in reg
    assert ('{kModule_beta, "beta", "beta", BakeSite::Exposure, nullptr, nullptr, 0, nullptr, 0, '
            '&bake_from_pack_beta,\n     nullptr},') in reg
    assert ("bool bake_from_pack_alpha(const BakeContext&, const json::Value&, ModuleBakeOut&, std::string&);"
            in reg)


def test_bake_out_name_must_be_identifier(tmp_path):
    _bake_module(tmp_path, "alpha", bake={"site": "film", "out": {"Angle": 1}, "engine": True})
    _fails(tmp_path, "'bake.out.Angle'")
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", bake={"site": "film", "out": {"angle": 0}, "engine": True})
    _fails(tmp_path, "'bake.out.angle'")


def test_bake_table_in_registry(tmp_path):
    _bake_module(tmp_path, "toning", selectable=True, creative_role="darkroom", exclusive="paper",
                 bake={"site": "output", "out": {"tone": 3}, "writes": ["paper_view"], "engine": True})
    reg = _gen().write_module_registry_cpp(load_modules(tmp_path))
    assert 'const char* const kBakeWrites_toning[] = {"paper_view"};' in reg
    # selectable: default values as JSON (module_defaults), nested by pack.path
    assert ('{kModule_toning, "toning", "toning", BakeSite::Output, "paper", kBakeOut_toning, 1, '
            'kBakeWrites_toning, 1, &bake_from_pack_toning,\n     R"json({"angleDeg":0.5})json"},') in reg
    assert '{"toning", 0, 0, nullptr, true, "toning"},' in reg
    assert '#include "film/module_bake.h"' in reg


def test_bake_table_in_repo():
    # Plan 3, tasks 5, 6 and 8: graduated, multi_exposure, light_leak and the light sources bake at the site exposure,
    # dodge and toning at the site output (bake_from_pack_<id> in engine.cpp; without exclusion group)
    reg = (REPO / "engine/src/film/gen/module_registry.cpp").read_text(encoding="utf-8")
    body = reg[reg.index("const ModuleBakeInfo* module_bake_table(int* count) {"):]
    for mid, plugin, site in (("graduated", "graduated", "Exposure"), ("multi_exposure", "multi-exposure", "Exposure"),
                              ("light_leak", "light-leak", "Exposure"), ("dodge", "dodge-burn", "Output"),
                              ("glow", "glow", "Exposure"),
                              ("diffusion", "diffusion", "Exposure"), ("veil", "veil", "Exposure"),
                              ("toning", "toning", "Output")):
        assert f"bool bake_from_pack_{mid}(const BakeContext&, const json::Value&, ModuleBakeOut&, std::string&);" in reg
        assert f'{{kModule_{mid}, "{mid}", "{plugin}", BakeSite::{site}, nullptr, ' in reg
        assert f"&bake_from_pack_{mid}," in reg
    assert "sizeof(kBakes) / sizeof(kBakes[0])" in body
    # Plan 4b, task 2: default values of selectable modules (null for optional values, objects by pack.path)
    assert 'R"json({"evEach":-1.0,"shutterS":null,"intermittency":0.0})json"' in reg
    assert '"attenuation":{"green":0.35,"blue":0.12}})json"' in reg


def test_live_only_in_lab_params(tmp_path):
    _play_module(tmp_path, "beta", {"exposure.light": 10}, uniforms=1)
    _yaml_update(tmp_path / "beta", plugin="beta", params={
        "strength": {"kind": "number", "default": 0.5, "range": [0, 1],
                     "legacy": {"name": "beta", "c_field": "beta", "p_field": "beta_p"}},
        "radius_um": _baked("radiusUm"),
        "mode": {"kind": "enum", "art": "lab", "default": "a", "choices": ["a"], "pack": {"path": "mode"}},
    })
    (tmp_path / "beta" / "lab.py").write_text("PLUGIN = object\n\n\ndef exposure_light(v, ctx, u):\n    return v\n",
                                              encoding="utf-8")
    _bake_module(tmp_path, "alpha", params={"edge_ev": _baked("edgeEv")},
                 bake={"site": "output", "out": {"n": 1}, "writes": ["ev_tab"], "engine": True},
                 selectable=True, creative_role="darkroom", exclusive="dodge")
    mods = load_modules(tmp_path)
    gen = _gen()
    text = gen.write_lab_registry(mods)
    assert "PARAMS: dict[str, tuple[str, ...]] = {\"beta\": ('strength',)}" in text
    assert 'DEFAULTS: dict = {"beta.strength": 0.5}' in text
    assert "'beta_p': ('beta.strength',)," in text  # RETIRED_NAMES, only for the error message
    assert 'LAB: dict[str, ModuleType] = {"beta": _load("beta"), "alpha": _load("alpha")}' in text
    assert 'PLUGIN_MODULE: dict[str, str] = {"beta": "beta", "alpha": "alpha"}' in text
    assert '"output": [("alpha", LAB["alpha"].bake_from_pack)]' in text
    assert '"exposure": []' in text and '"film": []' in text
    assert 'BAKE_OUT: dict[str, dict[str, int]] = {"alpha": {"n": 1}}' in text
    assert "BAKE_WRITES: dict[str, tuple[str, ...]] = {\"alpha\": ('ev_tab',)}" in text
    assert 'SELECTABLE: dict[str, bool] = {"beta": False, "alpha": True}' in text
    assert "MODULE_DEFAULTS: dict[str, dict] = {\"alpha\": {'edgeEv': 0.5}}" in text
    assert 'EXCLUSIVE: dict[str, str] = {"alpha": "dodge"}' in text
    assert 'BAKE_SITE: dict[str, str] = {"alpha": "output"}' in text
    # the ID carries the class (nlg.op.<plugin>, nlg.mod.filter for the lens-attachment filter), checked against the field plugin
    assert 'PLUGIN_CLASSES: dict[str, type] = _plugin_classes({"beta": "beta", "alpha": "alpha"})' in text
    # set_module_param in C++: live only
    reg = gen.write_module_registry_cpp(mods)
    assert 'name == "beta.strength"' in reg and "radius_um" not in reg and "strokes" not in reg


def test_lab_registry_tables_in_repo():
    from nlglab.gen import modules as reg

    # Plan 3, task 4: halation, adjacency effects and grain bring their lab plugin (without bake); task 5: graduated filter
    # and light leak added, selectable and with bake at the site exposure; task 6: multiple exposure (exposure) and
    # dodge (output); task 7: Sabattier on film (film) and paper (output), exclusion group sabattier;
    # task 8: the pure bake modules light sources (exposure, scene_ops) and toning (output, paper_view); Plan 5b,
    # task 1: halation, adjacency effects and grain bake at the site film (film data in the module channel).
    # The tables are restricted to the modules from the start of Plan 3 to 4b and checked for equality (review 4b, M2):
    # new modules stay out, changed values of the old modules are caught.
    old = {"graduated", "multi_exposure", "light_leak", "halation", "sabattier_film", "adjacency", "grain", "dodge",
           "sabattier_paper", "diffusion", "glow", "toning", "veil"}

    def only_old(table: dict) -> dict:
        return {k: v for k, v in table.items() if k in old}

    assert {k: v for k, v in reg.PLUGIN_MODULE.items() if v in old} == {
        "diffusion": "diffusion", "glow": "glow", "veil": "veil", "graduated": "graduated",
        "multi-exposure": "multi_exposure", "light-leak": "light_leak", "halation": "halation",
        "second-exposure": "sabattier_film", "adjacency": "adjacency", "grain": "grain",
        "dodge-burn": "dodge", "second-exposure-paper": "sabattier_paper", "toning": "toning"}
    assert set(reg.PLUGIN_CLASSES) >= {"nlg.op.graduated", "nlg.op.multi-exposure", "nlg.op.light-leak",
                                       "nlg.op.halation", "nlg.op.second-exposure", "nlg.op.adjacency", "nlg.op.grain",
                                       "nlg.op.dodge-burn", "nlg.op.second-exposure-paper", "nlg.op.toning",
                                       "nlg.op.glow", "nlg.op.diffusion", "nlg.op.veil"}
    assert _subsequence([
        "graduated", "multi_exposure", "light_leak", "sabattier_film", "dodge", "sabattier_paper", "diffusion", "glow",
        "toning", "veil"], [mid for mid, sel in reg.SELECTABLE.items() if sel])
    mods = load_modules(REPO / "modules")
    engine = [m for m in mods if not m.lab_only]  # SELECTABLE: all modules of the engine except the core
    assert len(reg.SELECTABLE) == len(engine) - 1 >= 25 and "core" not in reg.SELECTABLE
    # empty lists are dropped: a new bake site with only new modules does not break the comparison
    bakes = {site: ids for site, fns in reg.BAKES.items() if (ids := [mid for mid, _ in fns if mid in old])}
    assert bakes == {"exposure": ["graduated", "multi_exposure", "light_leak", "diffusion", "glow", "veil"],
                     "film": ["halation", "sabattier_film", "adjacency", "grain"],
                     "output": ["dodge", "sabattier_paper", "toning"]}
    assert only_old(reg.BAKE_OUT) == {
        "graduated": {"angle_deg": 1, "offset_mm": 1, "width_mm": 1, "soft": 1, "reverse": 1},
        "multi_exposure": {"ev_each": 1, "intermittency": 1, "shutter_s": 1}, "light_leak": {},
        "halation": {"amount": 1, "radius_um": 1, "strength": 3},
        "sabattier_film": {"p": 1, "q": 1, "h2": 3, "mackie": 1, "mackie_um": 1},
        "adjacency": {"amount": 3, "radius_um": 3},
        "grain": {"strength": 1, "animate": 1, "monochrome": 1, "layer_dmax": 6, "layer_mass": 6, "n": 1,
                  "clump_um": 1, "cloud_um": 1, "size_factor": 1, "split": 3, "reversal": 1, "shared": 1,
                  "layer_share": 1},
        "dodge": {}, "sabattier_paper": {"p": 1, "q": 1, "flash": 4, "t": 2, "mackie": 1, "mackie_um": 1},
        "diffusion": {}, "glow": {}, "toning": {}, "veil": {}}
    assert only_old(reg.BAKE_WRITES) == {
        "graduated": ("a_lut_grad",), "multi_exposure": (), "light_leak": ("leak",), "halation": (),
        "sabattier_film": (), "adjacency": (), "grain": (), "dodge": ("print_ev",), "sabattier_paper": (),
        "diffusion": ("scene_ops",), "glow": ("scene_ops",), "toning": ("paper_view",), "veil": ("scene_ops",)}
    assert only_old(reg.EXCLUSIVE) == {"sabattier_film": "sabattier", "sabattier_paper": "sabattier"}
    assert only_old(reg.BAKE_SITE) == {
        "graduated": "exposure", "multi_exposure": "exposure", "light_leak": "exposure", "halation": "film",
        "sabattier_film": "film", "adjacency": "film", "grain": "film", "dodge": "output", "sabattier_paper": "output",
        "diffusion": "exposure", "glow": "exposure", "toning": "output", "veil": "exposure"}
    # LAB: all modules with lab.py (hooks, baking or lab plugin)
    assert set(reg.LAB) == {m.id for m in load_modules(REPO / "modules") if (m.path / "lab.py").is_file()}


def test_real_bake_only_modules_load():
    # Plan 3, task 8: toning and the three light sources are pure bake modules without stage.glsl, hooks, uniforms and
    # textures; they come after the modules with hooks and appear in no GLSL output
    mods = load_modules(REPO / "modules")
    assert len(mods) >= 26  # state at the start, new modules are added
    ids = [m.id for m in mods]
    bake_only = {"toning", "glow", "diffusion", "veil"}
    # Modules without hooks (including the four) come after all modules with hooks
    without_hooks = [i for i, m in enumerate(mods) if not m.hooks and m.id != "core"]
    assert bake_only <= {mods[i].id for i in without_hooks}
    assert without_hooks == list(range(len(mods) - len(without_hooks), len(mods)))
    gen = _gen()
    glsl = [fn(mods) for fn in (gen.write_module_uniforms_glsl, gen.write_module_decls_glsl,
                                gen.write_module_hooks_glsl)]
    for m in mods:
        if m.id not in bake_only:
            continue
        assert not m.hooks and m.uniforms == 0 and not m.textures and m.prepass is None
        assert not (m.path / "stage.glsl").exists() and (m.path / "engine.cpp").is_file()
        assert m.selectable and m.bake.engine and m.bake.out == {}
        assert all(p.art == "baked" and p.pack is not None for p in m.params.values())
        # Identifiers and source paths only: comments may use the module name as a plain word ("split toning")
        assert not any(re.search(rf"\bmod_{m.id}\b|modules/{m.id}\b|\b{m.id}_\w", text) for text in glsl), m.id
    by_id = {m.id: m for m in mods}
    toning = by_id["toning"]
    assert (toning.stage, toning.plugin, toning.creative_role) == ("print", "toning", "darkroom")
    assert list(by_id["toning"].bake.writes) == ["paper_view"] and by_id["toning"].bake.site == "output"
    for mid, role in (("glow", "lens"), ("diffusion", "filter"), ("veil", "lens")):
        m = by_id[mid]
        assert (m.stage, m.plugin, m.creative_role) == ("scene", mid, role)
        assert list(m.bake.writes) == ["scene_ops"] and m.bake.site == "exposure"
    assert list(by_id["toning"].params) == ["toner", "strength", "bleach"]
    assert list(by_id["glow"].params) == ["amount", "radius_um", "f_number_ref"]
    assert list(by_id["diffusion"].params) == ["strength", "radius_um", "tail", "levels", "focal_length_mm"]
    assert list(by_id["veil"].params) == ["amount", "radius_um"]
    # The modules with hooks from Plan 2 keep their order, the four new ones follow
    assert _subsequence(_MODULE_INDICES_PLAN2, ids)


# --- Plan 3, task 2, fix round 1 -----------------------------------------------------------------------------------

def test_optional_only_on_baked_or_lab(tmp_path):
    # A live control needs a number (control table, DEFAULTS, uniforms); null would crash there
    make(tmp_path, "alpha", params={"x": {"kind": "number", "default": None, "optional": True}})
    _fails(tmp_path, "params.x.optional", "art: baked or lab")
    shutil.rmtree(tmp_path / "alpha")
    make(tmp_path, "alpha", params={"x": {"kind": "number", "default": 0.5, "optional": True}})
    _fails(tmp_path, "params.x.optional")


def test_live_null_default_never_reaches_settings_fields(tmp_path):
    make(tmp_path, "alpha", params={"x": _live_legacy(default=None, optional=True)})
    with pytest.raises(ModuleError, match="optional"):
        _gen().write_settings_fields(load_modules(tmp_path))


def test_legacy_only_on_live(tmp_path):
    _bake_module(tmp_path, "alpha", params={"x": _baked("x", legacy={"name": "x", "c_field": "x", "p_field": "x"})})
    _fails(tmp_path, "params.x.legacy", "art: live")


def test_exclusive_needs_bake(tmp_path):
    make(tmp_path, "alpha", selectable=True, plugin="alpha", creative_role="filter", exclusive="paper")
    _fails(tmp_path, "'exclusive'", "bake", "alpha")


def test_selectable_needs_bake(tmp_path):
    make(tmp_path, "alpha", selectable=True, plugin="alpha", creative_role="filter")
    _fails(tmp_path, "'bake'", "required for selectable", "alpha")


def test_creative_plugins_only_selectable_with_bake():
    from nlglab.gen.modules import PLUGIN_MODULE
    from nlglab.modules_schema import module_spec
    from nlglab.pack_creative import creative_plugins

    plugins = creative_plugins()
    assert plugins and all(module_spec(m).selectable and module_spec(m).bake is not None for m, _ in plugins.values())
    assert {"halation", "adjacency", "grain"} <= set(PLUGIN_MODULE) - set(plugins)


def test_exclusive_empty_rejected(tmp_path):
    _bake_module(tmp_path, "alpha", selectable=True, creative_role="filter", exclusive="")
    _fails(tmp_path, "'exclusive'", "group name")


def test_bake_only_module_without_live_legacy_params(tmp_path):
    _bake_module(tmp_path, "alpha", params={"angle_deg": _baked("angleDeg"), "strength": _live_legacy()})
    _fails(tmp_path, "params.strength.legacy", "bake module")


def test_bake_only_module_without_textures(tmp_path):
    _bake_module(tmp_path, "alpha", textures=[{"name": "lut", "source": "baked"}])
    _fails(tmp_path, "'textures'", "bake module")


def test_plugin_schema_list_default_is_copied(tmp_path):
    from nlglab.modules_schema import plugin_schema

    _bake_module(tmp_path, "dodge", params={"strokes": {
        "kind": "list", "art": "baked", "default": [{"x": 1.0}], "pack": {"path": "strokes"},
        "items": {"max": 4, "noun": "stroke", "noun_plural": "strokes",
                  "fields": {"x": {"kind": "number", "range": [0.0, 10.0]}}}}}, **LIST_OWNER)
    first = plugin_schema("dodge", root=tmp_path)
    first["strokes"].default.append({"x": 2.0})
    first["strokes"].default[0]["x"] = 9.0
    assert plugin_schema("dodge", root=tmp_path)["strokes"].default == [{"x": 1.0}]


@pytest.mark.parametrize("kind", ["vec3", "color"])
def test_pack_on_vec3_or_color_rejected(tmp_path, kind):
    # The lab plugin (plugins.base.Param) has no kind vec3/color; three numbers appear there as an object
    _bake_module(tmp_path, "alpha", params={"tint": {"kind": kind, "art": "baked", "default": [1, 1, 1],
                                                      "pack": {"path": "tint"}}})
    _fails(tmp_path, "params.tint.pack", kind, "strength.red")


def test_pack_path_must_be_camel_case(tmp_path):
    _bake_module(tmp_path, "alpha", params={"a": _baked("RadiusUm")})
    _fails(tmp_path, "params.a.pack.path")
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", params={"a": _baked("strength.Red")})
    _fails(tmp_path, "params.a.pack.path")


@pytest.mark.parametrize("core", ["film-exposure", "reciprocity", "develop", "dyes", "scan", "print", "paper-color",
                                  "paper-bw", "reflection", "projection", "neutral-view"])
def test_plugin_must_not_collide_with_core_plugins(tmp_path, core):
    _bake_module(tmp_path, "alpha", plugin=core)
    _fails(tmp_path, "'plugin'", core, "core plugin")


def test_core_plugins_exist_in_lab():
    # CORE_PLUGINS names real core plugins of the lab (nlg.op.<name>)
    from nlglab.modules_schema import CORE_PLUGINS
    from nlglab.plugins import REGISTRY

    missing = [n for n in CORE_PLUGINS if f"nlg.op.{n}" not in REGISTRY]
    assert not missing, missing


# --- Plan 4a, task 2: module core, variants, catalog and generator rules ---------------------------------------------

CATALOG_KT = REPO / "core/presets/src/main/kotlin/app/nlg/core/presets/gen/ModuleCatalog.kt"


def test_variant_ids_unique_and_not_module_ids(tmp_path):
    _bake_module(tmp_path, "alpha", selectable=True, creative_role="filter", variants=["eins", "zwei-2"])
    _bake_module(tmp_path, "beta", selectable=True, creative_role="filter", variants=["eins"])
    _fails(tmp_path, "'variants'", "eins", "alpha", "beta")
    _yaml_update(tmp_path / "beta", variants=["alpha"])
    _fails(tmp_path, "'variants'", "alpha", "module ID")
    for bad in ("Eins", "-x", "a_b", ""):
        _yaml_update(tmp_path / "beta", variants=[bad])
        _fails(tmp_path, "'variants'", "beta")
    _yaml_update(tmp_path / "beta", variants=["drei"])
    assert {m.id: m.variants for m in load_modules(tmp_path)} == {"alpha": ("eins", "zwei-2"), "beta": ("drei",)}
    # In the repo: every variant belongs to exactly one selectable module and is not a module ID
    mods = load_modules(REPO / "modules")
    ids = {m.id for m in mods}
    seen = [v for m in mods for v in m.variants]
    # 25 variants at the start of Plan 4a; new selectable modules bring their own (R56)
    assert len(seen) == len(set(seen)) >= 25 and not ids & set(seen)


def test_variants_only_on_selectable(tmp_path):
    _bake_module(tmp_path, "alpha", variants=[])
    _fails(tmp_path, "'variants'", "selectable", "alpha")
    _yaml_update(tmp_path / "alpha", selectable=True, creative_role="filter")
    d = yaml.safe_load((tmp_path / "alpha" / "module.yaml").read_text(encoding="utf-8"))
    del d["variants"]
    (tmp_path / "alpha" / "module.yaml").write_text(yaml.safe_dump(d), encoding="utf-8")
    _fails(tmp_path, "'variants'", "required", "alpha")
    _yaml_update(tmp_path / "alpha", variants=[])
    assert load_modules(tmp_path)[0].variants == ()
    assert all(bool(m.variants) == m.selectable for m in load_modules(REPO / "modules"))


def test_pack_plugin_only_in_core(tmp_path):
    from nlglab.modules_schema import device, pack_key

    _bake_module(tmp_path, "alpha", params={"a": _baked("amount", pack={"path": "amount", "plugin": "reciprocity"})})
    _fails(tmp_path, "params.a.pack.plugin", "stage: core", "alpha")
    shutil.rmtree(tmp_path / "alpha")
    amount = {"kind": "number", "art": "baked", "default": 1.0, "range": [0, 2],
              "pack": {"plugin": "halation", "path": "amount"}}
    make(tmp_path, "core", glsl=False, stage="core", hooks={}, params={"amount": amount})
    _fails(tmp_path, "params.amount.pack.plugin", "halation", "CORE_PLUGINS")
    amount["pack"] = {"path": "amount"}
    _yaml_update(tmp_path / "core", params={"amount": amount})
    _fails(tmp_path, "params.amount.pack.plugin", "required")
    amount["pack"] = {"plugin": "reciprocity", "path": "amount"}
    _yaml_update(tmp_path / "core", params={"amount": amount})
    (m,) = load_modules(tmp_path)
    assert pack_key(m, "amount") == "reciprocity.amount" and device(m, "amount") == "bake"
    # In the repo: the core baked value
    core = {m.id: m for m in load_modules(REPO / "modules")}["core"]
    p = core.params["reciprocity_amount"]
    assert (p.kind, p.art, p.default, p.range, p.level) == ("number", "baked", 1.0, (0.0, 2.0), "basic")
    assert pack_key(core, "reciprocity_amount") == "reciprocity.amount"


def test_core_ranges_from_preset_share():
    core = {m.id: m for m in load_modules(REPO / "modules")}["core"]
    want = {"ev": (-3.0, 3.0), "brightness_ev": (-6.0, 6.0)}
    want.update({f"filtration_cc_{i}": (-100.0, 100.0) for i in range(3)})
    want.update({f"printer_points_{i}": (-50.0, 50.0) for i in range(3)})
    assert {n: core.params[n].range for n in want} == want


def test_qualified_names_unique():
    from nlglab.modules_schema import qualified

    mods = load_modules(REPO / "modules")
    names = [qualified(m, n) for m in mods for n in m.params]
    assert len(names) == len(set(names)) == sum(len(m.params) for m in mods)
    assert all(qualified(m, n) == f"{m.id}.{n}" for m in mods for n in m.params)
    assert "core.brightness_ev" in names and "core.reciprocity_amount" in names


def test_catalog_kotlin_lists_all_params():
    import re

    from nlglab.modules_schema import qualified

    mods = load_modules(REPO / "modules")
    text = _gen().write_module_catalog_kt(mods)
    assert text == CATALOG_KT.read_text(encoding="utf-8")
    assert "package app.nlg.core.presets.gen" in text and "_legacy" not in text
    order = ["core"] + [m.id for m in mods if m.id != "core" and not m.lab_only]  # without lab-only modules
    assert re.findall(r'ModuleInfo\("([a-z0-9_]+)"', text) == order
    by_id = {m.id: m for m in mods}
    want = [qualified(by_id[i], n) for i in order for n in by_id[i].params]
    assert re.findall(r'ParamInfo\("([a-z0-9_.]+)"', text) == want
    for m in mods:  # variants per module are in the catalog
        if m.variants:
            assert "listOf(" + ", ".join(f'"{v}"' for v in m.variants) + ")" in text, m.id
    assert '"filtrationCc[0]"' in text and '"reciprocity.amount"' in text


def test_catalog_pack_keys_match_schema():
    import json

    from nlglab.modules_schema import pack_key
    from nlglab.pack_adjust import CORE_DEVICE

    packs = REPO / "core/presets/src/main/assets/packs"
    schema = json.loads((packs / "schema.json").read_text(encoding="utf-8"))
    assert schema["formatVersion"] == 2
    creative = json.loads((packs / "creative.json").read_text(encoding="utf-8"))
    creative_plugin = {e["module"]: e["plugin"] for e in creative["modules"]}
    text = CATALOG_KT.read_text(encoding="utf-8")
    checked = 0
    for m in load_modules(REPO / "modules"):
        if m.lab_only:  # not in the catalog and not in the pack
            assert f'ModuleInfo("{m.id}"' not in text and m.id not in schema["modules"], m.id
            continue
        for n, p in m.params.items():
            if p.pack is None:
                continue
            key = pack_key(m, n)
            if m.stage == "core":
                assert key in CORE_DEVICE, key
                # baked value of the core exactly when the control has art: baked (reciprocity.amount)
                assert (CORE_DEVICE[key] == "bake") == (p.art == "baked"), key
            elif m.id in schema["modules"]:
                entry = schema["modules"][m.id]
                (doc,) = [d for d in entry["params"] if d["name"] == n]
                assert key == f"{entry['plugin']}.{doc['path']}", key
            else:
                assert m.selectable, m.id
                assert key.split(".", 1)[0] == creative_plugin[m.id], key
            assert f'packKey = "{key}"' in text, key
            checked += 1
    assert checked > 60


def test_core_module_renamed():
    assert not (REPO / "modules" / "_legacy").exists() and (REPO / "modules" / "core" / "module.yaml").is_file()
    for f in (REPO / "modules").rglob("*"):
        if f.is_file() and f.suffix in (".yaml", ".py", ".glsl", ".cpp", ".md"):
            assert "_legacy" not in f.read_text(encoding="utf-8"), f
    mods = load_modules(REPO / "modules")
    for rel, text in _gen().render_all(mods).items():
        assert "_legacy" not in text, rel


def test_core_reads_not_hook_names(tmp_path, monkeypatch):
    import nlglab.modules_schema as ms

    assert not set(ms.CORE_READS) & set(ms.HOOKS)
    assert "scene.lens_light" in ms.CORE_READS and "print.paper_params" in ms.CORE_READS
    assert "scene.light" not in ms.CORE_READS and "print.paper" not in ms.CORE_READS
    make(tmp_path, "core", glsl=False, stage="core", hooks={})
    monkeypatch.setitem(ms.CORE_READS, "print.ev", ("f.zzz",))
    _fails(tmp_path, "print.ev", "hook")


def test_reads_old_core_names_rejected(tmp_path):
    # f.paper (paper data of the core) with the old name print.paper: that is now the hook, not the core data
    body = "float alpha_k() { return f.paper.x; }\n"
    _stage_module(tmp_path, "alpha", "aging", {"aging.color": 10}, body=body, reads=["print.paper"])
    _fails(tmp_path, "print.paper_params", "alpha")
    shutil.rmtree(tmp_path / "alpha")
    # Without a hook reference (own hook before print.paper): the hint names the new read name
    _stage_module(tmp_path, "alpha", "exposure", {"exposure.light": 10}, reads=["print.paper"])
    _fails(tmp_path, "print.paper_params", "alpha")
    shutil.rmtree(tmp_path / "alpha")
    _stage_module(tmp_path, "alpha", "aging", {"aging.color": 10}, body=body, reads=["print.paper_params"])
    assert load_modules(tmp_path)


def test_exclusive_not_at_exposure(tmp_path):
    _bake_module(tmp_path, "alpha", selectable=True, creative_role="filter", exclusive="grp")
    _fails(tmp_path, "'exclusive'", "exposure", "alpha")
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", bake={"site": "film", "out": {"angle_deg": 1}, "writes": [], "engine": True},
                 selectable=True, creative_role="filter", exclusive="grp")
    assert load_modules(tmp_path)[0].exclusive == "grp"


def test_kt_value_non_finite():
    """Defaults NaN and ±∞ become constants of Double (repr would give nan/inf, not Kotlin)."""
    gen = _gen()
    assert gen._kt_value(float("nan")) == "Double.NaN"
    assert gen._kt_value(float("inf")) == "Double.POSITIVE_INFINITY"
    assert gen._kt_value(float("-inf")) == "Double.NEGATIVE_INFINITY"
    assert gen._kt_value([1, float("nan")]) == "listOf(1.0, Double.NaN)"
    assert gen._kt_value(0.5) == "0.5"


def test_plugin_schema_rejects_core():
    """The core has no lab plugin: plugin_schema("core") is an error (its controls with pack.plugin belong to
    core plugins like reciprocity)."""
    from nlglab.modules_schema import plugin_schema

    with pytest.raises(ModuleError, match="stage: core"):
        plugin_schema("core")


# --- Plan 4a, task 4: Kotlin control table from the generator -------------------------------------------------------

FIELDS_KT = REPO / "core/engine/src/main/kotlin/app/nlg/core/engine/gen/FilmSettingFields.kt"
_X_ROW = re.compile(r'^\s*X\("([^"]+)", "([^"]+)", [^,]+, [^,]+, (-?[0-9.]+)f, (true|false)\)', re.M)


def _kt_list_items(text: str, name: str) -> list[str]:
    """Entries of the list val <name> = listOf(…) in FilmSettingFields.kt (without comments)."""
    m = re.search(rf"val {name}: List<\w+> = listOf\(\n(.*?)\n    \)", text, re.S)
    assert m, name
    return [ln.split("//")[0].strip().rstrip(",") for ln in m.group(1).splitlines()]


def test_kotlin_fields_match_table():
    """Names, qualified names, defaults and pack order of the Kotlin table like film_settings_fields.h."""
    rows = _X_ROW.findall(FIELDS_H.read_text(encoding="utf-8"))
    live = [f"{m.id}.{n}" for m in load_modules(REPO / "modules") for n, p in m.params.items() if p.art == "live"]
    assert len(rows) == len(live) and sorted(q for _n, q, _d, _i in rows) == sorted(live)
    kt = FIELDS_KT.read_text(encoding="utf-8")
    assert f"const val COUNT: Int = {len(rows)}" in kt
    assert _kt_list_items(kt, "NAMES") == [f'"{n}"' for n, _q, _d, _i in rows]
    assert _kt_list_items(kt, "QUALIFIED") == [f'"{q}"' for _n, q, _d, _i in rows]
    assert [float(x.rstrip("f")) for x in _kt_list_items(kt, "DEFAULTS")] == [float(d) for _n, _q, d, _i in rows]
    pack = re.search(r"packFields\(\): FloatArray = floatArrayOf\(\n(.*?)\n\)", kt, re.S).group(1)
    # Control with legacy: the name; without legacy (name = qualified, with a dot): extra["<q>"] ?: default
    assert [ln.strip().rstrip(",") for ln in pack.splitlines()] == [
        n if "." not in n else f'extra["{q}"] ?: {float(d)!r}f' for n, q, d, _i in rows]
    assert ("vignetteEv", "vignette.ev") in {(n, q) for n, q, _d, _i in rows}
    assert ("filtrationCc[1]", "core.filtration_cc_1") in {(n, q) for n, q, _d, _i in rows}


def test_kotlin_fields_written_by_generator():
    gen = _gen()
    mods = load_modules(REPO / "modules")
    outs = gen.render_all(mods)
    rel = Path("core/engine/src/main/kotlin/app/nlg/core/engine/gen/FilmSettingFields.kt")
    assert outs[rel] == FIELDS_KT.read_text(encoding="utf-8")
    assert outs[rel].startswith(gen.GENERATED_NOTE + "package app.nlg.core.engine\n")
    # The Gradle task that read the C header file is gone: one generator, one check
    assert "GenerateFilmSettingFields" not in (REPO / "core/engine/build.gradle.kts").read_text(encoding="utf-8")


def test_param_without_legacy_goes_to_extra(tmp_path):
    """A live control without legacy is at the place of its module in the table, is called <id>_<control> in C and C++
    and lives in Kotlin in FilmSettings.extra (reading: extra[name] ?: default)."""
    make(tmp_path, "core", glsl=False, stage="core", hooks={},
         params={"x": {"kind": "number", "art": "live", "default": 0.0, "range": [-1, 1],
                       "legacy": {"name": "ev", "c_field": "ev", "p_field": "ev"}}})
    make(tmp_path, "spiel", plugin="spiel", params={"staerke": {"kind": "number", "art": "live", "default": 0.25, "range": [0, 1]},
                                    "fest": {"kind": "number", "art": "baked", "default": 1.0, "range": [0, 2],
                                             "pack": {"path": "fest"}}})
    gen = _gen()
    mods = load_modules(tmp_path)
    h = gen.write_settings_fields(mods)
    rows = _X_ROW.findall(h)
    assert [(n, q) for n, q, _d, _i in rows] == [("ev", "core.x"), ("spiel.staerke", "spiel.staerke")]
    assert 'X("spiel.staerke", "spiel.staerke", spiel_staerke, spiel_staerke, 0.25f, false)' in h
    kt = gen.write_film_setting_fields_kt(mods)
    assert _kt_list_items(kt, "NAMES") == ['"ev"', '"spiel.staerke"']
    assert _kt_list_items(kt, "QUALIFIED") == ['"core.x"', '"spiel.staerke"']
    assert '    extra["spiel.staerke"] ?: 0.25f,' in kt  # packFields
    assert '"spiel.staerke" -> extra["spiel.staerke"] ?: 0.25f' in kt  # get
    assert '"spiel.staerke" -> copy(extra = extra.withExtra("spiel.staerke", value, 0.25f))' in kt  # with
    assert 'extra = emptyMap<String, Float>().withExtra("spiel.staerke", v[1], 0.25f)' in kt  # unpackFields
    assert "spiel.fest" not in kt and "spiel.fest" not in h  # only art: live is in the table


# --- Plan 4a, task 8: struct fields from the modules -----------------------------------------------------------------

FIELDS_INC_C = REPO / "engine/include/nlg/gen/film_settings_fields.inc"
FIELDS_INC_P = REPO / "engine/src/film/gen/film_settings_params.inc"


def _core_with(params: dict, root: Path) -> None:
    make(root, "core", glsl=False, stage="core", hooks={}, params=params)


def test_settings_fields_follow_modules():
    """Order of the table: first module core, then the modules like load_modules, within them in YAML order."""
    mods = load_modules(REPO / "modules")
    order = [m for m in mods if m.id == "core"] + [m for m in mods if m.id != "core"]
    expected = [f"{m.id}.{n}" for m in order for n, p in m.params.items() if p.art == "live"]
    assert [f.qualified for f in _gen().settings_fields(mods)] == expected
    assert [q for _n, q, _d, _i in _X_ROW.findall(FIELDS_H.read_text(encoding="utf-8"))] == expected


def test_struct_fields_generated():
    """film_settings_fields.inc (C) and film_settings_params.inc (C++) from the generator, checked in and up to date."""
    gen = _gen()
    outs = gen.render_all(load_modules(REPO / "modules"))
    c = outs[Path("engine/include/nlg/gen/film_settings_fields.inc")]
    cpp = outs[Path("engine/src/film/gen/film_settings_params.inc")]
    assert c == FIELDS_INC_C.read_text(encoding="utf-8") and cpp == FIELDS_INC_P.read_text(encoding="utf-8")
    assert c.startswith(gen.GENERATED_NOTE) and cpp.startswith(gen.GENERATED_NOTE)
    assert f"#define NLG_FILM_SETTING_COUNT {_live_count()}\n" in c
    assert "float filtration_cc[3];  // core.filtration_cc_0 … core.filtration_cc_2\n" in c
    assert "float neutral;  // core.strength (stored as 1 − value)\n" in c
    assert "float vignette_ev;  // vignette.ev: Vignette\n" in c
    assert "std::array<float, 3> filtration_cc{};" in cpp and "float strength = 1.0f;  // core.strength\n" in cpp
    assert "float fringe_hue = 285.0f;  // fringe.hue: Farbton des Saums\n" in cpp  # comment: label.de
    # nlg.h and film_pass.h include the files and no longer hold the controls by hand
    h = (REPO / "engine/include/nlg/nlg.h").read_text(encoding="utf-8")
    assert '#include "nlg/gen/film_settings_fields.inc"\n} nlg_film_settings;' in h
    assert "int nlg_film_setting_count(void);" in h and "const char* nlg_film_setting_name(int index);" in h
    fp = (REPO / "engine/src/film/film_pass.h").read_text(encoding="utf-8")
    assert '#include "film/gen/film_settings_params.inc"' in fp and "float vignette_ev" not in fp


def _lg(name: str, c: str) -> dict:
    return {"kind": "number", "art": "live", "default": 0.0, "range": [-1, 1],
            "legacy": {"name": name, "c_field": c, "p_field": c}}


def test_array_fields_must_be_contiguous(tmp_path):
    """Elements name[i] form an array: contiguous, gapless from [0]; otherwise ModuleError. (make writes the
    controls alphabetically, hence the names p1, p2, p3 for the order.)"""
    _core_with({"p1": _lg("a[0]", "arr[0]"), "p2": _lg("b", "b"), "p3": _lg("a[1]", "arr[1]")}, tmp_path)
    with pytest.raises(ModuleError, match=r"arr\[1\]"):
        _gen().settings_fields(load_modules(tmp_path))
    shutil.rmtree(tmp_path / "core")
    _core_with({"a0": _lg("a[0]", "arr[0]"), "a2": _lg("a[1]", "arr[2]")}, tmp_path)
    with pytest.raises(ModuleError, match=r"arr\[2\]"):
        _gen().settings_fields(load_modules(tmp_path))
    shutil.rmtree(tmp_path / "core")
    _core_with({"a0": _lg("a[0]", "arr[0]"), "a1": _lg("a[1]", "arr[1]"), "z": _lg("z", "z")}, tmp_path)
    mods = load_modules(tmp_path)
    assert "float arr[2];  // core.a0 … core.a1\n" in _gen().write_settings_fields_inc_c(mods)
    assert "std::array<float, 2> arr{};  // core.a0 … core.a1\n" in _gen().write_settings_fields_inc_p(mods)


def test_new_param_gets_derived_field_names(tmp_path):
    """A new live control without legacy is called <id>_<control> in C and C++, is at the place of its module and is
    reachable via set_module_param."""
    _core_with({"x": _lg("ev", "ev")}, tmp_path)
    _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10},
                  params={"staerke": {"kind": "number", "art": "live", "default": 0.25, "range": [0, 1],
                                      "label": {"de": "Spielstärke"}}})
    gen = _gen()
    mods = load_modules(tmp_path)
    c = gen.write_settings_fields_inc_c(mods)
    assert c.endswith("float ev;  // core.x\nfloat spiel_staerke;  // spiel.staerke: Spielstärke\n")
    assert "#define NLG_FILM_SETTING_COUNT 2\n" in c
    assert "float spiel_staerke = 0.25f;  // spiel.staerke: Spielstärke\n" in gen.write_settings_fields_inc_p(mods)
    assert '    if (name == "spiel.staerke") {\n        s.spiel_staerke = v;\n' in gen.write_module_registry_cpp(mods)


@pytest.mark.parametrize("attr, what", [("c_field", "C field"), ("p_field", "C++ field")])
def test_derived_field_name_collision_rejected(tmp_path, attr, what):
    """<id>_<control> must not hit a field of another control (C and C++ checked separately)."""
    p = _lg("ev", "ev")
    p["legacy"][attr] = "spiel_staerke"
    _core_with({"x": p}, tmp_path)
    make(tmp_path, "spiel", params={"staerke": {"kind": "number", "art": "live", "default": 0.25, "range": [0, 1]}})
    with pytest.raises(ModuleError, match=rf"{re.escape(what)}.*'spiel_staerke' collides with core\.x"):
        _gen().settings_fields(load_modules(tmp_path))


def test_kotlin_verify_native_generated():
    kt = FIELDS_KT.read_text(encoding="utf-8")
    assert "fun verifyNative(names: Array<String>) {" in kt
    assert 'check(names.asList() == QUALIFIED) { "Control tables of engine and app do not match" }' in kt


@pytest.mark.parametrize("name", ["camera_input", "encode_srgb", "frame", "um_per_px", "frame_w", "frame_h"])
def test_reserved_p_field_rejected(tmp_path, name):
    """The fixed fields of preview::FilmSettings (not controls) are forbidden as p_field; in the C struct they do not
    exist, there the name is free."""
    p = _lg("ev", "ev")
    p["legacy"]["p_field"] = name
    _core_with({"x": p}, tmp_path)
    with pytest.raises(ModuleError, match=rf"C\+\+ field .*'{name}' collides with a fixed field"):
        _gen().settings_fields(load_modules(tmp_path))
    shutil.rmtree(tmp_path / "core")
    p = _lg("ev", "ev")
    p["legacy"]["c_field"] = name
    _core_with({"x": p}, tmp_path)
    _gen().settings_fields(load_modules(tmp_path))


_SPIEL_INPUTS = [{"name": "count"}, {"name": "ev_last", "default": "nan"},
                 {"name": "matrix", "size": 4, "default": [1, 0, 0, 1]}, {"name": "shift", "size": 2}]


def test_inputs_named_slots_contiguous(tmp_path):
    """Inputs (inputs) occupy ModuleInputs::v gaplessly in YAML order; module_ids.h names start and size,
    module_input_table module, name, position and defaults, ModuleInputs.kt the names."""
    _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10}, inputs=_SPIEL_INPUTS)
    gen = _gen()
    mods = load_modules(tmp_path)
    (m,) = mods
    assert [(i.name, i.size) for i in m.inputs] == [("count", 1), ("ev_last", 1), ("matrix", 4), ("shift", 2)]
    ids = gen.write_module_ids_h(mods)
    for name, off, size in [("count", 0, 1), ("ev_last", 1, 1), ("matrix", 2, 4), ("shift", 6, 2)]:
        assert f"inline constexpr int kInput_spiel_{name} = {off};\n" in ids
        assert f"inline constexpr int kInputSize_spiel_{name} = {size};\n" in ids
    reg = gen.write_module_registry_cpp(mods)
    assert ('    {kModule_spiel, "spiel", "matrix", kInput_spiel_matrix,\n'
            '     kInputSize_spiel_matrix, kInputDefault_spiel_matrix, false},\n') in reg
    kt = gen.write_module_inputs_kt(mods)
    assert '    const val SPIEL: String = "spiel"\n' in kt
    assert '    const val SPIEL_EV_LAST: String = "ev_last"\n' in kt
    assert "    const val SPIEL_MATRIX_SIZE: Int = 4\n" in kt
    assert "ORIENTATION_MODULES" not in kt  # only with an input orientation
    _stage_module(tmp_path, "dunst", "exposure", {"exposure.logh": 20}, inputs=[{"name": "orientation", "default": 1}])
    assert ('    val ORIENTATION_MODULES: List<String> = listOf("dunst")\n'
            in gen.write_module_inputs_kt(load_modules(tmp_path)))
    shutil.rmtree(tmp_path / "dunst")
    # duplicate name and invalid name
    for bad, msg in [([{"name": "a"}, {"name": "a"}], "duplicate"), ([{"name": "Gross"}], "is not valid")]:
        shutil.rmtree(tmp_path / "spiel")
        _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10}, inputs=bad)
        with pytest.raises(ModuleError, match=msg):
            load_modules(tmp_path)


def test_inputs_defaults_sized(tmp_path):
    """Default 0, a number or nan applies to all size values; a list must have exactly size values. NaN is
    kNaN in C++."""
    _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10},
                  inputs=_SPIEL_INPUTS + [{"name": "dims", "size": 2, "default": 3}, {"name": "x", "default": ".nan"}])
    (m,) = load_modules(tmp_path)
    d = {i.name: i.default for i in m.inputs}
    assert d["count"] == (0.0,) and d["matrix"] == (1.0, 0.0, 0.0, 1.0) and d["shift"] == (0.0, 0.0)
    assert d["dims"] == (3.0, 3.0) and math.isnan(d["ev_last"][0]) and math.isnan(d["x"][0])
    reg = _gen().write_module_registry_cpp(load_modules(tmp_path))
    assert "constexpr float kInputDefault_spiel_ev_last[] = {kNaN};\n" in reg
    assert "constexpr float kInputDefault_spiel_matrix[] = {1.0f, 0.0f, 0.0f, 1.0f};\n" in reg
    for bad in [{"name": "m", "size": 4, "default": [1, 0, 0]}, {"name": "m", "default": "eins"},
                {"name": "m", "size": 0}, {"name": "m", "size": 2, "default": [1, "x"]}]:
        shutil.rmtree(tmp_path / "spiel")
        _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10}, inputs=[bad])
        with pytest.raises(ModuleError, match=r"inputs\[0\]\.(default|size)"):
            load_modules(tmp_path)


def test_inputs_over_16_rejected(tmp_path):
    """In total at most kModuleInputCount = 16 values per module."""
    _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10},
                  inputs=[{"name": "a", "size": 10}, {"name": "b", "size": 6}])
    assert sum(i.size for i in load_modules(tmp_path)[0].inputs) == 16
    shutil.rmtree(tmp_path / "spiel")
    _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10},
                  inputs=[{"name": "a", "size": 10}, {"name": "b", "size": 7}])
    with pytest.raises(ModuleError, match="17 values in total, at most 16"):
        load_modules(tmp_path)


def test_inputs_checked_in_modules():
    """The real modules: multi_exposure with the inputs from Plan 4a (defaults nan and identity), adjacency with
    amount; module.h knows the same number kModuleInputCount as the schema."""
    from nlglab.modules_schema import MODULE_INPUT_COUNT
    mods = {m.id: m for m in load_modules(REPO / "modules")}
    me = {i.name: (i.size, i.default) for i in mods["multi_exposure"].inputs}
    assert list(me) == ["count", "ev_last", "ev_others", "matrix", "shift", "image_px"]
    assert me["matrix"] == (4, (1.0, 0.0, 0.0, 1.0)) and math.isnan(me["ev_last"][1][0])
    assert [(i.name, i.size) for i in mods["adjacency"].inputs] == [("amount", 3)]
    # Engine-own inputs (Plan 4b, task 3); what Kotlin sets (DoubleExposure, DarkroomController) stays caller
    engine = {(m.id, i.name) for m in mods.values() for i in m.inputs if i.set_by == "engine"}
    assert engine == {("multi_exposure", "count"), ("multi_exposure", "image_px"), ("adjacency", "amount"),
                      ("sequence", "folded"), ("sequence", "dim_ev"), ("collodion", "dim_ev")}
    module_h = (REPO / "engine/src/film/module.h").read_text(encoding="utf-8")
    assert f"inline constexpr int kModuleInputCount = {MODULE_INPUT_COUNT};" in module_h


def test_reserved_p_field_rejected_when_derived(tmp_path):
    """The derived name <id>_<control> must not hit a fixed field either (module frame, control w → frame_w)."""
    _core_with({"x": _lg("ev", "ev")}, tmp_path)
    make(tmp_path, "frame", params={"w": {"kind": "number", "art": "live", "default": 0.0, "range": [0, 1]}})
    with pytest.raises(ModuleError, match=r"'frame_w' collides with a fixed field"):
        _gen().settings_fields(load_modules(tmp_path))


# --- Plan 4b, task 1: interface description (ui) and texts from the generator ---------------------------------------

# Modules at the start of Plan 4b (9a653c87): they keep their own cards (scope cut 2), the core has no card
MODULES_AT_PLAN_4B = (
    "adjacency", "aging", "core", "crossover", "diffusion", "dodge", "dust", "fringe", "glow", "graduated", "grain",
    "halation", "highlights", "lateral_ca", "light_leak", "matte", "misregister", "multi_exposure", "paper_texture",
    "sabattier_film", "sabattier_paper", "scene_optics", "split_tone", "toning", "veil", "vignette",
)
_DE_EN = {"de": "Text", "en": "Text"}


def _std_module(root: Path, name: str = "alpha", **over) -> Path:
    """Non-selectable toy module with standard card: a live control with texts."""
    over.setdefault("title", {"de": f"Titel {name}", "en": f"Title {name}"})
    over.setdefault("params", {"strength": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1],
                                            "label": {"de": "Stärke", "en": "Strength"},
                                            "help": {"de": "Hilfe", "en": "Help"}}})
    over.setdefault("ui", "standard")
    return make(root, name, **over)


def _std_selectable(root: Path, name: str = "alpha", params: dict | None = None, **over) -> Path:
    """Selectable toy module (bake module) with standard card."""
    if params is None:
        params = {"mode": {"kind": "enum", "art": "baked", "default": "soft", "choices": ["soft", "hard-edge"],
                           "label": {"de": "Art", "en": "Mode"}, "pack": {"path": "mode"},
                           "choice_labels": {"soft": {"de": "weich", "en": "soft"},
                                             "hard-edge": {"de": "hart", "en": "hard"}}},
                  "amount": _baked("amount", label={"de": "Menge", "en": "Amount"})}
    over.setdefault("title", {"de": f"Titel {name}", "en": f"Title {name}"})
    over.setdefault("ui", "standard")
    return _bake_module(root, name, params=params, selectable=True, creative_role="lab", **over)


def test_existing_modules_keep_own_ui():
    """All modules from the start of Plan 4b have ui: own, the core ui: none (scope cut 2)."""
    assert len(MODULES_AT_PLAN_4B) == 26
    mods = {m.id: m for m in load_modules(REPO / "modules")}
    assert set(MODULES_AT_PLAN_4B) <= set(mods)
    for mid in MODULES_AT_PLAN_4B:
        assert mods[mid].ui == ("none" if mid == "core" else "own"), mid


def test_ui_default_is_standard(tmp_path):
    _std_module(tmp_path, "alpha", ui=None)
    (m,) = load_modules(tmp_path)
    assert m.ui == "standard" and m.title == {"de": "Titel alpha", "en": "Title alpha"}
    shutil.rmtree(tmp_path / "alpha")
    make(tmp_path, "alpha", ui=None)  # without a value standard: the title is required
    _fails(tmp_path, "'title'", "ui: standard")
    shutil.rmtree(tmp_path / "alpha")
    make(tmp_path, "alpha", ui="bunt")
    _fails(tmp_path, "'ui'", "own, standard, none")


def test_ui_none_only_core(tmp_path):
    make(tmp_path, "alpha", ui="none")
    _fails(tmp_path, "'ui'", "stage: core")
    shutil.rmtree(tmp_path / "alpha")
    make(tmp_path, "core", stage="core", hooks={}, glsl=False, ui="own")
    _fails(tmp_path, "'ui'", "core")
    shutil.rmtree(tmp_path / "core")
    make(tmp_path, "core", stage="core", hooks={}, glsl=False)
    assert load_modules(tmp_path)[0].ui == "none"


def test_standard_ui_needs_texts(tmp_path):
    def check(*parts, **over):
        _std_module(tmp_path, "alpha", **over)
        _fails(tmp_path, *parts)
        shutil.rmtree(tmp_path / "alpha")

    check("'title'", "en", title={"de": "Titel"})
    live = {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1]}
    check("'params.strength.label'", "de", params={"strength": dict(live, label={"en": "Strength"})})
    check("'params.strength.help'", "en", params={"strength": dict(live, label=_DE_EN, help={"de": "Hilfe"})})
    # Expert control: the card shows it behind the "Experte" (expert) switch: it needs texts too
    check("'params.strength.label'", params={"strength": dict(live, level="expert")})
    # Baked values of non-selectable modules are not shown by the standard card (scope cut 3): no texts needed
    _std_module(tmp_path, "alpha", plugin="alpha", params={"strength": dict(live, label=_DE_EN),
                                                          "radius": _baked("radius")})
    (m,) = load_modules(tmp_path)
    assert m.ui == "standard"
    # On the own card (own) texts are optional
    shutil.rmtree(tmp_path / "alpha")
    make(tmp_path, "alpha", params={"strength": live})
    assert load_modules(tmp_path)[0].ui == "own"


def test_enum_needs_choice_labels(tmp_path):
    _std_selectable(tmp_path)
    (m,) = load_modules(tmp_path)
    assert m.params["mode"].choice_labels["hard-edge"] == {"de": "hart", "en": "hard"}

    def check(params, *parts):
        shutil.rmtree(tmp_path / "alpha")
        _std_selectable(tmp_path, params=params)
        _fails(tmp_path, *parts)

    mode = {"kind": "enum", "art": "baked", "default": "soft", "choices": ["soft", "hard"], "label": _DE_EN,
            "pack": {"path": "mode"}}
    check({"mode": mode}, "'params.mode.choice_labels'", "soft")
    check({"mode": dict(mode, choice_labels={"soft": _DE_EN})}, "'params.mode.choice_labels'", "hard")
    check({"mode": dict(mode, choice_labels={"soft": _DE_EN, "hard": {"de": "hart"}})},
          "'params.mode.choice_labels.hard'", "en")
    # Unknown choice and choice_labels without enum are always errors, even on an own card
    shutil.rmtree(tmp_path / "alpha")
    make(tmp_path, "alpha", params={"mode": dict(mode, art="lab", choice_labels={"weich": _DE_EN})}, plugin="alpha")
    _fails(tmp_path, "'params.mode.choice_labels.weich'", "soft, hard")
    shutil.rmtree(tmp_path / "alpha")
    make(tmp_path, "alpha", params={"x": {"kind": "number", "art": "live", "default": 0.0,
                                          "choice_labels": {"a": _DE_EN}}})
    _fails(tmp_path, "'params.x.choice_labels'", "enum")


def test_standard_ui_selectable_rejects_live(tmp_path):
    """R51: Live controls of selectable modules are not shown by the standard card; the generator aborts."""
    _std_selectable(tmp_path, params={"amount": _baked("amount", label=_DE_EN),
                                      "gain": {"kind": "number", "art": "live", "default": 1.0, "range": [0, 2],
                                               "label": _DE_EN}})
    _fails(tmp_path, "'params.gain.art'", "not supported on the standard card")
    # with an own card it works
    shutil.rmtree(tmp_path / "alpha")
    _std_selectable(tmp_path, params={"amount": _baked("amount"),
                                      "gain": {"kind": "number", "art": "live", "default": 1.0, "range": [0, 2]}}, ui="own")
    assert load_modules(tmp_path)[0].ui == "own"


def test_standard_ui_selectable_rejects_variants(tmp_path):
    """The standard card shows no variant picker: ui: standard with non-empty variants aborts."""
    _std_selectable(tmp_path, variants=["eins", "zwei"])
    _fails(tmp_path, "'variants'", "ui: standard", "eins, zwei", "ui: own", "alpha")
    # without variants or with an own card it works
    shutil.rmtree(tmp_path / "alpha")
    _std_selectable(tmp_path, variants=[])
    assert load_modules(tmp_path)[0].ui == "standard"
    shutil.rmtree(tmp_path / "alpha")
    _std_selectable(tmp_path, variants=["eins"], ui="own")
    assert load_modules(tmp_path)[0].variants == ("eins",)


def _strings_play(root: Path) -> list:
    _std_module(root, "alpha", params={
        "strength": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1], "level": "expert",
                     "label": {"de": "Stärke", "en": "Strength"}, "help": {"de": "Hilfe", "en": "Help"}},
        "plain": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1],
                  "label": {"de": "Ohne Hilfe", "en": "No help"}}})
    _std_selectable(root, "beta", params={
        "mode": {"kind": "enum", "art": "baked", "default": "soft", "choices": ["soft", "hard-edge"],
                 "label": {"de": "Art", "en": "Mode"}, "pack": {"path": "mode"},
                 "choice_labels": {"soft": {"de": "weich", "en": "soft"}, "hard-edge": {"de": "hart", "en": "hard"}}},
        "layer_red": _baked("layerFactors.red", label={"de": "Rot", "en": "Red"}, help={}),
        "layer_green": _baked("layerFactors.green", label={"de": "Grün", "en": "Green"}, help={})},
        objects={"layerFactors": {"level": "expert", "label": {"de": "Je Schicht", "en": "Per layer"},
                                  "help": {"de": "relative Werte", "en": "relative values"}}})
    make(root, "gamma", hooks={"exposure.logh": 20})  # own card: no texts
    return load_modules(root)


def _xml_strings(text: str) -> dict[str, str]:
    import xml.etree.ElementTree as ET

    return {e.get("name"): e.text for e in ET.fromstring(text).iter("string")}


def test_module_strings_same_keys_de_en(tmp_path):
    gen = _gen()
    mods = _strings_play(tmp_path)
    de = _xml_strings(gen.write_module_strings_xml(mods, "de"))
    en = _xml_strings(gen.write_module_strings_xml(mods, "en"))
    # Order: modules as in the catalog, controls as in the YAML (make writes the keys sorted)
    assert list(de) == list(en) == [
        "module_alpha_title", "module_alpha_plain_label", "module_alpha_strength_label", "module_alpha_strength_help",
        "module_beta_title", "module_beta_layer_green_label", "module_beta_layer_red_label", "module_beta_mode_label",
        "module_beta_mode_choice_soft", "module_beta_mode_choice_hard_edge", "module_beta_obj_layer_factors_label"]
    assert de["module_beta_mode_choice_hard_edge"] == "hart" and en["module_beta_mode_choice_hard_edge"] == "hard"
    assert de["module_beta_obj_layer_factors_label"] == "Je Schicht"
    # Without standard modules: empty file with header comment
    empty = gen.write_module_strings_xml([m for m in mods if m.ui != "standard"], "de")
    assert "Generated by lab/tools/gen_modules.py" in empty and _xml_strings(empty) == {}
    with pytest.raises(ValueError):
        gen.write_module_strings_xml(mods, "fr")


def test_module_strings_escape_xml(tmp_path):
    """Apostrophe, quotation marks, &, <, % and @ at the start survive aapt (escapes as in strings.xml)."""
    _std_module(tmp_path, "alpha", title={"de": "Rock'n'Roll & <50 %>", "en": '@say "hi" \\ ok'})
    gen = _gen()
    mods = load_modules(tmp_path)
    de = gen.write_module_strings_xml(mods, "de")
    en = gen.write_module_strings_xml(mods, "en")
    assert ('<string name="module_alpha_title" formatted="false">Rock\\\'n\\\'Roll &amp; &lt;50 %&gt;</string>'
            in de)
    assert '<string name="module_alpha_title">\\@say \\"hi\\" \\\\ ok</string>' in en
    assert _xml_strings(de)["module_alpha_title"] == "Rock\\'n\\'Roll & <50 %>"  # valid XML


def test_module_strings_names_unique(tmp_path):
    """Control obj_x next to object x gives module_alpha_obj_x_label twice: abort."""
    _std_module(tmp_path, "alpha", plugin="alpha", params={
        "obj_x": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1], "label": _DE_EN},
        "x_red": _baked("x.red")}, objects={"x": {"label": _DE_EN}})
    with pytest.raises(ModuleError, match="module_alpha_obj_x_label.*duplicate"):
        _gen().write_module_strings_xml(load_modules(tmp_path), "de")
    # also across module boundaries: module a, control b_c against module a_b, control c
    shutil.rmtree(tmp_path / "alpha")
    live = {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1], "label": _DE_EN}
    _std_module(tmp_path, "a", params={"b_c": live})
    _std_module(tmp_path, "a_b", params={"c": live}, hooks={"exposure.logh": 20})
    with pytest.raises(ModuleError, match="module_a_b_c_label.*duplicate"):
        _gen().write_module_strings_kt(load_modules(tmp_path))


def test_module_strings_kotlin_covers_resources(tmp_path):
    gen = _gen()
    mods = _strings_play(tmp_path)
    names = set(_xml_strings(gen.write_module_strings_xml(mods, "en")))
    kt = gen.write_module_strings_kt(mods)
    assert set(re.findall(r"R\.string\.(\w+)", kt)) == names
    assert '"alpha" to R.string.module_alpha_title' in kt
    assert '"alpha.strength" to R.string.module_alpha_strength_label' in kt
    assert '("beta.mode" to "hard-edge") to R.string.module_beta_mode_choice_hard_edge' in kt
    assert '("beta" to "layerFactors") to R.string.module_beta_obj_layer_factors_label' in kt
    assert kt.count('"alpha.plain" to') == 1  # label yes, help no
    for fn in ("title(module: String)", "label(param: String)", "help(param: String)",
               "choice(param: String, choice: String)", "group(module: String, prefix: String)"):
        assert f"fun {fn}: Int?" in kt
    # without standard modules: empty tables, no reference to R
    empty = gen.write_module_strings_kt([m for m in mods if m.ui != "standard"])
    assert "R.string" not in empty and "import app.nlg.core.lookui.R" not in empty


def test_module_strings_checked_in_are_empty():
    """Checked-in texts belong exactly to the modules with ui: standard or an own card in ui/ (at the start
    none: two empty resource files, ModuleStrings without entries); per module at least the title. Cards in the core get
    only label and help of a live number control `kind`."""
    standard = [m.id for m in load_modules(REPO / "modules") if m.ui == "standard" or m.own_card]
    for rel in ("core/lookui/src/main/res/values/module_strings.xml",
                "core/lookui/src/main/res/values-de/module_strings.xml"):
        names = set(_xml_strings((REPO / rel).read_text(encoding="utf-8")))
        names -= {f"module_{m.id}_kind_{what}" for m in load_modules(REPO / "modules") if _gen().core_card_kind(m)
                  for what in ("label", "help")}
        assert all(any(n.startswith(f"module_{mid}_") for mid in standard) for n in names), rel
        assert {f"module_{mid}_title" for mid in standard} <= names, rel
    kt = (REPO / "core/lookui/src/main/kotlin/app/nlg/core/lookui/gen/ModuleStrings.kt").read_text(encoding="utf-8")
    assert ("R.string" in kt) == bool(standard)


def test_module_strings_own_card(tmp_path):
    """Plan 5b, acceptance U3: An own card in ui/ fetches its texts via ModuleStrings. The generator writes
    title, label, help, texts of the choices and of the objects from module.yaml as with ui: standard, for all controls except
    art: lab; it omits missing optional texts. ui: own without ui/ (card in the core) gets only label and help of a live
    number control kind (the names of the kinds), and without
    modules with ui/ the header of ModuleStrings.kt stays as before."""
    gen = _gen()
    _std_module(tmp_path, "alpha")
    own = make(tmp_path, "own", hooks={"exposure.logh": 20}, title={"de": "Eigen", "en": "Own"}, params={
        "amount": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1],
                   "label": {"de": "Stärke", "en": "Amount"}, "help": {"de": "Hilfe", "en": "Help"}},
        "mode": {"kind": "enum", "art": "live", "default": "a", "choices": ["a", "b"],
                 "label": {"de": "Art", "en": "Mode"}, "choice_labels": {"b": {"de": "Bee", "en": "Bee"}}},
        "lab_x": {"kind": "number", "art": "lab", "default": 0.5, "range": [0, 1], "pack": {"path": "labX"},
                  "label": {"de": "Nur Lab", "en": "Lab only"}}}, plugin="own")
    _ui_card(own, "own")
    make(tmp_path, "core_card", hooks={"exposure.logh": 30}, title={"de": "Kern", "en": "Core"})  # ui: own, no ui/
    make(tmp_path, "core_kind", hooks={"exposure.logh": 40}, title={"de": "Kern", "en": "Core"}, params={
        "kind": {"kind": "number", "art": "live", "default": 0.0, "range": [0, 1], "label": {"de": "Art", "en": "Kind"},
                 "help": {"de": "0 Eins, 1 Zwei.", "en": "0 one, 1 two."}},
        "other": {"kind": "number", "art": "live", "default": 0.0, "range": [0, 1], "label": _DE_EN}})
    mods = load_modules(tmp_path)
    de = _xml_strings(gen.write_module_strings_xml(mods, "de"))
    en = _xml_strings(gen.write_module_strings_xml(mods, "en"))
    own_names = [n for n in de if n.startswith("module_own_")]
    assert own_names == ["module_own_title", "module_own_amount_label", "module_own_amount_help",
                         "module_own_mode_label", "module_own_mode_choice_b"]
    assert list(de) == list(en)
    assert de["module_own_title"] == "Eigen" and en["module_own_amount_label"] == "Amount"
    assert not any(n.startswith("module_core_card_") for n in de)
    assert [n for n in de if n.startswith("module_core_kind_")] == ["module_core_kind_kind_label", "module_core_kind_kind_help"]
    kt = gen.write_module_strings_kt(mods)
    assert set(re.findall(r"R\.string\.(\w+)", kt)) == set(de)
    assert '"own" to R.string.module_own_title' in kt
    assert '"own.amount" to R.string.module_own_amount_label' in kt
    assert '"own.amount" to R.string.module_own_amount_help' in kt
    assert '("own.mode" to "b") to R.string.module_own_mode_choice_b' in kt
    assert "own cards" in kt
    # Without modules with ui/: header as before (byte-identical to the state before U3)
    plain = gen.write_module_strings_kt([m for m in mods if not m.own_card])
    assert " * Texts of the modules with a standard card (`ui: standard` in module.yaml) as string resources\n" in plain
    assert "own cards" not in plain and "module_own_" not in plain


def test_own_card_needs_texts(tmp_path):
    """Plan 5b, acceptance U3: With ui/, title and the label of the controls that the standard card would show are required
    in de and en. Further texts are optional, but then complete. Without ui/ (card in the core) none of this applies."""
    m = make(tmp_path, "own", title={"de": "Eigen"})
    load_modules(tmp_path)  # ui: own without ui/: not required
    _ui_card(m, "own")
    _fails(tmp_path, "'title'", "ui: own with ui/", "en", "module own")
    _yaml_update(m, title={"de": "Eigen", "en": "Own"})
    assert load_modules(tmp_path)[0].own_card
    params = yaml.safe_load((m / "module.yaml").read_text(encoding="utf-8"))["params"]
    params["strength"]["label"] = {"de": "Stärke"}
    _yaml_update(m, params=params)
    _fails(tmp_path, "'params.strength.label'", "ui: own with ui/", "en")
    del params["strength"]["label"]
    _yaml_update(m, params=params)
    _fails(tmp_path, "'params.strength.label'", "ui: own with ui/")
    # help optional, but complete
    params["strength"]["label"] = _DE_EN
    del params["strength"]["help"]
    _yaml_update(m, params=params)
    assert load_modules(tmp_path)[0].own_card
    params["strength"]["help"] = {"de": "nur de"}
    _yaml_update(m, params=params)
    _fails(tmp_path, "'params.strength.help'", "ui: own with ui/", "en")


def test_objects_restore_plugin_schema_doc_and_level():
    """Objects in the plugin schema have level and doc again as in state 3dcee046 (lab/nlglab/plugins/optics_film.py,
    grain.py, creative_film.py).

    The comparison with schema.json of the app pack is only a guard against regressions: export_schema does not call
    plugin_schema for module plugins, so the texts of the objects do not reach schema.json at all."""
    import json

    from nlglab import LAB_ROOT
    from nlglab.modules_schema import plugin_schema
    from nlglab.pack_adjust import export_schema
    from nlglab.presets import PresetLibrary

    want = {("halation", "strength"): ("expert", "reflektierter Anteil je Schicht"),
            ("grain", "layerFactors"): ("expert", "relative Körnigkeit je Schicht"),
            ("light_leak", "attenuation"): ("expert", "Rückwand: Anteil hinter der Rotschicht bzw. hinter Rot und Grün"),
            ("adjacency", "amount"): ("expert", ""), ("adjacency", "radiusUm"): ("expert", "")}
    for (mid, key), (level, doc) in want.items():
        obj = plugin_schema(mid)[key]
        assert (obj.kind, obj.level, obj.doc) == ("object", level, doc), (mid, key)
    app = REPO / "core/presets/src/main/assets/packs"
    index = json.loads((app / "index.json").read_text(encoding="utf-8"))
    refs = [json.loads((app / "films" / f["id"] / "film.json").read_text(encoding="utf-8"))["id"] for f in index["films"]]
    refs += [json.loads((app / "outputs" / o["id"] / "output.json").read_text(encoding="utf-8"))["id"]
             for o in index["outputs"]]
    schema = export_schema(PresetLibrary(LAB_ROOT), refs)
    assert json.dumps(schema, indent=2, ensure_ascii=False) == (app / "schema.json").read_text(encoding="utf-8")


def test_objects_prefix_must_exist(tmp_path):
    _bake_module(tmp_path, "alpha", params={"red": _baked("strength.red")}, objects={"strength": {"level": "expert"}})
    (m,) = load_modules(tmp_path)
    assert m.objects["strength"].level == "expert"
    for bad, msg in (("radius", "before a dot"), ("strength.red", "before a dot"), ("Strength", "path")):
        shutil.rmtree(tmp_path / "alpha")
        _bake_module(tmp_path, "alpha", params={"red": _baked("strength.red")}, objects={bad: {"label": _DE_EN}})
        _fails(tmp_path, f"'objects.{bad}'", msg)
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", params={"red": _baked("strength.red")}, objects={"strength": {"farbe": 1}})
    _fails(tmp_path, "'objects.strength.farbe'", "unknown key")


def test_standard_ui_objects_need_labels(tmp_path):
    params = {"red": _baked("strength.red", label=_DE_EN), "green": _baked("strength.green", label=_DE_EN)}
    _std_selectable(tmp_path, params=params, objects={"strength": {"label": {"de": "Anteil"}}})
    _fails(tmp_path, "'objects.strength.label'", "en")
    # A shown control with a dotted path needs the subheading of its object
    shutil.rmtree(tmp_path / "alpha")
    _std_selectable(tmp_path, params=params)
    _fails(tmp_path, "'objects.strength'", "subheading")
    shutil.rmtree(tmp_path / "alpha")
    _std_selectable(tmp_path, params=params, objects={"strength": {"label": _DE_EN}})
    assert load_modules(tmp_path)[0].objects["strength"].label == _DE_EN


def test_list_param_needs_items(tmp_path):
    """kind: list needs items (Plan 5b, task 6; the special rule "only dodge.strokes" is dropped), ui: own and
    a valid schema; the default must match the schema."""
    _bake_module(tmp_path, "alpha", params={"marks": _list_param(items=None)}, **LIST_OWNER)
    _fails(tmp_path, "'params.marks.items'", "list parameters need `items`")

    def fails(items_or_param, *parts, **over):
        shutil.rmtree(tmp_path / "alpha")
        param = items_or_param if "kind" in items_or_param else _list_param(items=items_or_param)
        _bake_module(tmp_path, "alpha", params={"marks": param}, **{**LIST_OWNER, **over})
        _fails(tmp_path, *parts)

    fails(_list_param(), "'params.marks.kind'", "ui: own", ui="standard", title={"de": "A", "en": "A"})
    fails(dict(PLAY_ITEMS, max=0), "'params.marks.items.max'")
    fails({k: v for k, v in PLAY_ITEMS.items() if k != "noun_plural"}, "'params.marks.items.noun_plural'")
    fails(dict(PLAY_ITEMS, noun="two words"), "'params.marks.items.noun'")
    fails(dict(PLAY_ITEMS, fields={}), "'params.marks.items.fields'")
    fails(dict(PLAY_ITEMS, extra=1), "'params.marks.items.extra'", "unknown key")
    fails(dict(PLAY_ITEMS, fields={"x": {"kind": "text"}}), "'params.marks.items.fields.x.kind'")
    fails(dict(PLAY_ITEMS, fields={"x": {"kind": "number"}}), "'params.marks.items.fields.x.range'")
    fails(dict(PLAY_ITEMS, fields={"x": {"kind": "number", "range": [0, 0.0005]}}),
          "'params.marks.items.fields.x.range'", "0.001")
    fails(dict(PLAY_ITEMS, fields={"x": {"kind": "number", "range": [1, 0]}}), "'params.marks.items.fields.x.range'")
    fails(dict(PLAY_ITEMS, fields={"x": {"kind": "number", "range": [0, 1], "choices": ["a"]}}),
          "'params.marks.items.fields.x.choices'", "kind: number")
    fails(dict(PLAY_ITEMS, fields={"m": {"kind": "enum", "choices": []}}), "'params.marks.items.fields.m.choices'")
    fails(dict(PLAY_ITEMS, fields={"m": {"kind": "enum", "choices": ["a", "a"]}}),
          "'params.marks.items.fields.m.choices'")
    fails(dict(PLAY_ITEMS, fields={"p": {"kind": "points", "range": [0, 1], "min": 2, "max": 1}}),
          "'params.marks.items.fields.p'", "min")
    fails(dict(PLAY_ITEMS, fields={"bad_name": {"kind": "number", "range": [0, 1]}}),
          "'params.marks.items.fields.bad_name'", "camelCase")
    fails(_list_param(default=[{"x": 9, "mode": "a"}]), "'params.marks.default'", "number in -1.5 to 2.25 expected")
    fails({"kind": "number", "art": "baked", "default": 0.5, "range": [0, 1], "pack": {"path": "marks"},
           "items": PLAY_ITEMS}, "'params.marks.items'", "only allowed for kind: list")
    # The repo: dodge.strokes with schema
    mods = {m.id: m for m in load_modules(REPO / "modules")}
    items = mods["dodge"].params["strokes"].items
    assert items is not None and (items.max, items.noun, items.noun_plural) == (16, "stroke", "strokes")
    assert [(f.name, f.kind, f.optional) for f in items.fields] == [
        ("points", "points", False), ("radiusMm", "number", True), ("edgeMm", "number", True), ("ev", "number", True),
        ("exposure", "enum", True)]


def test_catalog_ui_and_group():
    kt = _gen().write_module_catalog_kt(load_modules(REPO / "modules"))
    assert 'ModuleInfo("core", stage = "core", ui = "none",' in kt
    assert 'ModuleInfo("halation", stage = "exposure", ui = "own",' in kt
    block = kt[kt.index('ParamInfo("light_leak.attenuation_green"'):]
    assert 'group = "attenuation")' in block[:block.index("\n        ParamInfo(")]
    block = kt[kt.index('ParamInfo("halation.strength"'):]
    assert 'group = null)' in block[:block.index("\n        ParamInfo(")]


# --- Plan 4b, task 3: engine-own inputs ------------------------------------------------------------------------------

def test_input_set_by_engine(tmp_path):
    """inputs[].set_by: caller (default) or engine. The input table carries the flag (ModuleInputStore::set rejects
    such inputs), ModuleInputs.kt has no constant for engine inputs."""
    inputs = [{"name": "count", "set_by": "engine"}, {"name": "ev_last", "set_by": "caller"},
              {"name": "shift", "size": 2}]
    _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10}, inputs=inputs)
    gen = _gen()
    mods = load_modules(tmp_path)
    assert [(i.name, i.set_by) for i in mods[0].inputs] == [("count", "engine"), ("ev_last", "caller"),
                                                            ("shift", "caller")]
    reg = gen.write_module_registry_cpp(mods)
    assert ('    {kModule_spiel, "spiel", "count", kInput_spiel_count,\n'
            '     kInputSize_spiel_count, kInputDefault_spiel_count, true},\n') in reg
    assert ('    {kModule_spiel, "spiel", "shift", kInput_spiel_shift,\n'
            '     kInputSize_spiel_shift, kInputDefault_spiel_shift, false},\n') in reg
    kt = gen.write_module_inputs_kt(mods)
    assert "SPIEL_COUNT" not in kt
    assert '    const val SPIEL_EV_LAST: String = "ev_last"\n' in kt
    assert "    const val SPIEL_SHIFT_SIZE: Int = 2\n" in kt
    # Module with engine inputs only: no constants, not even the module ID
    shutil.rmtree(tmp_path / "spiel")
    _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10}, inputs=[{"name": "a", "set_by": "engine"}])
    assert "SPIEL" not in gen.write_module_inputs_kt(load_modules(tmp_path))
    # unknown value
    shutil.rmtree(tmp_path / "spiel")
    _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10}, inputs=[{"name": "a", "set_by": "app"}])
    with pytest.raises(ModuleError, match=r"inputs\[0\]\.set_by"):
        load_modules(tmp_path)
    # In the repo: ModuleInputs.kt without the engine inputs
    kt = (REPO / "core/engine/src/main/kotlin/app/nlg/core/engine/gen/ModuleInputs.kt").read_text(encoding="utf-8")
    for gone in ("MULTI_EXPOSURE_COUNT", "MULTI_EXPOSURE_SIZE", "MULTI_EXPOSURE_IMAGE_PX", "ADJACENCY"):
        assert gone not in kt, gone
    for kept in ("MULTI_EXPOSURE_EV_LAST", "MULTI_EXPOSURE_EV_OTHERS", "MULTI_EXPOSURE_MATRIX", "MULTI_EXPOSURE_SHIFT"):
        assert f"const val {kept}: String" in kt, kept


@pytest.mark.parametrize("name", ["size", "frame_size"])
def test_input_name_not_size(tmp_path, name):
    """Input names size and *_size collide with <MODULE>_<INPUT>_SIZE in ModuleInputs.kt."""
    _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10}, inputs=[{"name": name, "size": 2}])
    with pytest.raises(ModuleError, match=rf"inputs\[0\]\.name.*'{name}'"):
        load_modules(tmp_path)


def test_module_viewfinder_values(tmp_path):
    """module_viewfinder_values: per entry from without_hq and viewfinder_set the qualified name, the value and whether
    it applies only without HQ (check list for viewfinder_settings_follow_module_yaml)."""
    params = {"staerke": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1]},
              "radius": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1]}}
    _stage_module(tmp_path, "spiel", "exposure", {"exposure.logh": 10}, params=params, without_hq={"staerke": 0},
                  viewfinder_set={"radius": 0.25})
    reg = _gen().write_module_registry_cpp(load_modules(tmp_path))
    assert '    {"spiel.staerke", 0.0f, true},\n' in reg and '    {"spiel.radius", 0.25f, false},\n' in reg
    assert "const ModuleViewfinderValue* module_viewfinder_values(int* count) {" in reg
    # Repo: the six entries of today
    reg = (REPO / "engine/src/film/gen/module_registry.cpp").read_text(encoding="utf-8")
    body = reg[reg.index("kViewfinderValues[] = {"):]
    rows = re.findall(r'\{"([a-z_]+\.[a-z_]+)", ', body[:body.index("};")])
    # one line per entry from without_hq and viewfinder_set of the modules; at the start the six modules below
    mods = load_modules(REPO / "modules")
    assert sorted(rows) == sorted(f"{m.id}.{n}" for m in mods for n in [*m.without_hq, *m.viewfinder_set])
    assert {"adjacency", "fringe", "grain", "halation", "lateral_ca", "scene_optics"} <= {r.split(".")[0] for r in rows}


def test_standard_live_params_listed_for_engine_test(tmp_path):
    """standard_live_params: per live control of a module with ui: standard the qualified name, range and default;
    basis of the device test film_standard_modules_change_image."""
    _stage_module(tmp_path, "alpha", "exposure", {"exposure.logh": 10}, ui="standard", title=_DE_EN, params={
        "strength": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1.5], "label": _DE_EN},
        "plain": {"kind": "number", "art": "live", "default": 3.0, "range": [-2, 3], "label": _DE_EN}})
    _std_selectable(tmp_path, "beta")  # selectable: no live controls
    _stage_module(tmp_path, "gamma", "exposure", {"exposure.logh": 20},  # own card: not in the list
                  params={"x": {"kind": "number", "art": "live", "default": 0.0, "range": [0, 1]}})
    reg = _gen().write_module_registry_cpp(load_modules(tmp_path))
    body = reg[reg.index("kStandardLiveParams[] = {"):]
    rows = re.findall(r'\{"([a-z_]+\.[a-z_]+)", ([-0-9.]+f), ([-0-9.]+f), ([-0-9.]+f)\}', body[:body.index("};")])
    assert sorted(rows) == [("alpha.plain", "-2.0f", "3.0f", "3.0f"), ("alpha.strength", "0.0f", "1.5f", "0.5f")]
    assert "const StandardLiveParam* standard_live_params(int* count) {" in reg
    # Repo: one line per live control of a non-selectable module with ui: standard (none at the start)
    reg = (REPO / "engine/src/film/gen/module_registry.cpp").read_text(encoding="utf-8")
    expected = sorted(f"{m.id}.{n}" for m in load_modules(REPO / "modules") if m.ui == "standard" and not m.selectable
                      for n, p in m.params.items() if p.art == "live")
    if not expected:
        assert "const StandardLiveParam* standard_live_params(int* count) {\n    *count = 0;" in reg
    else:
        body = reg[reg.index("kStandardLiveParams[] = {"):]
        assert sorted(re.findall(r'\{"([a-z_]+\.[a-z_]+)", ', body[:body.index("};")])) == expected


def test_standard_ui_numbers_need_range(tmp_path):
    """The standard card shows numbers as sliders: range is required for shown live and baked values."""
    _std_module(tmp_path, "alpha", params={"strength": {"kind": "number", "art": "live", "default": 0.5,
                                                        "label": _DE_EN}})
    _fails(tmp_path, "'params.strength.range'", "live number")
    shutil.rmtree(tmp_path / "alpha")
    amount = _baked("amount", label=_DE_EN)
    del amount["range"]
    _std_selectable(tmp_path, params={"amount": amount})
    _fails(tmp_path, "'params.amount.range'", "slider")
    # not shown (baked value of a non-selectable module): no range needed
    shutil.rmtree(tmp_path / "alpha")
    _std_module(tmp_path, "alpha", plugin="alpha", params={
        "strength": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1], "label": _DE_EN},
        "radius": amount})
    assert load_modules(tmp_path)[0].ui == "standard"
    shutil.rmtree(tmp_path / "alpha")
    make(tmp_path, "alpha", params={"strength": {"kind": "number", "art": "live", "default": 0.5}})
    _fails(tmp_path, "'params.strength.range'", "live number")


def test_live_numbers_need_range(tmp_path):
    """Every live number needs a range, also on an own card and in the core: shared presets clamp to it and the
    engine clamps foreign values to it (kMin_/kMax_<id>_<control> in gen/module_ids.h)."""
    make(tmp_path, "core", glsl=False, stage="core", hooks={},
         params={"x": {"kind": "number", "default": 0.0, "legacy": {"name": "ev", "c_field": "ev", "p_field": "ev"}}})
    _fails(tmp_path, "'params.x.range'", "live number")
    shutil.rmtree(tmp_path / "core")
    make(tmp_path, "alpha", params={"x": {"kind": "number", "art": "live", "default": 0.5, "range": [-2, 3]}})
    h = _gen().write_module_ids_h(load_modules(tmp_path))
    assert "inline constexpr float kMin_alpha_x = -2.0f;\ninline constexpr float kMax_alpha_x = 3.0f;\n" in h


@pytest.mark.parametrize("bad", ["b c", 'b"c', "b\\c", "b$c", ""])
def test_enum_choices_are_plain_names(tmp_path, bad):
    """Enum choices go unescaped into C++ string literals (module_value_choices): same pattern as list choices."""
    make(tmp_path, "alpha", params={"mode": {"kind": "enum", "art": "lab", "default": "a", "choices": ["a", bad],
                                             "pack": {"path": "mode"}}}, plugin="alpha")
    _fails(tmp_path, "'params.mode.choices'", "without whitespace")


def test_standard_ui_numbers_need_default(tmp_path):
    """A shown number needs a default: sliders and tests take it as the starting value (float(p.default),
    ModuleCardTest.far). default: null (optional) is rejected by the generator on the standard card."""
    amount = _baked("amount", default=None, optional=True, label=_DE_EN)
    _std_selectable(tmp_path, params={"amount": amount})
    _fails(tmp_path, "'params.amount.default'", "default")
    # not shown (baked value of a non-selectable module) or own card: null stays allowed
    shutil.rmtree(tmp_path / "alpha")
    _std_module(tmp_path, "alpha", plugin="alpha", params={
        "strength": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1], "label": _DE_EN},
        "radius": _baked("radius", default=None, optional=True)})
    assert load_modules(tmp_path)[0].ui == "standard"
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", params={"amount": _baked("amount", default=None, optional=True)},
                 selectable=True, creative_role="lab", ui="own")
    assert load_modules(tmp_path)[0].ui == "own"


# --- Plan 5a, task 2: import check of the module files, modules as packages ----------------------------------------

def _lint_module(root: Path, lab_src: str, name: str = "alpha", **files: str) -> Path:
    """Toy module with lab.py (hook exposure.light) and further files (name without .py -> text)."""
    _play_module(root, name, {"exposure.light": 20}, uniforms=1)
    m = root / name
    (m / "lab.py").write_text(lab_src, encoding="utf-8")
    for fname, src in files.items():
        (m / f"{fname}.py").write_text(src, encoding="utf-8")
    return m


def _lint_error(root: Path) -> str:
    with pytest.raises(ModuleError) as e:
        load_modules(root)
    return str(e.value)


_HOOK = "\n\ndef exposure_light(v, ctx, u):\n    return v\n"


def test_lab_import_lint_rejects_private_helper(tmp_path):
    m = _lint_module(tmp_path, "import numpy as np\n\n\ndef f():\n    from nlglab.pack_creative import _partial\n"
                               "    return _partial" + _HOOK)
    msg = _lint_error(tmp_path)
    assert str(m / "lab.py") + ":5" in msg and "_partial" in msg and "nlglab.pack_creative" in msg


def test_lab_import_lint_rejects_preview(tmp_path):
    m = _lint_module(tmp_path, "def f():\n    from nlglab.preview import Lut3D\n    return Lut3D" + _HOOK)
    msg = _lint_error(tmp_path)
    assert str(m / "lab.py") + ":2" in msg and "nlglab.preview" in msg


@pytest.mark.parametrize("line", ["import nlglab.plugins.filters", "from nlglab.plugins import optics_film",
                                  "from nlglab.plugins.capture import Stack", "from nlglab import plugins"])
def test_lab_import_lint_rejects_plugins_package(tmp_path, line):
    # also in a helper file of the module
    m = _lint_module(tmp_path, "from . import helper" + _HOOK, helper=f"{line}\n")
    msg = _lint_error(tmp_path)
    assert str(m / "helper.py") + ":1" in msg and "nlglab.plugins" in msg


@pytest.mark.parametrize("line", ["from nlg_modules.beta import lab", "import nlg_modules.beta.helper",
                                  "from nlg_modules import beta", "from .. import beta"])
def test_lab_import_lint_rejects_other_module(tmp_path, line):
    m = _lint_module(tmp_path, line + _HOOK)
    msg = _lint_error(tmp_path)
    assert str(m / "lab.py") + ":1" in msg and "beta" in msg and "reads" in msg


def test_lab_import_lint_allows_relative_helper(tmp_path):
    _lint_module(tmp_path, "from __future__ import annotations\n\nimport json\nimport zlib\n\nimport numpy as np\n"
                           "from scipy import ndimage\n\nfrom nlglab import masks\nfrom nlglab.modkit import blur\n"
                           "from nlglab.modules_schema import plugin_schema\nfrom nlglab.plugin_base import Plugin\n"
                           "from nlg_modules.alpha import helper as same\n\nfrom . import helper\n"
                           "from .helper import g\n" + _HOOK,
                 helper="from .lab import exposure_light\n\n\ndef g():\n    return 1\n",
                 test_alpha="import pytest\nfrom nlglab.preview import Lut3D\n")  # test files do not count
    (m,) = load_modules(tmp_path)
    assert m.id == "alpha"


def test_lab_import_lint_restricted_names(tmp_path):
    _lint_module(tmp_path, "from nlglab.modules_schema import load_modules" + _HOOK)
    msg = _lint_error(tmp_path)
    assert "load_modules" in msg and "plugin_schema" in msg


def test_real_modules_pass_import_lint():
    from nlglab.modules_schema import check_lab_imports

    for m in load_modules(REPO / "modules"):
        check_lab_imports(m)


@pytest.fixture
def fresh_module_package(monkeypatch):
    """Takes the package nlg_modules (and loaded modules) out of sys.modules for the test and restores it afterwards."""
    for key in [k for k in sys.modules if k == "nlg_modules" or k.startswith("nlg_modules.")]:
        monkeypatch.delitem(sys.modules, key)
    yield
    for key in [k for k in sys.modules if k == "nlg_modules" or k.startswith("nlg_modules.")]:
        del sys.modules[key]


_REG_COUNT = iter(range(10**6))


def _exec_registry(path: Path, text: str):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")
    spec = importlib.util.spec_from_file_location(f"play_registry_{next(_REG_COUNT)}", path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def test_module_package_relative_import(tmp_path, monkeypatch, fresh_module_package):
    mods_dir = tmp_path / "mods"
    _lint_module(mods_dir, "from . import helper\nfrom .helper import twice\n\n\n"
                           "def exposure_light(v, ctx, u):\n    return helper.twice(v) + twice(v)\n",
                 helper="def twice(v):\n    return 2 * v\n")
    text = _gen().write_lab_registry(load_modules(mods_dir))
    assert str(mods_dir) not in text  # no absolute path in the generated output
    _core_marker(mods_dir)
    monkeypatch.setenv("NLG_MODULES_DIR", str(mods_dir))
    reg = _exec_registry(tmp_path / "reg" / "modules.py", text)
    lab = reg.LAB["alpha"]
    assert lab.__name__ == "nlg_modules.alpha.lab" and reg.lab_module("alpha") is lab
    assert sys.modules["nlg_modules.alpha.helper"].twice(1) == 2
    assert reg.apply_hook("exposure.light", 1.5, {"p": None, "px": None}, {}) == 6.0


def test_modules_dir_from_env(tmp_path, monkeypatch, fresh_module_package):
    text = _gen().write_lab_registry(load_modules(REPO / "modules"))
    other = tmp_path / "elsewhere"
    shutil.copytree(REPO / "modules", other, ignore=shutil.ignore_patterns("__pycache__"))
    monkeypatch.setenv("NLG_MODULES_DIR", str(other))
    reg = _exec_registry(tmp_path / "a" / "b" / "c" / "modules.py", text)
    assert reg.MODULES_DIR == other
    assert Path(reg.LAB["vignette"].__file__) == other / "vignette" / "lab.py"


@pytest.mark.parametrize("ident", ["nlg.op.alpha", "nlg.mod.alpha", "nlg.op.beta", None])
def test_plugin_id_matches_module_field(tmp_path, monkeypatch, fresh_module_package, ident):
    """PLUGIN_CLASSES (key cls.id): When loading the registry the ID of the class must match the field plugin of module.yaml
    (nlg.<kind>.<plugin>); otherwise ImportError with file, module and both names."""
    mods_dir = tmp_path / "mods"
    m = _lab_only(mods_dir)
    body = "    pass\n" if ident is None else f"    id = {ident!r}\n"
    (m / "lab.py").write_text(f"class P:\n{body}\n\nPLUGIN = P\n", encoding="utf-8")
    text = _gen().write_lab_registry(load_modules(mods_dir))
    _core_marker(mods_dir)
    monkeypatch.setenv("NLG_MODULES_DIR", str(mods_dir))
    if ident in ("nlg.op.alpha", "nlg.mod.alpha"):
        reg = _exec_registry(tmp_path / "reg" / "modules.py", text)
        assert reg.PLUGIN_CLASSES == {ident: reg.LAB["alpha"].PLUGIN}
        return
    with pytest.raises(ImportError) as e:
        _exec_registry(tmp_path / "reg" / "modules.py", text)
    msg = str(e.value)
    assert str(m / "lab.py") in msg and f"PLUGIN.id {ident!r}" in msg and "'alpha'" in msg and "module alpha" in msg


def test_missing_modules_dir_message(tmp_path, monkeypatch, fresh_module_package):
    (tmp_path / "leer").mkdir()
    text = _gen().write_lab_registry(load_modules(tmp_path / "leer"))
    monkeypatch.delenv("NLG_MODULES_DIR", raising=False)
    monkeypatch.chdir(tmp_path)
    path = tmp_path / "x" / "l1" / "l2" / "l3" / "modules.py"  # parents[3] = x, without modules/
    with pytest.raises(ImportError, match="Module folder not found: set NLG_MODULES_DIR"):
        _exec_registry(path, text)
    # Search upward from the working directory for modules/core/module.yaml
    (tmp_path / "modules" / "core").mkdir(parents=True)
    (tmp_path / "modules" / "core" / "module.yaml").write_text("id: core\n", encoding="utf-8")
    sub = tmp_path / "tief" / "drin"
    sub.mkdir(parents=True)
    monkeypatch.chdir(sub)
    assert _exec_registry(path, text).MODULES_DIR == tmp_path / "modules"


# --- Plan 5a, task 3: hardening of the import check and the registry, EXACT_BAKES, FILM_EXPORTS ----------------------

def _core_marker(mods_dir: Path) -> None:
    """core/module.yaml in the toy module folder so that NLG_MODULES_DIR accepts it (only the file counts)."""
    (mods_dir / "core").mkdir(parents=True, exist_ok=True)
    (mods_dir / "core" / "module.yaml").write_text("id: core\n", encoding="utf-8")


def test_lab_import_lint_checks_all_of_target(tmp_path):
    # nlglab.modkit has __all__: only its names (K_RATE is not in __all__, since Plan 5b not in modkit at all)
    m = _lint_module(tmp_path, "from nlglab.modkit import K_RATE, blur" + _HOOK)
    msg = _lint_error(tmp_path)
    assert str(m / "lab.py") + ":1" in msg and "K_RATE not in __all__ of nlglab.modkit" in msg


def test_lab_import_lint_without_all_allows_public(tmp_path):
    # nlglab.masks has no __all__: all public names stay allowed
    _lint_module(tmp_path, "from nlglab.masks import edge_falloff, stroke" + _HOOK)
    (m,) = load_modules(tmp_path)
    assert m.id == "alpha"


@pytest.mark.parametrize("line", ["from . import test_alpha", "from .test_alpha import f",
                                  "from nlg_modules.alpha import test_alpha", "import nlg_modules.alpha.test_alpha"])
def test_lab_import_lint_rejects_test_modules(tmp_path, line):
    m = _lint_module(tmp_path, line + _HOOK, test_alpha="def f():\n    return 1\n")
    msg = _lint_error(tmp_path)
    assert str(m / "lab.py") + ":1" in msg and "test module test_alpha" in msg


def test_lab_import_transit_list_gone(tmp_path):
    """R61: The transition list LAB_IMPORTS_UNTIL_TASK7 is empty with task 7 and dropped; scene_optics too no longer loads the
    cores of Starburst and pinhole from nlglab.plugins (they are in nlglab.modkit)."""
    import nlglab.modules_schema as ms

    assert not hasattr(ms, "LAB_IMPORTS_UNTIL_TASK7")
    _lint_module(tmp_path, "def f():\n    from nlglab.plugins.optics_special import Pinhole" + _HOOK,
                 name="scene_optics")
    assert "the plugins are not an interface" in _lint_error(tmp_path)


def test_modules_dir_env_needs_core_yaml(tmp_path, monkeypatch, fresh_module_package):
    text = _gen().write_lab_registry(load_modules(REPO / "modules"))
    (tmp_path / "leer").mkdir()
    monkeypatch.setenv("NLG_MODULES_DIR", str(tmp_path / "leer"))
    want = f"NLG_MODULES_DIR={(tmp_path / 'leer').resolve()} contains no core/module.yaml"
    with pytest.raises(ImportError, match=re.escape(want)):
        _exec_registry(tmp_path / "r" / "a" / "b" / "modules.py", text)


def test_modules_dir_env_resolved(tmp_path, monkeypatch, fresh_module_package):
    text = _gen().write_lab_registry(load_modules(REPO / "modules"))
    other = tmp_path / "kopie"
    shutil.copytree(REPO / "modules", other, ignore=shutil.ignore_patterns("__pycache__"))
    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv("NLG_MODULES_DIR", "kopie/../kopie")  # relative: resolved to absolute
    reg = _exec_registry(tmp_path / "r" / "a" / "b" / "modules.py", text)
    assert reg.MODULES_DIR == other.resolve() and reg.MODULES_DIR.is_absolute()


def test_existing_package_must_match_modules_dir(tmp_path, monkeypatch, fresh_module_package):
    import types

    text = _gen().write_lab_registry(load_modules(REPO / "modules"))
    pkg = types.ModuleType("nlg_modules")
    pkg.__path__ = [str(tmp_path / "anderswo")]
    monkeypatch.setitem(sys.modules, "nlg_modules", pkg)
    monkeypatch.setenv("NLG_MODULES_DIR", str(REPO / "modules"))
    with pytest.raises(ImportError, match="Package nlg_modules points to"):
        _exec_registry(tmp_path / "r" / "a" / "b" / "modules.py", text)
    # same folder via an equivalent path: no error
    pkg.__path__ = [str(REPO / "modules" / "core" / "..")]
    reg = _exec_registry(tmp_path / "r2" / "a" / "b" / "modules.py", text)
    assert "vignette" in reg.LAB


def test_exact_bakes_and_film_exports_in_registry(tmp_path):
    _bake_module(tmp_path, "alpha")
    _bake_module(tmp_path, "beta")
    (tmp_path / "alpha" / "lab.py").write_text(
        "PLUGIN = object\n\n\ndef bake_from_pack(ctx, values, out):\n    pass\n\n\n"
        "def bake_exact(plugin, ctx, m, out):\n    pass\n\n\ndef export_film(plugin, ctx):\n    return {}\n",
        encoding="utf-8")
    text = _gen().write_lab_registry(load_modules(tmp_path))
    assert 'EXACT_BAKES: list[tuple[str, Callable]] = [("alpha", LAB["alpha"].bake_exact)]' in text
    assert 'FILM_EXPORTS: list[tuple[str, Callable]] = [("alpha", LAB["alpha"].export_film)]' in text
    assert "def table_layouts() -> dict[str, str]:" in text


@pytest.mark.parametrize("fn", ["bake_exact", "export_film"])
def test_plugin_functions_need_plugin(tmp_path, fn):
    _lint_module(tmp_path, f"def {fn}(*a):\n    pass" + _HOOK)
    with pytest.raises(ModuleError, match=f"function {fn} needs a lab plugin"):
        _gen().write_lab_registry(load_modules(tmp_path))


def test_real_registry_exact_bakes_cover_bake_modules():
    """Every module with a lab plugin and bake has bake_exact (exact path of preview.bake); rule over all modules.
    The tables from table_layouts belong to modules (bake.writes)."""
    from nlglab.gen import modules as reg

    shorts = dict(reg.EXACT_BAKES)
    for mod_id in reg.BAKE_SITE:
        plugin = next((s for s, mid in reg.PLUGIN_MODULE.items() if mid == mod_id), None)
        if plugin is not None:
            assert plugin in shorts, mod_id
    assert set(reg.table_layouts()) <= {w for ws in reg.BAKE_WRITES.values() for w in ws}


# --- Plan 5a, task 6: required files, bake sets from parity -----------------------------------------------------------

def test_required_files_are_enforced(tmp_path):
    """Every module except the core has lab.py, test_<id>.py and README.md with "## Source and License" (Spec §5.2); the
    error names module and file. The core needs none of this."""
    make(tmp_path, "core", stage="core", hooks={}, glsl=False, params={})
    m = make(tmp_path, "alpha")
    assert {x.id for x in load_modules(tmp_path)} == {"core", "alpha"}
    (m / "test_alpha.py").unlink()
    with pytest.raises(ModuleError, match=r"test_alpha\.py is missing \(module alpha\)"):
        load_modules(tmp_path)
    (m / "test_alpha.py").write_text("", encoding="utf-8")
    (m / "README.md").write_text("# alpha\n\n## Source\n\nLicense is elsewhere.\n", encoding="utf-8")
    with pytest.raises(ModuleError, match=r"README\.md: section \"## Source and License\" is missing \(required, module "
                                          r"alpha\)"):
        load_modules(tmp_path)
    (m / "README.md").unlink()
    with pytest.raises(ModuleError, match=r"README\.md is missing \(module alpha\)"):
        load_modules(tmp_path)


def test_parity_tsv_and_header_from_yaml(tmp_path):
    """Bake sets (parity.sets) give the .tsv for run_tests.sh (pack keys, integers without .0) and
    kModuleParitySets in module and YAML order; without bake sets an empty std::array."""
    for name, angle in (("alpha", 30), ("beta", 0.25)):
        _bake_module(tmp_path, name, selectable=True, creative_role="filter", variants=[f"{name}-a", f"{name}-b"],
                     parity={"sets": [
                         {"name": f"warm400_{name}", "film": "warm400", "output": "neutral", "cct": 5503,
                          "select": f"{name}-b", "values": {f"{name}.angle_deg": angle}},
                         {"name": f"teal100_{name}", "film": "teal100", "output": "lighttable", "cct": 3200,
                          "select": name}]})
    mods = load_modules(tmp_path)
    gen = _gen()
    assert gen.write_module_parity_sets_tsv(mods) == (
        "warm400_alpha\twarm400\tneutral\t5503\talpha-b\talpha.angleDeg=30\n"
        "teal100_alpha\tteal100\tlighttable\t3200\talpha\t\n"
        "warm400_beta\twarm400\tneutral\t5503\tbeta-b\tbeta.angleDeg=0.25\n"
        "teal100_beta\tteal100\tlighttable\t3200\tbeta\t\n")
    h = gen.write_module_parity_sets_h(mods)
    assert ('inline constexpr const char* kModuleParitySets[] = {\n    "warm400_alpha",\n    "teal100_alpha",\n'
            '    "warm400_beta",\n    "teal100_beta",\n};') in h
    reg = gen.write_lab_registry(mods)
    assert "'values': {'alpha.angleDeg': '30'}" in reg and "PARITY_OFF: dict[str, float] = {}" in reg
    # without bake sets
    other = tmp_path / "other"
    make(other, "alpha")
    assert "std::array<const char*, 0> kModuleParitySets{}" in gen.write_module_parity_sets_h(load_modules(other))
    assert gen.write_module_parity_sets_tsv(load_modules(other)) == ""
    # select only own variant or the own ID
    _yaml_update(tmp_path / "beta", parity={"sets": [{"name": "x_beta", "film": "warm400", "output": "neutral",
                                                       "cct": 5503, "select": "alpha-a"}]})
    with pytest.raises(ModuleError, match="neither an own variant"):
        load_modules(tmp_path)


# --- Plan 5a, task 7: lab plugins without a module become modules (R47), lab_only, lab_hook --------------------------

# Frozen reference from before the move (R56: fixed list only as a reference): the eleven lab plugins without a module from
# plugins/__init__.py (REGISTRY) at the start of Plan 5a, short name -> module ID
FORMER_LAB_PLUGINS = {
    "filter": "filter", "aging": "film_aging", "cross-process": "cross_process", "silver-retention": "silver_retention",
    "silver-retention-print": "silver_retention_print", "sandwich": "sandwich", "stack": "stack", "pinhole": "pinhole",
    "starburst": "starburst", "defocus": "defocus", "irradiation": "irradiation",
}


def _lab_param(path: str = "amount", **extra) -> dict:
    d = {"kind": "number", "art": "lab", "default": 0.5, "range": [0, 1], "pack": {"path": path}}
    d.update(extra)
    return d


def _lab_only(root: Path, name: str = "alpha", **over) -> Path:
    """Lab-only toy module: without hooks, stage.glsl and parity, controls art: lab, field ui omitted (default none)."""
    d = dict(stage="scene", hooks={}, lab_only=True, plugin=name, ui=None, parity=None,
             params={"amount": _lab_param()})
    d.update(over)
    d = {k: v for k, v in d.items() if v is not None or k in ("ui", "parity")}  # None: omit the field
    return make(root, name, glsl=False, **d)


def test_lab_only_module_loads(tmp_path):
    _lab_only(tmp_path, lab_hook="scene.frames", params={"amount": _lab_param(), "curve": _lab_param(
        "curve", kind="curve", default=None, optional=True, range=None)})
    (m,) = load_modules(tmp_path)
    assert m.lab_only and m.lab_hook == "scene.frames" and m.ui == "none" and m.parity.empty()
    assert not (m.hooks or m.uniforms or m.inputs or m.textures or m.bake or m.prepass)


@pytest.mark.parametrize("over,parts", [
    ({"hooks": {"scene.light": 10}}, ("'hooks'", "lab_only")),
    ({"uniforms": 1}, ("'uniforms'", "lab_only")),
    ({"inputs": [{"name": "n"}]}, ("'inputs'", "lab_only")),
    ({"params": {"amount": {"kind": "number", "art": "live", "default": 0.5, "range": [0, 1]}}},
     ("'params.amount.art'", "art: lab")),
    ({"params": {"amount": _baked("amount")}}, ("'params.amount.art'", "art: lab")),
    ({"ui": "own"}, ("'ui'", "lab_only")),
    ({"ui": "standard"}, ("'ui'", "lab_only")),
    ({"textures": [{"name": "t", "source": "external"}]}, ("'textures'", "lab_only")),
    ({"reads": ["scene.xyz"]}, ("'reads'", "lab_only")),
    ({"bake": {"site": "exposure", "out": {}, "writes": [], "engine": False}}, ("'bake'", "lab_only")),
    ({"prepass": "Blur", "prepass_h": False}, ("'prepass'", "lab_only")),
    ({"selectable": True, "creative_role": "lab", "variants": []}, ("'selectable'", "lab_only")),
    # Viewfinder fields and parity: test_lab_only_rejects_viewfinder_fields, test_lab_only_rejects_parity
    ({"stage": "core"}, ("'lab_only'", "core")),
    ({"plugin": None}, ("'plugin'", "lab_only")),
])
def test_lab_only_module_rules(tmp_path, over, parts):
    """lab_only: no shader hooks, uniforms, inputs, textures, prepass, no baking and no parity; all controls
    art: lab, ui: none, a lab plugin is required."""
    if over.get("plugin", ...) is None:
        over = dict(over, params={})
    _lab_only(tmp_path, **over)
    _fails(tmp_path, "alpha", *parts)


LAB_ONLY_MSG = "not allowed for lab_only: true"


@pytest.mark.parametrize("over,fld", [
    ({"without_hq": {"amount": 0.0}}, "'without_hq'"),
    ({"viewfinder_set": {"amount": 0.0}}, "'viewfinder_set'"),
    ({"viewfinder": "off"}, "'viewfinder'"),
    ({"viewfinder": "approx"}, "'viewfinder'"),
])
def test_lab_only_rejects_viewfinder_fields(tmp_path, over, fld):
    """Viewfinder fields with lab_only: the lab_only message takes effect before the general rules (without_hq and
    viewfinder_set only with live controls, with lab_only all controls are art: lab; viewfinder: off requires
    viewfinder_set). Final review 5a: Before, the general messages without the cause appeared there."""
    _lab_only(tmp_path, **over)
    msg = _fails(tmp_path, "alpha", fld, LAB_ONLY_MSG)
    assert "live control" not in msg


@pytest.mark.parametrize("parity", [
    {"tests": [PLAY_TEST]},
    {"cases": [{"name": "alpha_play", "settings": {}}]},
    {"off": {"alpha.amount": 0.0}},
    {"sets": [{"name": "warm400_alpha", "film": "warm400", "output": "neutral", "cct": 5503, "select": "alpha"}]},
    {"second_exposure": True},
])
def test_lab_only_rejects_parity(tmp_path, parity):
    """Every entry in parity gives the lab_only message for lab_only, also off, sets and second_exposure (before:
    "only own live controls", "bake sets need selectable", "only for selectable"). An empty parity is allowed."""
    _lab_only(tmp_path, parity=parity)
    msg = _fails(tmp_path, "alpha", "'parity'", LAB_ONLY_MSG)
    assert "selectable" not in msg and "live control" not in msg
    shutil.rmtree(tmp_path / "alpha")
    _lab_only(tmp_path, parity={"cases": [], "tests": [], "off": {}, "sets": [], "second_exposure": False})
    assert load_modules(tmp_path)[0].parity.empty()


@pytest.mark.parametrize("fname", ["stage.glsl", "engine.cpp"])
def test_lab_only_rejects_shader_and_engine_files(tmp_path, fname):
    m = _lab_only(tmp_path)
    (m / fname).write_text("// x\n", encoding="utf-8")
    _fails(tmp_path, fname, "lab_only", "alpha")


@pytest.mark.parametrize("over,parts", [
    ({"lab_hook": "scene.light"}, ("'lab_hook'", "unknown call site")),
    ({"lab_hook": "negative.second"}, ("'lab_hook'", "stage 'scene'")),
])
def test_lab_hook_rules(tmp_path, over, parts):
    _lab_only(tmp_path, **over)
    _fails(tmp_path, "alpha", *parts)


def test_lab_hook_needs_lab_only(tmp_path):
    make(tmp_path, "alpha", stage="scene", hooks={"scene.light": 10}, lab_hook="scene.frames")
    _fails(tmp_path, "'lab_hook'", "only for lab_only")


def test_curve_kind_only_art_lab(tmp_path):
    make(tmp_path, "alpha", params={"c": {"kind": "curve", "art": "baked", "default": None, "optional": True,
                                          "pack": {"path": "c"}}}, plugin="alpha")
    _fails(tmp_path, "'params.c.kind'", "curve")


def test_lab_only_registry_and_lab_hook_function(tmp_path):
    """The lab registry runs lab-only modules with plugin and call site (LAB_ONLY_HOOKS); the function of the
    call site is required in lab.py."""
    m = _lab_only(tmp_path, lab_hook="scene.frames")
    (m / "lab.py").write_text("PLUGIN = object\n\n\ndef scene_frames(v, ctx, u):\n    return v\n", encoding="utf-8")
    text = _gen().write_lab_registry(load_modules(tmp_path))
    assert '"scene.frames": [("alpha", LAB["alpha"].scene_frames)],' in text and '"negative.second": [],' in text
    assert 'LAB_HOOK_INPUTS: dict[str, str] = {"scene.frames": "frames", "negative.second": "sandwich"}' in text
    assert 'PLUGIN_MODULE: dict[str, str] = {"alpha": "alpha"}' in text
    assert 'PLUGIN_CLASSES: dict[str, type] = _plugin_classes({"alpha": "alpha"})' in text
    (m / "lab.py").write_text("PLUGIN = object\n", encoding="utf-8")
    with pytest.raises(ModuleError, match="scene_frames.*lab_hook"):
        _gen().write_lab_registry(load_modules(tmp_path))


def test_lab_only_no_engine_outputs(tmp_path):
    """Generator outputs with and without a lab_only toy module are the same except gen/modules.py (C++, GLSL, Kotlin,
    strings, test lists)."""
    gen = _gen()
    mods_dir = tmp_path / "modules"
    shutil.copytree(REPO / "modules", mods_dir, ignore=shutil.ignore_patterns("__pycache__"))
    before = gen.render_all(load_modules(mods_dir))
    m = _lab_only(mods_dir, "zeta", stage="negative", lab_hook="negative.second",
                  params={"amount": _lab_param(), "mode": _lab_param("mode", kind="enum", default="a",
                                                                     choices=["a", "b"], range=None)})
    (m / "lab.py").write_text("PLUGIN = object\n\n\ndef negative_second(v, ctx, u):\n    return v\n", encoding="utf-8")
    after = gen.render_all(load_modules(mods_dir))
    assert set(before) == set(after)
    changed = sorted(str(rel) for rel in before if before[rel] != after[rel])
    assert changed == [str(gen.LAB_REGISTRY_REL)]
    assert '("zeta", LAB["zeta"].negative_second)' in after[gen.LAB_REGISTRY_REL]


def test_lab_only_not_in_schema_json():
    """schema.json of the app pack (byte-identical) names no lab-only module and none of their plugins; what remains are the
    core plugins and the modules with an engine part."""
    import json

    from nlglab.modules_schema import CORE_PLUGINS

    schema = json.loads((REPO / "core/presets/src/main/assets/packs/schema.json").read_text(encoding="utf-8"))
    mods = load_modules(REPO / "modules")
    lab_only = [m for m in mods if m.lab_only]
    assert lab_only
    for m in lab_only:
        assert m.id not in schema["modules"] and m.plugin not in schema["plugins"], m.id
    engine_plugins = {m.plugin for m in mods if m.plugin and not m.lab_only}
    assert set(schema["plugins"]) <= set(CORE_PLUGINS) | engine_plugins


def test_former_lab_plugins_are_modules():
    """Every plugin from the frozen list has a lab-only module; in general every class in REGISTRY is a
    core plugin (nlglab/plugins) or comes from PLUGIN_CLASSES (modules/<id>/lab.py), and its short name is the field
    plugin of its module."""
    from nlglab.gen import modules as reg
    from nlglab.modules_schema import CORE_PLUGINS, module_spec
    from nlglab.plugins import REGISTRY

    for short, mod_id in FORMER_LAB_PLUGINS.items():
        assert reg.PLUGIN_MODULE.get(short) == mod_id, short
        spec = module_spec(mod_id)
        assert spec.lab_only and spec.plugin == short and (spec.path / "lab.py").is_file(), mod_id
    from_modules = set(reg.PLUGIN_CLASSES.values())
    for ident, cls in REGISTRY.items():
        if cls in from_modules:
            assert cls.__module__.startswith("nlg_modules."), ident
            continue
        assert cls.id.split(".", 2)[-1] in CORE_PLUGINS and cls.__module__.startswith("nlglab.plugins."), ident
    assert {cls.id.split(".", 2)[-1] for cls in REGISTRY.values() if cls not in from_modules} == set(CORE_PLUGINS)
    for short, mod_id in reg.PLUGIN_MODULE.items():
        cls = reg.LAB[mod_id].PLUGIN
        assert cls.id.split(".", 2)[-1] == short and REGISTRY[cls.id] is cls, mod_id


def test_aging_names_distinct():
    """film_aging (lab plugin nlg.op.aging, recipe field core.film_aging) and the shader module aging (fading,
    yellowing) are separate; PLUGIN_MODULE is unique in both directions."""
    from nlglab.gen import modules as reg
    from nlglab.modules_schema import module_spec

    assert "film_aging" != "aging"
    assert reg.PLUGIN_MODULE["aging"] == "film_aging" and module_spec("film_aging").plugin == "aging"
    assert module_spec("aging").plugin is None and not module_spec("aging").lab_only
    assert len(set(reg.PLUGIN_MODULE.values())) == len(reg.PLUGIN_MODULE)


# --- Plan 5a, task 7: review task 6 (keys off, second_exposure) -------------------------------------------------------

@pytest.mark.parametrize("key", ["no", "false", "0", "False", "No"])
def test_parity_bool_like_key_not_read_as_off(tmp_path, key):
    """YAML 1.1 reads no, false and 0 as False or 0; module.yaml always reads keys as text, so none
    of them silently becomes off but is an unknown key."""
    m = make(tmp_path, "alpha", parity=None)
    with open(m / "module.yaml", "a", encoding="utf-8") as f:
        f.write(f"parity:\n  tests: [{PLAY_TEST}]\n  {key}: {{alpha.strength: 0.0}}\n")
    _fails(tmp_path, f"'parity.{key}'", "unknown key")


def test_parity_off_key_plain_and_quoted(tmp_path):
    for i, key in enumerate(("off", "'off'")):
        root = tmp_path / str(i)
        m = make(root, "alpha", parity=None)
        with open(m / "module.yaml", "a", encoding="utf-8") as f:
            f.write(f"parity:\n  tests: [{PLAY_TEST}]\n  {key}: {{alpha.strength: 0.0}}\n")
        (spec,) = load_modules(root)
        assert spec.parity.off == {"alpha.strength": 0.0}


def test_module_yaml_keys_are_text_values_unchanged():
    """The loader changes only keys: values like true, 0 or null stay resolved."""
    from nlglab.modules_schema import load_yaml

    assert load_yaml("on: true\nno: 0\n1: null\n'x': off\n") == {"on": True, "no": 0, "1": None, "x": False}


def test_parity_second_exposure_schema(tmp_path):
    _bake_module(tmp_path, "alpha", selectable=True, creative_role="capture", variants=["alpha-a"],
                 parity={"tests": [PLAY_TEST], "second_exposure": True})
    (m,) = load_modules(tmp_path)
    assert m.parity.second_exposure
    assert 'PARITY_SECOND_EXPOSURE: tuple[str, ...] = ("alpha",)' in _gen().write_lab_registry([m])
    _yaml_update(tmp_path / "alpha", parity={"tests": [PLAY_TEST], "second_exposure": "ja"})
    _fails(tmp_path, "'parity.second_exposure'", "bool")
    d = yaml.safe_load((tmp_path / "alpha" / "module.yaml").read_text(encoding="utf-8"))
    for k in ("creative_role", "variants"):
        del d[k]
    d.update(selectable=False, parity={"tests": [PLAY_TEST], "second_exposure": True})
    (tmp_path / "alpha" / "module.yaml").write_text(yaml.safe_dump(d), encoding="utf-8")
    _fails(tmp_path, "'parity.second_exposure'", "selectable")


def test_parity_second_exposure_from_module_yaml():
    """The further exposure of the parity cases comes from parity.second_exposure (multiple exposure), no longer from
    a constant in lab.py."""
    from nlglab.gen import modules as reg

    mods = load_modules(REPO / "modules")
    assert reg.PARITY_SECOND_EXPOSURE == tuple(m.id for m in mods if m.parity.second_exposure)
    assert "multi_exposure" in reg.PARITY_SECOND_EXPOSURE
    for m in mods:
        if (m.path / "lab.py").is_file():
            assert "PARITY_SECOND_EXPOSURE" not in (m.path / "lab.py").read_text(encoding="utf-8"), m.id


# --- Plan 5b, task 2: prepasses in the module folder, scope, device limit ------------------------------------------

def _write(path: Path, text: str = "// x\n") -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")
    return path


def test_prepass_files_need_module_prefix(tmp_path):
    """All files in prepass/ begin with the module ID (<id>.h, <id>_src.frag …) and have an allowed extension."""
    m = _prepass_module(tmp_path)
    _write(m / "prepass" / "alpha_src.frag")
    _write(m / "prepass" / "alpha.cpp")
    _write(m / "prepass" / "alpha_common.glsl")
    load_modules(tmp_path)
    bad = _write(m / "prepass" / "halo_src.frag")
    _fails(tmp_path, "halo_src.frag", "module id", "alpha")
    bad.unlink()
    bad = _write(m / "prepass" / "alphabet.h")  # prefix without separator does not count
    _fails(tmp_path, "alphabet.h", "module id")
    bad.unlink()
    bad = _write(m / "prepass" / "alpha.txt")
    _fails(tmp_path, "alpha.txt", ".frag")
    bad.unlink()
    _write(m / "prepass" / "alpha_sub" / "alpha.h")  # no subfolder
    _fails(tmp_path, "alpha_sub", "prepass/")


def test_prepass_shader_names_unique(tmp_path):
    """Shader base names (<name>.<ext> → <name>_<ext>) are unique across all modules and against engine/shaders."""
    _prepass_module(tmp_path, "a")
    b = _prepass_module(tmp_path, "a_b", order=20)
    _write(tmp_path / "a" / "prepass" / "a_b_src.frag")
    _write(b / "prepass" / "a_b_src.frag")
    _fails(tmp_path, "a_b_src_frag", "unique")
    (b / "prepass" / "a_b_src.frag").unlink()
    load_modules(tmp_path)
    # against the central shaders: meter.frag is in engine/shaders
    assert (REPO / "engine" / "shaders" / "meter.frag").is_file()
    m = _prepass_module(tmp_path, "meter", order=30)
    _write(m / "prepass" / "meter.frag")
    _fails(tmp_path, "meter_frag", "engine/shaders")
    # Includes (.glsl) are not shaders of their own and do not share the namespace
    (m / "prepass" / "meter.frag").unlink()
    _write(m / "prepass" / "meter_common.glsl")
    load_modules(tmp_path)


def test_prepass_class_declared_in_module(tmp_path):
    """prepass: <class> requires class <class> in modules/<id>/prepass/*.h or an entry in
    SHARED_PREPASS_CLASSES."""
    import nlglab.modules_schema as schema

    m = make(tmp_path, "alpha", glsl=False, hooks={}, prepass="Blur", prepass_h=False)
    _fails(tmp_path, "'prepass'", "class Blur", "SHARED_PREPASS_CLASSES")
    _write(m / "prepass" / "alpha.h", "class Other : public Prepass {};\n")
    _fails(tmp_path, "'prepass'", "class Blur")
    _write(m / "prepass" / "alpha.cpp", "class Blur;\n")  # only header files count
    _fails(tmp_path, "'prepass'", "class Blur")
    _write(m / "prepass" / "alpha_fwd.h", "class Blur;\nclass Blur ;\n")  # forward declaration is not enough
    _fails(tmp_path, "'prepass'", "class Blur")
    _write(m / "prepass" / "alpha_blur.h", "// prepass\nclass Blur final : public Prepass {};\n")
    assert load_modules(tmp_path)[0].prepass == "Blur"
    shutil.rmtree(m / "prepass")
    with pytest.MonkeyPatch.context() as mp:
        mp.setattr(schema, "SHARED_PREPASS_CLASSES", ("Blur",))
        assert load_modules(tmp_path)[0].prepass == "Blur"


def test_prepass_code_lives_in_modules():
    """Final state Plan 5b, task 4: prepass code is in the module folder. In engine/src/film/*.h no class inherits from
    Prepass except the shared TileBlurPrepass; the old prepass shaders are missing in engine/shaders; every class from
    prepass: is declared in the own prepass/ or shared; PENDING_PREPASS_CLASSES no longer exists."""
    import nlglab.modules_schema as schema

    assert not hasattr(schema, "PENDING_PREPASS_CLASSES")
    assert schema.SHARED_PREPASS_CLASSES == ("TileBlurPrepass",)
    core = {}
    for h in sorted((REPO / "engine" / "src" / "film").glob("*.h")):
        for cls in re.findall(r"\bclass\s+(\w+)\s*(?:final\s*)?:\s*public\s+Prepass\b", h.read_text(encoding="utf-8")):
            core[cls] = h.name
    assert core == {"TileBlurPrepass": "tile_blur_prepass.h"}, core
    for old in ("halo_src.frag", "halo_blur.frag", "dens_src.frag", "mackie_src.frag", "optics_src.frag",
                "optics_scale.frag", "expo_src.frag"):
        assert not (REPO / "engine" / "shaders" / old).exists(), old
    assert not (REPO / "engine" / "src" / "film" / "adjacency.h").exists()
    mods = load_modules(REPO / "modules")
    used = {m.prepass for m in mods if m.prepass}
    assert set(schema.SHARED_PREPASS_CLASSES) <= used
    for m in mods:
        if not m.prepass:
            continue
        if m.prepass in schema.SHARED_PREPASS_CLASSES:
            # Shared class: not declared in the module folder, but the configuration is there
            assert not [h for h in REPO.glob("modules/*/prepass/*.h")
                        if re.search(rf"\bclass\s+{m.prepass}\b(?!\s*;)", h.read_text(encoding="utf-8"))], m.id
            assert (m.path / "prepass" / f"{m.id}.cpp").is_file(), m.id
        else:
            assert (m.path / "prepass" / f"{m.id}.h").is_file(), m.id
    # The three users of the common class with their source shader in the module folder
    tile_blur = {m.id for m in mods if m.prepass == "TileBlurPrepass"}
    assert tile_blur == {"adjacency", "sabattier_film", "sabattier_paper"}
    for mid in sorted(tile_blur):
        assert (REPO / "modules" / mid / "prepass" / f"{mid}_src.frag").is_file(), mid


def test_shared_prepass_scopes_match_classes():
    """Review task 4 (Plan 5b): Every shared class has exactly one scope, SHARED_PREPASS_SCOPES and
    SHARED_PREPASS_CLASSES have the same keys."""
    import nlglab.modules_schema as schema

    assert set(schema.SHARED_PREPASS_SCOPES) == set(schema.SHARED_PREPASS_CLASSES)
    assert len(schema.SHARED_PREPASS_CLASSES) == len(set(schema.SHARED_PREPASS_CLASSES))
    assert set(schema.SHARED_PREPASS_SCOPES.values()) <= {"global", "tile"}


def test_shared_prepass_class_allowed(tmp_path):
    """A shared class (SHARED_PREPASS_CLASSES, today TileBlurPrepass) needs no header file in the module folder; the
    factory in engine.cpp must still name it. Any other class without a header file stays an error."""
    m = make(tmp_path, "alpha", glsl=False, hooks={}, prepass="TileBlurPrepass", scope="tile")
    assert not (m / "prepass").exists()
    assert load_modules(tmp_path)[0].prepass == "TileBlurPrepass"
    _yaml_update(m, prepass="TileBlur")
    _fails(tmp_path, "'prepass'", "class TileBlur", "SHARED_PREPASS_CLASSES")


def test_tile_blur_prepass_needs_tile_scope(tmp_path):
    """prepass: TileBlurPrepass requires scope: tile, because the class computes per strip (scope() = Tile). The three
    modules in the repository satisfy that."""
    m = make(tmp_path, "alpha", glsl=False, hooks={}, prepass="TileBlurPrepass", scope="global")
    _fails(tmp_path, "'scope'", "TileBlurPrepass", "tile")
    _yaml_update(m, scope="tile")
    assert load_modules(tmp_path)[0].scope == "tile"
    for mod in load_modules(REPO / "modules"):
        if mod.prepass == "TileBlurPrepass":
            assert mod.scope == "tile", mod.id


# Includes from the core (engine/src) into module folders (Plan 5b, scope cut 4): only these modules, with a reason.
# A new module needs no entry, because the registry creates its prepass.
CORE_MODULE_INCLUDES = {
    "scene_optics": "Bokeh, 2a scope cut 5",
    "multi_exposure": "Viewfinder holds the class, 2b scope cut 2",
}
_INCLUDE_RE = re.compile(r'^\s*#\s*include\s+"([^"]+)"', re.M)


def test_module_includes_from_core_are_listed():
    """Code in engine/src includes from modules/ only header files of the modules in CORE_MODULE_INCLUDES, and every module
    there is also included. An include counts as a module include if the path is under modules/
    (#include "<module>/…"). engine/tests may include all modules and does not count."""
    used: dict[str, list[str]] = {}
    for f in sorted((REPO / "engine" / "src").rglob("*")):
        if f.suffix not in (".h", ".hpp", ".cpp", ".cc", ".c") or not f.is_file():
            continue
        for inc in _INCLUDE_RE.findall(f.read_text(encoding="utf-8", errors="replace")):
            if "/" in inc and (REPO / "modules" / inc).is_file():
                used.setdefault(inc.split("/")[0], []).append(f"{f.relative_to(REPO)}: {inc}")
    extra = {m: v for m, v in used.items() if m not in CORE_MODULE_INCLUDES}
    assert not extra, f"Core includes module folders that are not in CORE_MODULE_INCLUDES: {extra}"
    assert set(used) == set(CORE_MODULE_INCLUDES), f"included: {sorted(used)}"
    # The two known places (FilmExtras::set_view_bokeh; viewfinder and FilmPass hold or include
    # MultiExposure)
    assert "engine/src/film/film_extras.cpp: scene_optics/prepass/scene_optics.h" in used["scene_optics"]
    assert "engine/src/viewfinder/viewfinder.h: multi_exposure/prepass/multi_exposure.h" in used["multi_exposure"]
    assert "engine/src/film/film_pass.cpp: multi_exposure/prepass/multi_exposure.h" in used["multi_exposure"]


def test_retired_manifest_keys_match_tables_cpp():
    """RETIRED_MANIFEST_KEYS (lab) and the list in load_from_directory (engine/src/film/tables.cpp) are equal: Both
    reject the same old manifests."""
    from nlglab.modules_schema import RETIRED_MANIFEST_KEYS

    text = (REPO / "engine" / "src" / "film" / "tables.cpp").read_text(encoding="utf-8")
    found = re.findall(r"for\s*\(\s*const\s+char\s*\*\s*key\s*:\s*\{([^}]*)\}\s*\)", text)
    assert len(found) == 1, found
    assert tuple(re.findall(r'"([^"]+)"', found[0])) == RETIRED_MANIFEST_KEYS


def test_prepass_scope_required(tmp_path):
    """scope: global | tile is required for prepass and forbidden without prepass."""
    m = make(tmp_path, "alpha", glsl=False, hooks={}, prepass="Blur", scope=None)
    _fails(tmp_path, "'scope'", "required", "global, tile")
    _yaml_update(m, scope="streifen")
    _fails(tmp_path, "'scope'", "streifen")
    _yaml_update(m, scope="tile")
    assert load_modules(tmp_path)[0].scope == "tile"
    shutil.rmtree(m)
    make(tmp_path, "alpha", scope="global")
    _fails(tmp_path, "'scope'", "only allowed for prepass")
    shutil.rmtree(tmp_path / "alpha")
    # the modules in the repository: like scope() of the classes
    scopes = {m.id: m.scope for m in load_modules(REPO / "modules") if m.prepass}
    assert {k: scopes[k] for k in ("scene_optics", "halation", "sabattier_film", "adjacency", "sabattier_paper")} == {
        "scene_optics": "global", "halation": "global", "sabattier_film": "tile", "adjacency": "tile",
        "sabattier_paper": "tile"}


def test_global_prepass_must_not_read_tile(tmp_path):
    """A prepass with scope: global that reads the texture of a per-strip prepass aborts the generator (like
    check_prepass_scopes at runtime). Tile reads Global or Tile is allowed."""
    a = _prepass_module(tmp_path, "alpha", order=10)
    b = _prepass_module(tmp_path, "beta", order=20)
    _yaml_update(a, scope="tile")
    _yaml_update(b, scope="global", reads=["alpha.img"])
    with pytest.raises(ModuleError) as e:
        _gen().write_module_registry_cpp(load_modules(tmp_path))
    assert "prepass beta (global) reads alpha.img of a per-strip prepass" in str(e.value)
    _yaml_update(b, scope="tile")
    _gen().write_module_registry_cpp(load_modules(tmp_path))
    _yaml_update(a, scope="global")
    _yaml_update(b, scope="global")
    _gen().write_module_registry_cpp(load_modules(tmp_path))


def test_prepass_scope_emitted(tmp_path):
    """The generator writes the scope per entry of prepass_table: prepass_scope(i) in module_registry.cpp,
    declared in module_ids.h; without prepasses always Global."""
    a = _prepass_module(tmp_path, "alpha", order=10)
    _prepass_module(tmp_path, "beta", order=20)
    _yaml_update(a, scope="tile")
    gen = _gen()
    mods = load_modules(tmp_path)
    reg = gen.write_module_registry_cpp(mods)
    assert "constexpr PrepassScope kScopes[] = {\n    PrepassScope::Tile,  // alpha\n    PrepassScope::Global,  // beta\n};" \
        in reg
    assert "PrepassScope prepass_scope(int i) {" in reg
    assert "enum class PrepassScope;\nPrepassScope prepass_scope(int i);" in gen.write_module_ids_h(mods)
    shutil.rmtree(tmp_path / "alpha")
    shutil.rmtree(tmp_path / "beta")
    make(tmp_path, "core", glsl=False, stage="core", hooks={})
    reg = gen.write_module_registry_cpp(load_modules(tmp_path))
    assert "PrepassScope prepass_scope(int) { return PrepassScope::Global; }" in reg
    # State in the repository: order of prepass_table. Every entry carries the scope from module.yaml, in the
    # order that the generator assigns.
    reg = (REPO / "engine" / "src" / "film" / "gen" / "module_registry.cpp").read_text(encoding="utf-8")
    body = reg[reg.index("constexpr PrepassScope kScopes[]"):]
    body = body[:body.index("};")]
    emitted = re.findall(r"PrepassScope::(\w+),  // (\w+)", body)
    pre = gen._prepass_modules(load_modules(REPO / "modules"))
    assert emitted == [(m.scope.capitalize(), m.id) for m in pre]
    # The known prepasses as a subsequence (new modules may come before or in between)
    known = [("Global", "scene_optics"), ("Global", "halation"), ("Tile", "sabattier_film"), ("Tile", "adjacency"),
             ("Tile", "sabattier_paper")]
    rest = iter(emitted)
    assert all(k in rest for k in known), emitted


def test_film_texture_count_emitted(tmp_path):
    """kFilmTextureCount = CORE_TEXTURES + number of module textures (module_uniforms.h); FilmPass::create checks it against
    the limit of the device."""
    _prepass_module(tmp_path, "alpha")
    gen = _gen()
    h = gen.write_module_uniforms_h(load_modules(tmp_path))
    assert f"inline constexpr uint32_t kFilmTextureCount = {CORE_TEXTURES + 1};" in h
    shutil.rmtree(tmp_path / "alpha")
    make(tmp_path, "core", glsl=False, stage="core", hooks={})
    h = gen.write_module_uniforms_h(load_modules(tmp_path))
    assert f"inline constexpr uint32_t kFilmTextureCount = {CORE_TEXTURES};" in h


def test_lab_only_has_no_prepass_dir(tmp_path):
    """A lab-only module has no folder prepass/ (no counterpart in the engine)."""
    m = _lab_only(tmp_path)
    load_modules(tmp_path)
    _write(m / "prepass" / "alpha.h")
    _fails(tmp_path, "prepass", "lab_only")


def test_prepass_dir_without_prepass_needs_readme(tmp_path):
    """A folder prepass/ without field prepass is code for callers (multi_exposure, task 3); the README explains it."""
    m = make(tmp_path, "alpha")
    _write(m / "prepass" / "alpha.h", "class Alpha {};\n")
    _fails(tmp_path, "README.md", "prepass/")
    _write(m / "README.md", "# alpha\n\nThe code in prepass/ is for the viewfinder.\n\n## Source and License\n\nToy module.\n")
    load_modules(tmp_path)


# --- Plan 5b, task 6: list schema, namespace of the pack keys, bake set values --------------------------------------

def _set_module(root: Path, mid: str = "alpha", **set_over) -> Path:
    s = {"name": f"warm400_{mid}", "film": "warm400", "output": "neutral", "cct": 5503, "select": f"{mid}-a"}
    s.update(set_over)
    return _bake_module(root, mid, selectable=True, creative_role="filter", variants=[f"{mid}-a"],
                        params={"angle_deg": _baked("angleDeg"), "mode": {"kind": "enum", "art": "baked",
                                                                          "default": "a", "choices": ["a", "b"],
                                                                          "pack": {"path": "mode"}}},
                        parity={"sets": [s]})


@pytest.mark.parametrize("bad", [" ", "\t", "\n", "*", "?", "[", "]"])
@pytest.mark.parametrize("where", ["name", "film", "output", "select", "value", "key"])
def test_parity_set_values_no_space_or_glob(tmp_path, where, bad):
    """Bake sets (parity.sets): name, film, output, selection and block values without whitespace and without *?[]
    (engine/run_tests.sh passes them to printf unquoted); message with module, set and value. The repo passes."""
    value = f"x{bad}y"
    if where == "value":
        _set_module(tmp_path, values={"alpha.mode": value})
    elif where == "key":
        _set_module(tmp_path, values={f"alpha.angle{bad}deg": 0.5})
        value = f"alpha.angle{bad}deg"
    else:
        _set_module(tmp_path, **{where: value})
    set_name = value if where == "name" else "warm400_alpha"
    _fails(tmp_path, "whitespace or one of the characters *?[]", "module alpha", f"set {set_name}", repr(value))


def test_parity_set_values_repo_ok():
    rows = _gen().write_module_parity_sets_tsv(load_modules(REPO / "modules")).splitlines()
    assert rows
    for row in rows:
        fields = row.split("\t")
        assert len(fields) == 6, row
        for f in fields[:5] + fields[5].split(" "):
            assert not re.search(r"[\s*?\[\]]", f), row


def test_list_schema_emitted():
    """Registry (C++), lab and Kotlin contain the schema of dodge.strokes from module.yaml."""
    from nlglab.gen import modules as reg
    from nlglab.modules_schema import list_schema_dict

    gen = _gen()
    mods = load_modules(REPO / "modules")
    items = {m.id: m for m in mods}["dodge"].params["strokes"].items
    assert [k for k, _ in gen.list_schemas(mods)] == ["dodge-burn.strokes"]
    cpp = gen.write_module_registry_cpp([m for m in mods if not m.lab_only])
    assert '{"dodge-burn.strokes", 16, "stroke", "strokes", kListFields_0, 5},' in cpp
    assert '{"points", ListFieldKind::Points, false, -100.0, 100.0, 1, 64, "mm", nullptr, 0},' in cpp
    assert '{"exposure", ListFieldKind::Enum, true, 0.0, 0.0, 0, 0, "", kListChoices_0_4, 3},' in cpp
    assert 'const char* const kListChoices_0_4[] = {"both", "soft", "hard"};' in cpp
    assert reg.LIST_SCHEMAS == {"dodge-burn.strokes": list_schema_dict(items)}
    assert "LIST_SCHEMAS: dict[str, dict] = {" in gen.write_lab_registry(mods)
    kt = gen.write_module_catalog_kt(mods)
    assert ('"dodge-burn.strokes" to ListSchema(maxItems = 16, noun = "stroke", nounPlural = "strokes", '
            'fields = listOf(') in kt
    assert ('ListField("ev", ListFieldKind.NUMBER, optional = true, range = -3.0..3.0, minCount = 0, maxCount = 0, '
            'unit = "", choices = emptyList()),') in kt
    # without lists: empty tables
    other = [m for m in mods if m.id != "dodge"]
    assert "*count = 0;" in gen._list_schemas_cpp(other)[1]
    assert "val LIST_SCHEMAS: Map<String, ListSchema> = emptyMap()" in gen.write_module_catalog_kt(other)


def test_generic_list_checker_tmp_module(tmp_path):
    """General checker (module_bake.check_list) with the schema of a toy module (second list): messages like
    pack_list_schema_generic (engine) and ModuleValueCheckTest.genericListSchema (app)."""
    from nlglab.module_bake import bound_text, check_list
    from nlglab.modules_schema import list_schema_dict

    _bake_module(tmp_path, "alpha", selectable=True, creative_role="filter", variants=["alpha-a"],
                 params={"marks": _list_param()})
    mods = load_modules(tmp_path)
    gen = _gen()
    ((key, items),) = gen.list_schemas(mods)
    assert key == "alpha.marks"
    schema = list_schema_dict(items)
    assert "'alpha.marks': " + repr(schema) in gen.write_lab_registry(mods)
    cases = [
        ([{"x": 0, "mode": "b"}, {"x": 2.25, "mode": "a", "pts": [[0, 1]], "extra": 1}], None),
        ([], None),
        ([{"x": 0, "mode": "a"}] * 3, "alpha.marks: at most 2 marks"),
        ([1], "alpha.marks[0]: mark must be an object"),
        ([{}], "alpha.marks[0].mode: a or b expected"),
        ([{"mode": "a"}], "alpha.marks[0].x: number in -1.5 to 2.25 expected"),
        ([{"x": 3, "mode": "a"}], "alpha.marks[0].x: number in -1.5 to 2.25 expected"),
        ([{"x": "1", "mode": "a"}], "alpha.marks[0].x: number in -1.5 to 2.25 expected"),
        ([{"x": 0}], "alpha.marks[0].mode: a or b expected"),
        ([{"x": 0, "mode": "c"}], "alpha.marks[0].mode: a or b expected"),
        ([{"x": 0, "mode": "a", "pts": [[0, 0], [1, 1]]}], "alpha.marks[0].pts: 0 to 1 points expected"),
        ([{"x": 0, "mode": "a", "pts": None}], "alpha.marks[0].pts: 0 to 1 points expected"),
        ([{"x": 0, "mode": "a", "pts": [[0, 2]]}], "alpha.marks[0].pts[0]: point [x, y] in 0 to 1 px expected"),
        ([{"x": 0, "mode": "a"}, {"x": 0, "mode": "a", "pts": [[0.5]]}],
         "alpha.marks[1].pts[0]: point [x, y] in 0 to 1 px expected"),
    ]
    for value, want in cases:
        if want is None:
            check_list(key, value, schema)
        else:
            with pytest.raises(ValueError) as e:
                check_list(key, value, schema)
            assert str(e.value) == want
    assert [bound_text(x) for x in (50.0, -3.0, -0.5, 2.25, 0.001)] == ["50", "-3", "-0.5", "2.25", "0.001"]


def test_pack_key_clashes_with_other_module(tmp_path):
    """A pack key <plugin>.<path> must not equal a recipe name <module>.<control> of another module
    (scope cut 10), also checked for lab-only modules; the message names both modules."""
    _bake_module(tmp_path, "beta", plugin="gamma", params={"amount": _baked("amount")})
    _bake_module(tmp_path, "alpha", plugin="beta", params={"x": _baked("amount")})
    _fails(tmp_path, "'params.x.pack.path'", "pack key 'beta.amount'", "module alpha", "module beta",
           "recipe name")
    # the same with a lab-only module
    shutil.rmtree(tmp_path / "alpha")
    _lab_only(tmp_path, "alpha", plugin="beta", params={"amount": _lab_param("amount")})
    _fails(tmp_path, "pack key 'beta.amount'", "module alpha", "module beta")
    # in the own module the equality is allowed (plugin equal to the ID)
    shutil.rmtree(tmp_path / "alpha")
    shutil.rmtree(tmp_path / "beta")
    _bake_module(tmp_path, "beta", plugin="beta", params={"amount": _baked("amount")})
    assert load_modules(tmp_path)[0].plugin == "beta"


def test_repo_pack_keys_disjoint():
    """In the repo no pack key equals a pack key or recipe name of another module (aging.years of the
    lab module film_aging next to the shader module aging)."""
    from nlglab.modules_schema import pack_key, qualified

    mods = load_modules(REPO / "modules")
    owner: dict[str, set[str]] = {}
    for m in mods:
        for n, p in m.params.items():
            owner.setdefault(qualified(m, n), set()).add(m.id)
            if p.pack is not None and (p.pack.plugin or m.plugin):
                owner.setdefault(pack_key(m, n), set()).add(m.id)
    packs = {pack_key(m, n) for m in mods for n, p in m.params.items() if p.pack is not None
             and (p.pack.plugin or m.plugin)}
    assert "aging.years" in packs
    assert all(len(owner[k]) == 1 for k in packs), [(k, owner[k]) for k in packs if len(owner[k]) > 1]


def test_pack_key_clashes_with_pack_key(tmp_path):
    """Pack key equals pack key (scope cut 10): A second module of stage core points with pack.plugin to
    the same core plugin (CORE_PLUGINS) and the same path as the core; the message names both modules."""
    amount = {"kind": "number", "art": "baked", "default": 1.0, "range": [0, 2],
              "pack": {"plugin": "reciprocity", "path": "amount"}}
    make(tmp_path, "core", glsl=False, stage="core", hooks={}, params={"amount": amount})
    make(tmp_path, "kern", glsl=False, stage="core", hooks={}, params={"menge": amount})
    _fails(tmp_path, "pack key 'reciprocity.amount'", "module core", "module kern", "equals the pack key")
    # other path: no clash
    _yaml_update(tmp_path / "kern", params={"menge": dict(amount, pack={"plugin": "reciprocity", "path": "menge"})})
    assert len(load_modules(tmp_path)) == 2


def test_list_needs_selectable(tmp_path):
    """A list (kind: list) in a non-selectable module is rejected by the generator: Its schema is given by engine, lab and
    app only for selectable modules (list_schemas), it would be checked nowhere (review task 6)."""
    _bake_module(tmp_path, "alpha", params={"marks": _list_param()})
    _fails(tmp_path, "'params.marks.kind'", "selectable: true", "module alpha", "list_schemas")
    shutil.rmtree(tmp_path / "alpha")
    _bake_module(tmp_path, "alpha", params={"marks": _list_param()}, **LIST_OWNER)
    (m,) = load_modules(tmp_path)
    assert m.selectable and m.params["marks"].kind == "list"


# --- Plan 5b, task 7: own Compose card in the module folder (ui/) ----------------------------------------------------

TUNE_SIG = "info: ModuleInfo, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, edit: SettingsEdit"
EFFECT_SIG = "info: ModuleInfo, look: Look, onLook: (Look) -> Unit"


def _ui_card(m: Path, name: str, sig: str = TUNE_SIG, package: str | None = None, fn: str | None = None) -> Path:
    """modules/<id>/ui/<Pascal>Card.kt with package app.nlg.modules.<id> and @Composable fun <Pascal>Card(sig). Without
    title in module.yaml it sets one (de/en), because with ui/ it is required (acceptance U3)."""
    from nlglab.modules_schema import pascal

    if "title" not in yaml.safe_load((m / "module.yaml").read_text(encoding="utf-8")):
        _yaml_update(m, title={"de": f"Titel {name}", "en": f"Title {name}"})
    d = m / "ui"
    d.mkdir(exist_ok=True)
    f = d / f"{pascal(name)}Card.kt"
    f.write_text(f"package {package or 'app.nlg.modules.' + name}\n\nimport androidx.compose.runtime.Composable\n\n"
                 f"@Composable\nfun {fn or pascal(name) + 'Card'}({sig}) {{\n}}\n", encoding="utf-8")
    return f


def test_pascal_of_module_id():
    from nlglab.modules_schema import pascal

    assert [pascal(x) for x in ("alpha", "light_leak", "sabattier_paper", "a2b")] == [
        "Alpha", "LightLeak", "SabattierPaper", "A2b"]


def test_ui_dir_needs_ui_own(tmp_path):
    """ui/ only with ui: own (standard cards come from the generator) and not with lab_only; with ui: own the
    module loads and remembers the own card (own_card). Modules with ui: own without ui/ keep the card in the core."""
    m = make(tmp_path, "alpha", ui="standard", title={"de": "A", "en": "A"})
    _ui_card(m, "alpha")
    _fails(tmp_path, "'ui'", "ui/", "ui: own", "standard", "module alpha")
    _yaml_update(m, ui="own")
    (spec,) = load_modules(tmp_path)
    assert spec.own_card
    shutil.rmtree(m / "ui")
    (spec,) = load_modules(tmp_path)
    assert spec.ui == "own" and not spec.own_card
    shutil.rmtree(m)
    lab = _lab_only(tmp_path, "alpha")
    _ui_card(lab, "alpha")
    _fails(tmp_path, "'ui'", "ui/", "lab_only", "module alpha")
    # ui is a file instead of a folder
    shutil.rmtree(lab)
    m = make(tmp_path, "alpha")
    (m / "ui").write_text("", encoding="utf-8")
    _fails(tmp_path, "ui", "folder", "module alpha")


def test_ui_card_name_and_package(tmp_path):
    """ui/ contains exactly one file <Pascal(id)>Card.kt with package app.nlg.modules.<id> and a @Composable fun
    <Pascal(id)>Card(…); further .kt files only with the prefix <Pascal(id)>, nothing else (hidden files do not
    count). Checked by text search for package and function name."""
    m = make(tmp_path, "light_leak", plugin="light-leak")
    card = _ui_card(m, "light_leak")
    assert card.name == "LightLeakCard.kt"
    helper = m / "ui" / "LightLeakMath.kt"
    helper.write_text("package app.nlg.modules.light_leak\n", encoding="utf-8")
    (m / "ui" / ".DS_Store").write_text("", encoding="utf-8")
    (spec,) = load_modules(tmp_path)
    assert spec.own_card
    # every .kt in ui/ in the package of the module, not only the card
    for bad in ("package app.nlg.modules.other\n", "package app.nlg.modules.light_leak.sub\n", "object LightLeakMath\n"):
        helper.write_text(bad, encoding="utf-8")
        _fails(tmp_path, "LightLeakMath.kt", "package app.nlg.modules.light_leak", "module light_leak")
    helper.write_text("package app.nlg.modules.light_leak\n", encoding="utf-8")
    assert load_modules(tmp_path)[0].own_card
    # card is missing
    card.unlink()
    _fails(tmp_path, "LightLeakCard.kt", "is missing", "module light_leak")
    # wrong package
    _ui_card(m, "light_leak", package="app.nlg.modules.other")
    _fails(tmp_path, "LightLeakCard.kt", "package app.nlg.modules.light_leak", "module light_leak")
    # wrong function name, missing @Composable
    _ui_card(m, "light_leak", fn="LeakCard")
    _fails(tmp_path, "LightLeakCard.kt", "@Composable fun LightLeakCard(", "module light_leak")
    card.write_text("package app.nlg.modules.light_leak\n\nfun LightLeakCard(" + TUNE_SIG + ") {}\n",
                    encoding="utf-8")
    _fails(tmp_path, "@Composable fun LightLeakCard(")
    # with visibility and line break allowed
    card.write_text("package app.nlg.modules.light_leak\n\n@Composable\ninternal fun LightLeakCard(\n    " + TUNE_SIG +
                    ") {}\n", encoding="utf-8")
    assert load_modules(tmp_path)[0].own_card
    # further file without prefix, file with another extension, subfolder
    for bad in ("Helper.kt", "LightLeakNotes.md", "LightLeakSub"):
        f = m / "ui" / bad
        if bad.endswith("Sub"):
            f.mkdir()
        else:
            f.write_text("", encoding="utf-8")
        _fails(tmp_path, bad, "LightLeak", "module light_leak")
        shutil.rmtree(f) if f.is_dir() else f.unlink()
    assert load_modules(tmp_path)[0].own_card


def test_own_cards_kotlin_lists_ui_dirs(tmp_path):
    """ModuleOwnCards.kt: ids names the modules with ui/ in module order, Tune calls the cards of the non-selectable,
    Effect those of the selectable modules (signatures like ModuleCards and SelectableModuleGroups). Empty without ui/, as today
    in the repo if no module there has ui/. For the repo: ids equal to the folders modules/*/ui, the checked-in file
    equal to the generated one."""
    gen = _gen()
    _ui_card(make(tmp_path, "tune_b", hooks={"exposure.logh": 20}), "tune_b")
    _ui_card(make(tmp_path, "tune_a", hooks={"exposure.logh": 10}), "tune_a")
    make(tmp_path, "own_core", hooks={"exposure.logh": 30})  # ui: own without ui/: card in the core, no call
    eff = _bake_module(tmp_path, "effekt", selectable=True, creative_role="filter", variants=["effekt-a"],
                       params={"angle_deg": _baked("angleDeg", label=_DE_EN)})  # label with ui/ required (U3)
    _ui_card(eff, "effekt", EFFECT_SIG)
    mods = load_modules(tmp_path)
    kt = gen.write_module_own_cards_kt(mods)
    assert kt.startswith(gen.GENERATED_NOTE + "package app.nlg.core.lookui.gen\n")
    ids = [m.id for m in mods if m.own_card]
    assert ids == ["tune_a", "tune_b", "effekt"]
    assert "    val ids: List<String> = listOf(" + ", ".join(f'"{i}"' for i in ids) + ")" in kt
    tune = kt[kt.index("fun Tune("):kt.index("fun Effect(")]
    effect = kt[kt.index("fun Effect("):]
    assert "fun Tune(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, edit: SettingsEdit) {" in tune
    assert tune.index("TuneACard(") < tune.index("TuneBCard(")
    assert '        app.nlg.modules.tune_a.TuneACard(info("tune_a"), s, d, edit)' in tune
    assert '        app.nlg.modules.tune_b.TuneBCard(info("tune_b"), s, d, edit)' in tune
    assert "fun Effect(look: Look, onLook: (Look) -> Unit) {" in effect
    assert '        app.nlg.modules.effekt.EffektCard(info("effekt"), look, onLook)' in effect
    assert "EffektCard" not in tune and "TuneACard" not in effect
    assert "own_core" not in kt
    assert "private fun info(id: String): ModuleInfo = ModuleCatalog.MODULES.first { it.id == id }" in kt
    # without modules with ui/: empty list, empty bodies, no imports from the catalog
    empty = gen.write_module_own_cards_kt([m for m in mods if not m.own_card])
    assert "    val ids: List<String> = emptyList()" in empty
    assert "fun Tune(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, edit: SettingsEdit) {\n    }" in empty
    assert "fun Effect(look: Look, onLook: (Look) -> Unit) {\n    }" in empty
    assert "ModuleCatalog" not in empty and "ModuleInfo" not in empty
    # Repo: own_card follows the folders modules/*/ui (from the file system), without a fixed list; the checked-in file
    # is up to date and names exactly these modules
    repo = load_modules(REPO / "modules")
    with_ui = sorted(d.parent.name for d in (REPO / "modules").glob("*/ui") if d.is_dir())
    repo_ids = [m.id for m in repo if m.own_card]
    assert sorted(repo_ids) == with_ui
    rel = gen.OWN_CARDS_KT_REL
    checked_in = (REPO / rel).read_text(encoding="utf-8")
    assert gen.render_all(repo)[rel] == checked_in
    listed = "listOf(" + ", ".join(f'"{i}"' for i in repo_ids) + ")" if repo_ids else "emptyList()"
    assert f"    val ids: List<String> = {listed}" in checked_in


def test_lookui_compiles_module_ui_dirs():
    """core/lookui takes all modules/*/ui as source folders (computed once, no entry per module), and the
    dispatcher hangs next to the standard cards: Tune in ModuleControls (the "Bausteine" (blocks) tab), Effect next to
    SelectableModuleGroups (effects)."""
    gradle = (REPO / "core/lookui/build.gradle.kts").read_text(encoding="utf-8")
    assert 'rootDir.resolve("modules").listFiles()' in gradle and 'resolve("ui")' in gradle
    lookui = REPO / "core/lookui/src/main/kotlin/app/nlg/core/lookui"
    mods_kt = (lookui / "LookModules.kt").read_text(encoding="utf-8")
    assert mods_kt.index("ModuleCards(ModuleCatalog.MODULES") < mods_kt.index("ModuleOwnCards.Tune(s, d, edit)")
    sections = (lookui / "LookSections.kt").read_text(encoding="utf-8")
    assert sections.index("SelectableModuleGroups(ModuleCatalog.MODULES") < sections.index(
        "ModuleOwnCards.Effect(look, onLook)")


def test_depth_when_names_the_control_that_needs_the_depth(tmp_path):
    make(tmp_path, "fog", reads=["scene.depth"], depth_when="strength")
    (m,) = load_modules(tmp_path)
    assert m.depth_when == "strength"


def test_reading_the_depth_needs_depth_when(tmp_path):
    make(tmp_path, "fog", reads=["scene.depth"])
    with pytest.raises(ModuleError, match="depth_when.*required with reads: \\[scene.depth\\]"):
        load_modules(tmp_path)


def test_depth_when_needs_reads_and_a_live_number(tmp_path):
    make(tmp_path, "fog", depth_when="strength")
    with pytest.raises(ModuleError, match="only with reads: \\[scene.depth\\]"):
        load_modules(tmp_path)

def test_depth_when_must_be_a_live_number_control(tmp_path):
    make(tmp_path, "mist", reads=["scene.depth"], depth_when="amount")
    with pytest.raises(ModuleError, match="'amount' is not a live number control"):
        load_modules(tmp_path)


def test_stage_glsl_with_scene_depth_needs_reads(tmp_path):
    m = make(tmp_path, "fog")
    (m / "stage.glsl").write_text("vec3 fog_exposure_logh(vec3 l, vec2 px) { return l * scene_depth(px); }\n",
                                  encoding="utf-8")
    with pytest.raises(ModuleError, match="scene_depth\\(' needs reads: \\[scene.depth\\]"):
        load_modules(tmp_path)
