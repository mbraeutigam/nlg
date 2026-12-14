"""Schema of the module files `modules/<id>/module.yaml` and reading/checking them (spec modular pipeline, §5.2 and §5.6).

All errors are `ModuleError` with an English message that names the file and field.
"""

from __future__ import annotations

import ast
import copy
import math
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import yaml

# Hooks in call order (spec §5.1, Plan 2a task 3). Generator and lab use the same table.
HOOKS: tuple[str, ...] = (
    "scene.source", "scene.light", "scene.layers",
    "exposure.light", "exposure.model", "exposure.sum", "exposure.logh",
    "negative.develop", "negative.density",
    "print.ev", "print.paper", "print.color",
    "aging.color",
)


@dataclass(frozen=True)
class HookSignature:
    """Signature of a hook.

    kind: "chain" (modules change the value one after another, function `<type> <id>_<hook>(<type> v, args)`) or
    "source" (at most one module replaces the source, function `<type> <id>_<hook>(args)`; `default` without a module).
    type: GLSL type of value and return; value: name of the value (docs, in the lab the first argument);
    args: further parameters as (GLSL type, name), in the lab the keys of ctx; site: place in the core.
    """

    kind: str
    type: str
    value: str
    args: tuple[tuple[str, str], ...]
    site: str
    default: str = ""  # source only: expression without a module

    @property
    def arg_names(self) -> tuple[str, ...]:
        return tuple(n for _, n in self.args)


_P_PX = (("vec2", "p"), ("vec2", "px"))
_PX = (("vec2", "px"),)
HOOK_SIGNATURES: dict[str, HookSignature] = {
    "scene.source": HookSignature("source", "vec3", "", _P_PX, "lens_light: scene light (instead of scene_xyz)",
                                  default="scene_xyz(p)"),
    "scene.light": HookSignature("chain", "vec3", "xyz", _P_PX, "lens_light: light after the lens (register offset, color fringing)"),
    "scene.layers": HookSignature("chain", "LensLight", "L", _P_PX + (("int", "layers"),),
                                  "lens_light: layer light (lateral chromatic aberration)"),
    "exposure.light": HookSignature("chain", "vec3", "xyz", _P_PX,
                                    "exposure_layers, neutral_color: light before expose()"),
    "exposure.model": HookSignature("chain", "vec3", "ln_h", (("vec3", "lut"), ("vec2", "px")),
                                    "expose_t: ln H from the A LUT (lut = coordinate in the A LUT)"),
    "exposure.sum": HookSignature("chain", "vec3", "log_h", _PX, "exposure_layers: end (after multiple exposure)"),
    "exposure.logh": HookSignature("chain", "vec3", "log_h", _PX, "chain_logh: log10 H per layer"),
    "negative.develop": HookSignature("chain", "vec3", "dens", (("vec3", "log_h"), ("vec2", "px")),
                                      "chain_negative_develop: density after develop (film Sabattier)"),
    "negative.density": HookSignature("chain", "vec3", "dens", (("vec3", "log_h"), ("vec2", "px")),
                                      "chain_negative: density after negative.develop (color crossover, edges, grain)"),
    "print.ev": HookSignature("chain", "float", "ev", _PX, "film_out: EV onto the print (start 0)"),
    "print.paper": HookSignature("chain", "float", "d", _PX, "film_out: paper density (black-and-white paper)"),
    "print.color": HookSignature("chain", "vec3", "c", _PX, "film_out: output (linear)"),
    "aging.color": HookSignature("chain", "vec3", "c", _PX, "chain_film: after film_out (fading, paper, dust)"),
}
assert set(HOOKS) == set(HOOK_SIGNATURES), "HOOKS and HOOK_SIGNATURES do not match"
# "core" is the fixed core without hooks (module `core` with the controls of the core).
STAGES: tuple[str, ...] = ("core", "scene", "exposure", "negative", "print", "aging")
# Call sites only in the lab (Plan 5a, task 7, R47), without a counterpart in the shader: name -> input (argument of
# PreviewRenderer.render, in the ctx of the call). Only modules with lab_only: true name them (field lab_hook); the generator
# puts them into nlglab.gen.modules as LAB_ONLY_HOOKS. scene.frames: in render before the exposure, on the scene
# (long-exposure stack, further images of the sequence); negative.second: after negative.density, on the density (sandwich,
# scene of the second negative).
LAB_HOOKS: dict[str, str] = {"scene.frames": "frames", "negative.second": "sandwich"}
# Read names for values of the core (reads, §5.6) and their patterns in stage.glsl (after removing the comments). Whoever
# uses a pattern must list the name in reads. Every access f.<name> must be covered by a pattern, except
# f.mod_<own id>; f.mod_<other id> requires reads: [<other id>]. Helper functions of the core (tc, curve, LN10,
# hash12 …) are free. NLG_VIEWFINDER reads f.expo but is free (macro in module_decls.glsl). No read name is
# also a hook (_check_core_tables), otherwise it would not be clear in reads what is meant.
# Core textures (bindings in film_common.glsl) appear with macro names and texture <name>_t (_core_tex); a test
# checks that every core texture is covered. If a core texture moves into a module, it drops out here.
def _core_tex(*names: str) -> tuple[str, ...]:
    return tuple(x for n in names for x in (n, f"{n}_t"))


CORE_READS: dict[str, tuple[str, ...]] = {
    "scene.xyz": ("scene_xyz(", "scene_tex"),
    "scene.lens_light": ("L.xyz",),  # light after the lens in the hook scene.layers
    # Depth of the scene (relative inverse depth, 1 = near, 0 = far; negative = no depth map). Needs depth_when.
    "scene.depth": ("scene_depth(",) + _core_tex("depth_map"),
    "frame.geo": ("f.geo", "quarter_coord("),
    "frame.tile": ("f.tile",),
    "exposure.reference": ("f.expo",),
    "exposure.lut": _core_tex("a_lut", "a_reach"),  # table A (the gradient is modules/graduated)
    "exposure.reciprocity": _core_tex("recip_tab"),
    "negative.curves": ("f.fog", "f.d_lo", "f.d_hi", "f.shift", "f.gain", "f.dfog") + _core_tex("d_curves"),
    "print.tables": _core_tex("b_lut", "c_lut", "print_curves"),  # tables B, print and print curves
    "print.paper_params": ("f.paper", "f.paper2") + _core_tex("paper_view"),
    "output.kind": ("f.out_kind",),
}
# Former read names that are also hooks (until Plan 4a): only for the hint in error messages
RENAMED_CORE_READS: dict[str, str] = {"scene.light": "scene.lens_light", "print.paper": "print.paper_params"}
# list: only art baked/lab (e.g. brush strokes); curve: only art lab, reference asset:<path> to a curve (filter attachment)
PARAM_KINDS = ("number", "enum", "bool", "vec3", "color", "list", "curve")
PARAM_ARTS = ("live", "baked", "lab")
LEVELS = ("basic", "expert")
# Surface of a module (Plan 4b): own = own card in the app, standard = card and texts from the generator,
# none = no card (only the core and lab-only modules, lab_only)
UI_KINDS = ("own", "standard", "none")
# Own Compose card in the module folder (Plan 5b, task 7): modules/<id>/ui/<Pascal(id)>Card.kt in package
# app.nlg.modules.<id>; core/lookui compiles all modules/*/ui along, the dispatcher ModuleOwnCards.kt calls the card
UI_DIR = "ui"
UI_PACKAGE = "app.nlg.modules"
# Who sets an input (inputs) (Plan 4b): caller = caller via the public API (default), engine = only the
# engine itself (ModuleInputStore::set rejects it, ModuleInputs.kt has no constant)
INPUT_SET_BY = ("caller", "engine")
# Languages of the texts (label, help, title …); required for ui: standard and for an own card in ui/
TEXT_LANGS = ("de", "en")
# Kinds that the standard card shows for module values of selectable modules (scope cut 3)
STANDARD_KINDS = ("number", "enum", "bool")
# List parameters (kind: list, Plan 5b, task 6): schema of the elements under items (maximum count, word for one
# element, fields). Field kinds: number (finite, in range), enum (from choices), points (list of [x, y] with min … max
# points, coordinates finite and in range). Engine, lab and app check block values with a general checker
# over the generated schema (list_schema_table, LIST_SCHEMAS, ModuleCatalog.LIST_SCHEMAS).
LIST_FIELD_KINDS = ("number", "enum", "points")
ITEMS_KEYS = ("max", "noun", "noun_plural", "fields")
LIST_FIELD_KEYS = ("kind", "range", "choices", "min", "max", "unit", "optional")
# Bounds appear in messages as text with at most three decimal places (bound_text); engine, lab and app
# format them the same if they are multiples of 0.001 below 1e9
_LIST_NOUN = re.compile(r"[^\s\"\\$]+")
_LIST_FIELD_NAME = re.compile(r"[a-z][A-Za-z0-9]*")
VIEWFINDER = ("same", "approx", "off")
# Plan 3: role of a selectable module (creative block) and bake sites in Pack::bake or pack_bake.bake_from_pack
CREATIVE_ROLES = ("filter", "lens", "lab", "capture", "darkroom")
BAKE_SITES = ("exposure", "film", "output")
# Tables of the core: a module must not name them in bake.writes.
CORE_TABLES = ("a_lut", "a_reach", "d_curves", "b_lut", "recip", "c_lut", "print_curves", "neutral_curves")
# Shared bake outputs: several modules may write them. Value = owner ("core" = core, otherwise a module id
# that must then exist).
SHARED_BAKE_OUTPUTS: dict[str, str] = {"paper_view": "core", "scene_ops": "scene_optics"}
# Short names of the core plugins (nlg.op.<name>, film model, spec §5.1): until Plan 4 they stay described in the schema
# itself (pack_adjust); a module must not use their name as its plugin.
CORE_PLUGINS = ("film-exposure", "reciprocity", "develop", "dyes", "scan", "print", "paper-color", "paper-bw",
                "reflection", "projection", "neutral-view")
_PACK_PATH = re.compile(r"[a-z][A-Za-z0-9]*(\.[a-z][A-Za-z0-9]*)*")  # camelCase parts with dots
_PLUGIN_NAME = re.compile(r"[a-z][a-z0-9]*(-[a-z0-9]+)*")
_OUT_NAME = re.compile(r"[a-z][a-z0-9_]*")
_VARIANT_ID = re.compile(r"[a-z0-9][a-z0-9-]*")  # variant ID like in creative.json (doppel, flou1-4)
# Texture slots in the film shader: fixed textures of the core (scene_tex and 8 fixed bindings in set 1) and upper limit
# overall. If a core texture becomes a module, its binding moves to MODULE_TEXTURE_SLOTS, CORE_TEXTURES drops by 1
# and its entry in kTextureNames (film_pass.cpp) becomes nullptr. Binding 18 is the depth map of the scene (depth_map_t,
# read name scene.depth); it used to be a module slot.
CORE_TEXTURES = 10
TEXTURE_BUDGET = 19
# Bindings in set 1 of the film shader that the scaffold hands out to module textures (in module order). 6 and 7 used to carry
# the grain bank, 11 the fixed halation texture `halo`, 13 the table A with gradient `a_lut_grad`, 14 the
# light leak `leak`, 16 the fixed light-sources texture `optics`, 18 the sum of the multiple exposure `multi`, 12 the
# blurred density of the adjacency effects `adjacency`, 17 the Mackie lines of the Sabattier `mackie`, 15 the dodging
# `print_ev`. One slot per place in the budget; in kTextureNames exactly these bindings are nullptr (static_assert in
# film_pass.cpp, check in the generator).
MODULE_TEXTURE_SLOTS: tuple[int, ...] = (6, 7, 11, 12, 13, 14, 15, 16, 17)
assert CORE_TEXTURES + len(MODULE_TEXTURE_SLOTS) == TEXTURE_BUDGET
# Formats of the module textures (placeholder until the first output of the prepass); default rgba16f.
TEXTURE_FORMATS = ("r16f", "rg16f", "rgba16f")
# Origin of a module texture: prepass = prepass of the module, baked = computed from the tables when the film is loaded
# (bake_<id>_<name> in engine.cpp), external = from a caller outside FilmExtras (FilmPass::set_module_texture)
TEXTURE_SOURCES = ("prepass", "baked", "external")
TEXTURE_DIMS = ("2d", "3d")
_TEX_NAME = re.compile(r"[a-z][a-z0-9_]*")
# Prepass: name of the C++ class (derived from preview::Prepass) that modules/<id>/engine.cpp creates via make_prepass_<id>.
_CLASS_NAME = re.compile(r"[A-Z][A-Za-z0-9_]*")
# Scope of a prepass (field scope, required for prepass): global = once for the whole image, tile = per strip.
# Counterpart of PrepassScope in engine/src/film/prepass.h; the generator writes it per entry into prepass_scope(i).
PREPASS_SCOPES = ("global", "tile")
# Code of the prepass in the module folder (modules/<id>/prepass/, Plan 5b, task 2): allowed extensions. .frag and .comp
# are compiled by engine/CMakeLists.txt to SPIR-V (header <name>_<ext>.h), .glsl are includes of these shaders.
PREPASS_EXTS = (".h", ".cpp", ".frag", ".comp", ".glsl")
PREPASS_SHADER_EXTS = (".frag", ".comp")
# Prepass classes that several modules share and that are not declared in the module folder (Plan 5b, task 4):
# TileBlurPrepass (engine/src/film/tile_blur_prepass.h) is a building block without module knowledge; the configuration
# (TileBlurConfig) and the source shader live in modules/<id>/prepass/. Every other class is declared in its own prepass/.
SHARED_PREPASS_CLASSES: tuple[str, ...] = ("TileBlurPrepass",)
# Scope that a shared class requires (its scope() is fixed): module.yaml scope must match
SHARED_PREPASS_SCOPES: dict[str, str] = {"TileBlurPrepass": "tile"}


class ModuleError(ValueError):
    """Error in a module description (message in English, with file and field)."""


@dataclass(frozen=True)
class LegacyField:
    name: str  # Kotlin-Name
    c_field: str
    p_field: str
    inverted: bool = False


@dataclass(frozen=True)
class PackRef:
    """Location of a parameter in the pack and in the recipe: outer key <plugin>.<path>."""

    path: str
    relative: bool = False  # live with legacy only: the live control is a factor on the preset value
    plugin: str | None = None  # stage: core only: core plugin (CORE_PLUGINS) instead of the plugin of the module


@dataclass(frozen=True)
class ListField:
    """Field of a list element (items.fields): kind, required or optional, bounds (number, points), choice (enum),
    point count min … max and unit (points only, appears in the message)."""

    name: str
    kind: str  # LIST_FIELD_KINDS
    optional: bool = False
    range: tuple[float, float] | None = None
    choices: tuple[str, ...] = ()
    min: int = 0
    max: int = 0
    unit: str = ""


@dataclass(frozen=True)
class ListItems:
    """Schema of the elements of a list parameter (items): at most max elements, word for one element in the
    messages (noun, plural noun_plural), fields in YAML order (this is how the checkers check)."""

    max: int
    noun: str
    noun_plural: str
    fields: tuple[ListField, ...]


@dataclass(frozen=True)
class ParamSpec:
    kind: str  # number | enum | bool | vec3 | color | list
    art: str  # live | baked | lab
    default: Any
    range: tuple[float, float] | None = None
    unit: str = ""
    level: str = "basic"
    label: dict[str, str] = field(default_factory=dict)
    help: dict[str, str] = field(default_factory=dict)
    legacy: LegacyField | None = None
    choices: tuple[str, ...] | None = None  # enum only
    pack: PackRef | None = None
    optional: bool = False  # default: null allowed (e.g. "from the film")
    choice_labels: dict[str, dict[str, str]] = field(default_factory=dict)  # enum only: choice -> language -> text
    items: ListItems | None = None  # kind: list only: schema of the elements


@dataclass(frozen=True)
class ObjectSpec:
    """Texts and level of an object in the plugin schema (path prefix of pack.path, e.g. strength for strength.red):
    plugin_schema gives the object level and doc (help.de), the standard card uses label as a subheading."""

    level: str = "basic"
    label: dict[str, str] = field(default_factory=dict)
    help: dict[str, str] = field(default_factory=dict)


@dataclass(frozen=True)
class BakeSpec:
    """Baking from the pack (Plan 3): bake site, own values (name -> number of floats), tables written and whether
    the engine has its own function bake_from_pack_<id>."""

    site: str  # exposure | film | output
    out: dict[str, int] = field(default_factory=dict)
    writes: tuple[str, ...] = ()
    engine: bool = False


@dataclass(frozen=True)
class TextureSpec:
    name: str
    source: str  # prepass | baked | external
    format: str = "rgba16f"  # r16f | rg16f | rgba16f
    dim: str = "2d"  # 2d | 3d


@dataclass(frozen=True)
class InputSpec:
    """Named input of a module (module.yaml inputs): set by the caller, not a control (ModuleInputs in the
    engine). Layout gapless in YAML order."""

    name: str
    size: int = 1
    default: tuple[float, ...] = (0.0,)  # size values, NaN allowed
    set_by: str = "caller"  # INPUT_SET_BY


@dataclass(frozen=True)
class ParityCase:
    """Parity case of a module (parity.cases): controls under their name, frame data, input, condition and
    comparison. Rendered on the base sets (export_set) and the bake sets with --parity (cli._write_parity)."""

    name: str
    settings: dict[str, float]
    frame: dict[str, float] = field(default_factory=dict)
    input: str = "chart"  # PARITY_INPUTS
    when: dict[str, Any] = field(default_factory=dict)  # manifest: <key>, output_kind: [<kind>, …]
    compare: str = "exact"  # exact | stats
    stats: dict[str, Any] = field(default_factory=dict)  # only for compare: stats (PARITY_STATS_KEYS)


@dataclass(frozen=True)
class ParitySet:
    """Bake set of a module (parity.sets): pack-bake with --modules <select> --parity under pack_ref/<name>.
    values: block values under their name <module>.<control> (parameters with pack of the module itself)."""

    name: str
    film: str
    output: str
    cct: float
    select: str
    values: dict[str, Any] = field(default_factory=dict)


@dataclass(frozen=True)
class ParitySpec:
    """Field parity of the module.yaml (spec §5.8): parity cases, values in cases of other modules (off), bake sets and
    device tests that cover the module."""

    cases: tuple[ParityCase, ...] = ()
    off: dict[str, float] = field(default_factory=dict)  # qualified names <module>.<control>
    sets: tuple[ParitySet, ...] = ()
    tests: tuple[str, ...] = ()
    # If the module is selected, all cases get a further exposure (second.bin, cli._parity_second_exposure)
    second_exposure: bool = False

    def empty(self) -> bool:
        return not (self.cases or self.sets or self.tests)


@dataclass(frozen=True)
class ModuleSpec:
    id: str
    version: int
    stage: str
    hooks: dict[str, int]  # Hook -> order
    params: dict[str, ParamSpec]
    viewfinder: str
    textures: list[TextureSpec]
    prepass: str | None
    reads: list[str]
    selectable: bool
    path: Path
    uniforms: int = 0  # number of vec4 in the uniform block
    without_hq: dict[str, float] = field(default_factory=dict)  # values in the viewfinder without HQ preview
    viewfinder_set: dict[str, float] = field(default_factory=dict)  # values in the viewfinder always
    approx_hooks: tuple[str, ...] = ()  # hooks with viewfinder approximation <id>_<hook>_viewfinder in stage.glsl
    plugin: str | None = None  # short name of the lab plugin (nlg.op.<plugin>), prefix of the pack and recipe keys
    creative_role: str | None = None  # selectable only: filter | lens | lab | capture | darkroom
    exclusive: str | None = None  # selectable only: group of mutually exclusive modules
    bake: BakeSpec | None = None
    variants: tuple[str, ...] = ()  # selectable only: IDs of the blocks (creative.json "modules") of this module
    inputs: tuple[InputSpec, ...] = ()  # named inputs (FilmPass::set_module_inputs), together ≤ MODULE_INPUT_COUNT
    ui: str = "standard"  # own | standard | none (UI_KINDS)
    title: dict[str, str] = field(default_factory=dict)  # title of the card per language (required for ui: standard)
    objects: dict[str, ObjectSpec] = field(default_factory=dict)  # path prefix -> texts and level of the object
    parity: ParitySpec = field(default_factory=ParitySpec)  # parity cases, bake sets, device tests (Plan 5a)
    lab_only: bool = False  # lab only (Plan 5a, task 7): no engine, Kotlin or shader output
    lab_hook: str | None = None  # lab_only only: call site in the lab (LAB_HOOKS)
    scope: str | None = None  # with prepass only: global | tile (PREPASS_SCOPES)
    own_card: bool = False  # ui: own only: own card in modules/<id>/ui/ (Plan 5b, task 7)
    # Control that switches the use of the scene depth on (≠ 0); required exactly with reads: [scene.depth]. The app
    # estimates the depth only while such a control is on (ModuleDepth.kt).
    depth_when: str | None = None


def _fail(path: Path, fld: str, msg: str) -> ModuleError:
    return ModuleError(f"{path}: Field '{fld}': {msg}")


def _typed(path: Path, data: dict, key: str, typ: type, default: Any = ...) -> Any:
    if key not in data:
        if default is ...:
            raise _fail(path, key, "is missing.")
        return default
    v = data[key]
    if not isinstance(v, typ) or (typ is int and isinstance(v, bool)):
        raise _fail(path, key, f"expected {typ.__name__}, got {v!r}.")
    return v


def _check_keys(path: Path, fld: str, raw: dict, allowed: tuple[str, ...]) -> None:
    """Unknown keys are errors (typos must not be silently ignored)."""
    for k in raw:
        if k not in allowed:
            where = f"{fld}.{k}" if fld else str(k)
            raise _fail(path, where, f"unknown key. Possible: {', '.join(allowed)}")


TOP_KEYS = ("id", "version", "stage", "hooks", "params", "viewfinder", "textures", "prepass", "reads", "selectable",
            "uniforms", "without_hq", "viewfinder_set", "plugin", "creative_role", "exclusive", "bake", "variants",
            "inputs", "ui", "title", "objects", "parity", "lab_only", "lab_hook", "scope", "depth_when")
PARAM_KEYS = ("kind", "art", "default", "range", "unit", "level", "label", "help", "legacy", "choices", "pack",
              "optional", "choice_labels", "items")
OBJECT_KEYS = ("level", "label", "help")
PACK_KEYS = ("path", "relative", "plugin")
BAKE_KEYS = ("site", "out", "writes", "engine")
LEGACY_KEYS = ("name", "c_field", "p_field", "inverted")
TEXTURE_KEYS = ("name", "source", "format", "dim")
INPUT_KEYS = ("name", "size", "default", "set_by")
# Number of inputs per module (kModuleInputCount in engine/src/film/module.h)
MODULE_INPUT_COUNT = 16

# --- Parity and required files (Plan 5a, task 6; spec §5.2, §5.8) ---------------------------------------------------

PARITY_KEYS = ("cases", "off", "sets", "tests", "second_exposure")
PARITY_CASE_KEYS = ("name", "settings", "frame", "input", "when", "compare", "stats")
PARITY_SET_KEYS = ("name", "film", "output", "cct", "select", "values")
PARITY_WHEN_KEYS = ("manifest", "output_kind")
# Inputs of the cases: chart = color chart (input.bin), lamp = lamp in the dark, gray_ramp = gray wedge, bright = bright
# area in the dark (color fringing at highlights); the file names are set by cli._write_parity
PARITY_INPUTS = ("chart", "lamp", "gray_ramp", "bright")
PARITY_COMPARE = ("exact", "stats")
# Statistics of check_parity_stats (engine/tests/test_film_pass.cpp) and their fields
PARITY_STATS = ("factor", "coverage", "noise")
PARITY_STATS_KEYS = ("stat", "base", "tolerance", "ac_tolerance")
# Frame data that check_parity reads from parity.json (part of preview.LAB_FRAME_INPUTS)
# orientation: every module input of that name; depth: synthetic depth map of the scene (nlglab.depth.parity_depth, value =
# depth at the bottom edge, top edge 0); um_per_px: pixel size on the film instead of 36 mm on the long side (grain at
# photo scale, docs/49 TST-9); dim_ev: light that a plate is missing, for every module with that input
PARITY_FRAME_KEYS = ("frame_w", "frame_h", "orientation", "depth", "um_per_px", "dim_ev")
# Output kinds (values of preview.OUTPUT_KINDS), for when.output_kind
OUTPUT_KIND_NAMES = ("scan", "projection", "print", "paper", "neutral")
_PARITY_CASE_NAME = re.compile(r"[a-z][a-z0-9_.]*")
_PARITY_SET_NAME = re.compile(r"[a-z][a-z0-9_]*")
_PACK_TEXT = re.compile(r"[A-Za-z0-9_.-]+")  # text of a block value in the .tsv (without whitespace)
# Characters that must not occur in bake sets: engine/run_tests.sh passes the block values of a line of
# module_parity_sets.tsv unquoted on to printf, whitespace separates values there, *, ? and [ are expanded by the shell
# as a glob (final review 5a)
_BACKSET_UNSAFE = re.compile(r"[\s*?\[\]]")
REPO_DIR = Path(__file__).resolve().parents[2]
ENGINE_TESTS_DIR = REPO_DIR / "engine" / "tests"  # TEST(<name>) for parity.tests
CLI_PATH = Path(__file__).resolve().parent / "cli.py"  # CORE_PARITY_CASES
PREVIEW_PATH = Path(__file__).resolve().parent / "preview.py"  # manifest keys of the core (preview.bake)
ENGINE_SHADERS_DIR = REPO_DIR / "engine" / "shaders"  # central shaders; their header files share the namespace
README_SECTION = "## Source and License"
# Keys of the creative blocks before Plan 3 and of the film data before Plan 5b (halation, adjacency effects, grain) at the
# top level of the manifest: they are now in the block "modules". PreviewTables.load rejects them like
# load_from_directory (same list in engine/src/film/tables.cpp).
RETIRED_MANIFEST_KEYS = ("graduated", "lightLeak", "multiExposure", "sabattier", "dodgeBurn", "halation", "adjacency",
                         "grain")


def _check_required_files(yaml_path: Path, mid: str) -> None:
    """Required files of a module except the core (spec §5.2): lab.py, test_<id>.py and README.md with the section
    "## Source and License". stage.glsl is checked by _parse_module (required for hooks)."""
    mod_dir = yaml_path.parent
    for name in ("lab.py", f"test_{mid}.py", "README.md"):
        if not (mod_dir / name).is_file():
            raise ModuleError(f"{yaml_path}: required file {mod_dir / name} is missing (module {mid}).")
    readme = mod_dir / "README.md"
    if not re.search(rf"^{re.escape(README_SECTION)}[ \t]*$", readme.read_text(encoding="utf-8"), re.M):
        raise ModuleError(f"{readme}: section \"{README_SECTION}\" is missing (required, module {mid}).")


def _parity_number_map(path: Path, fld: str, raw: Any, mid: str) -> dict[str, float]:
    if not isinstance(raw, dict):
        raise _fail(path, fld, f"expected a mapping name -> number, got {raw!r} (module {mid}).")
    out = {}
    for k, v in raw.items():
        if not isinstance(k, str) or not _is_number(v):
            raise _fail(path, f"{fld}.{k}", f"expected a number, got {v!r} (module {mid}).")
        out[k] = float(v)
    return out


def _parse_parity_case(path: Path, i: int, raw: Any, mid: str) -> ParityCase:
    fld = f"parity.cases[{i}]"
    if not isinstance(raw, dict):
        raise _fail(path, fld, f"expected a mapping with name and settings (module {mid}).")
    _check_keys(path, fld, raw, PARITY_CASE_KEYS)
    name = raw.get("name")
    if not (isinstance(name, str) and _PARITY_CASE_NAME.fullmatch(name)):
        raise _fail(path, f"{fld}.name", f"{name!r} is not valid as a name ([a-z][a-z0-9_.]*, module {mid}).")
    settings = _parity_number_map(path, f"{fld}.settings", raw.get("settings", {}), mid)
    frame = _parity_number_map(path, f"{fld}.frame", raw.get("frame", {}), mid)
    for k in frame:
        if k not in PARITY_FRAME_KEYS:
            raise _fail(path, f"{fld}.frame.{k}", f"unknown. Possible: {', '.join(PARITY_FRAME_KEYS)} (module {mid}).")
    inp = raw.get("input", "chart")
    if inp not in PARITY_INPUTS:
        raise _fail(path, f"{fld}.input", f"{inp!r} is not allowed. Possible: {', '.join(PARITY_INPUTS)} "
                                          f"(module {mid}).")
    when = raw.get("when", {})
    if not isinstance(when, dict):
        raise _fail(path, f"{fld}.when", f"expected a mapping (module {mid}).")
    _check_keys(path, f"{fld}.when", when, PARITY_WHEN_KEYS)
    if "manifest" in when and not isinstance(when["manifest"], str):
        raise _fail(path, f"{fld}.when.manifest", f"expected a manifest key (module {mid}).")
    if "output_kind" in when:
        kinds = when["output_kind"]
        if not (isinstance(kinds, list) and kinds and all(k in OUTPUT_KIND_NAMES for k in kinds)):
            raise _fail(path, f"{fld}.when.output_kind", f"expected a list of {', '.join(OUTPUT_KIND_NAMES)}, "
                                                         f"got {kinds!r} (module {mid}).")
    compare = raw.get("compare", "exact")
    if compare not in PARITY_COMPARE:
        raise _fail(path, f"{fld}.compare", f"{compare!r} is not allowed. Possible: {', '.join(PARITY_COMPARE)} "
                                            f"(module {mid}).")
    stats = raw.get("stats")
    if compare == "stats":
        if not isinstance(stats, dict):
            raise _fail(path, f"{fld}.stats", f"required for compare: stats (module {mid}).")
        _check_keys(path, f"{fld}.stats", stats, PARITY_STATS_KEYS)
        if stats.get("stat") not in PARITY_STATS:
            raise _fail(path, f"{fld}.stats.stat", f"{stats.get('stat')!r} is not allowed. Possible: "
                                                   f"{', '.join(PARITY_STATS)} (module {mid}).")
        if not isinstance(stats.get("base"), str):
            raise _fail(path, f"{fld}.stats.base", f"required: name of the reference case (module {mid}).")
        for k in ("tolerance", "ac_tolerance"):
            if k in stats and not _is_number(stats[k]):
                raise _fail(path, f"{fld}.stats.{k}", f"expected a number, got {stats[k]!r} (module {mid}).")
        if "tolerance" not in stats:
            raise _fail(path, f"{fld}.stats.tolerance", f"required (module {mid}).")
    elif stats is not None:
        raise _fail(path, f"{fld}.stats", f"only allowed for compare: stats (module {mid}).")
    return ParityCase(name, settings, frame, inp, dict(when), compare, dict(stats or {}))


def _check_backset_text(path: Path, fld: str, value: Any, mid: str, set_name: Any) -> None:
    """Text of a bake set (name, film, output, selection, name and value of a block value) without whitespace and without
    *?[] (_BACKSET_UNSAFE). In the .tsv a block value appears as <pack-key>=<value>; the pack key is
    already free of these characters through _PLUGIN_NAME and _PACK_PATH, as are numbers. For name, film, output, selection and
    text values the later check with _PACK_TEXT in _parse_parity_set excludes whitespace and glob characters anyway;
    this check runs earlier and only supplies a more precise message (module, set, reason)."""
    if isinstance(value, str) and _BACKSET_UNSAFE.search(value):
        raise _fail(path, fld, f"{value!r} contains whitespace or one of the characters *?[] (module {mid}, set "
                               f"{set_name}): engine/run_tests.sh splits the values of a bake set at whitespace and "
                               f"expands glob characters; lists and texts with spaces do not belong in bake sets.")


def _parse_parity_set(path: Path, i: int, raw: Any, mid: str) -> ParitySet:
    fld = f"parity.sets[{i}]"
    if not isinstance(raw, dict):
        raise _fail(path, fld, f"expected a mapping with name, film, output, cct and select (module {mid}).")
    _check_keys(path, fld, raw, PARITY_SET_KEYS)
    set_name = raw.get("name")
    for k in ("name", "film", "output", "select"):
        _check_backset_text(path, f"{fld}.{k}", raw.get(k), mid, set_name)
    values = raw.get("values", {})
    if isinstance(values, dict):
        for k, v in values.items():
            _check_backset_text(path, f"{fld}.values.{k}", k, mid, set_name)
            _check_backset_text(path, f"{fld}.values.{k}", v, mid, set_name)
    for k in ("name", "film", "output", "select"):
        if not (isinstance(raw.get(k), str) and _PACK_TEXT.fullmatch(raw[k])):
            raise _fail(path, f"{fld}.{k}", f"required, text without whitespace, got {raw.get(k)!r} (module {mid}).")
    if not _PARITY_SET_NAME.fullmatch(raw["name"]):
        raise _fail(path, f"{fld}.name", f"{raw['name']!r} is not valid as a folder name ([a-z][a-z0-9_]*, module {mid}).")
    if not _is_number(raw.get("cct")):
        raise _fail(path, f"{fld}.cct", f"required: color temperature in K, got {raw.get('cct')!r} (module {mid}).")
    values = raw.get("values", {})
    if not isinstance(values, dict):
        raise _fail(path, f"{fld}.values", f"expected a mapping <module>.<control> -> value (module {mid}).")
    for k, v in values.items():
        if not (_is_number(v) or (isinstance(v, str) and _PACK_TEXT.fullmatch(v))):
            raise _fail(path, f"{fld}.values.{k}", f"expected a number or a text without whitespace, got "
                                                   f"{v!r} (module {mid}).")
    return ParitySet(raw["name"], raw["film"], raw["output"], raw["cct"], raw["select"], dict(values))


def _parse_parity(path: Path, data: dict, mid: str, params: dict[str, ParamSpec], selectable: bool,
                  variants: tuple[str, ...]) -> ParitySpec:
    """Field parity (Plan 5a, task 6). Checks that all modules need (unique names, settings against all
    live controls, when.manifest, base) are done by _check_parity in load_modules."""
    raw = dict(_typed(path, data, "parity", dict, {}))
    _check_keys(path, "parity", raw, PARITY_KEYS)
    second = raw.get("second_exposure", False)
    if not isinstance(second, bool):
        raise _fail(path, "parity.second_exposure", f"bool expected, got {second!r} (module {mid}).")
    if second and not selectable:
        raise _fail(path, "parity.second_exposure", f"only for selectable: true: the further exposure applies when the "
                                                    f"module is selected (module {mid}).")
    cases = raw.get("cases", [])
    sets = raw.get("sets", [])
    tests = raw.get("tests", [])
    for k, v in (("cases", cases), ("sets", sets), ("tests", tests)):
        if not isinstance(v, list):
            raise _fail(path, f"parity.{k}", f"expected a list (module {mid}).")
    off = _parity_number_map(path, "parity.off", raw.get("off", {}), mid)
    for q in off:
        own, _, pname = q.partition(".")
        p = params.get(pname)
        if own != mid or p is None or p.art != "live":
            raise _fail(path, f"parity.off.{q}", f"only own live controls ({mid}.<control>) are possible (module {mid}).")
    out_sets = tuple(_parse_parity_set(path, i, s, mid) for i, s in enumerate(sets))
    for i, s in enumerate(out_sets):
        if not selectable:
            raise _fail(path, f"parity.sets[{i}].select", f"bake sets need selectable: true (module {mid}).")
        if s.select != mid and s.select not in variants:
            raise _fail(path, f"parity.sets[{i}].select", f"{s.select!r} is neither an own variant "
                                                         f"({', '.join(variants) or '-'}) nor the ID {mid}.")
        for q in s.values:
            own, _, pname = q.partition(".")
            p = params.get(pname)
            if own != mid or p is None or p.pack is None:
                raise _fail(path, f"parity.sets[{i}].values.{q}", f"only parameters with pack of the module itself "
                                                                 f"({mid}.<control>) are possible.")
    for t in tests:
        if not (isinstance(t, str) and re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", t)):
            raise _fail(path, "parity.tests", f"{t!r} is not valid as a test name (module {mid}).")
    return ParitySpec(tuple(_parse_parity_case(path, i, c, mid) for i, c in enumerate(cases)), off, out_sets,
                      tuple(tests), second)


def _engine_test_names() -> set[str]:
    """Names of all TEST(<name>) in engine/tests/*.cpp."""
    names: set[str] = set()
    for cpp in sorted(ENGINE_TESTS_DIR.glob("*.cpp")):
        names.update(re.findall(r"^\s*TEST\(\s*([A-Za-z_][A-Za-z0-9_]*)\s*\)", cpp.read_text(encoding="utf-8"), re.M))
    return names


def core_parity_case_names() -> tuple[str, ...]:
    """Names of the core cases (keys of CORE_PARITY_CASES in nlglab/cli.py), read via ast (without import)."""
    tree = ast.parse(CLI_PATH.read_text(encoding="utf-8"), filename=str(CLI_PATH))
    for node in tree.body:
        target = node.target if isinstance(node, ast.AnnAssign) else (node.targets[0] if isinstance(node, ast.Assign)
                                                                       else None)
        if isinstance(target, ast.Name) and target.id == "CORE_PARITY_CASES" and isinstance(node.value, ast.Dict):
            return tuple(ast.literal_eval(k) for k in node.value.keys)
    raise ModuleError(f"{CLI_PATH}: CORE_PARITY_CASES (mapping with fixed names) is missing.")


_MANIFEST_WRITE = re.compile(r"""\bm\[\s*["']([A-Za-z_][A-Za-z0-9_]*)["']\s*\]\s*=(?!=)""")


def manifest_keys(mods: list[ModuleSpec]) -> set[str]:
    """Keys that preview.bake can write into the manifest: assignments m["<key>"] = … in preview.py and in
    the lab.py of the modules (bake_exact, called by preview.bake), plus the IDs of the modules with bake (entry in the block
    modules; when.manifest applies there if the module is selected, cli._parity_applies)."""
    keys: set[str] = {m.id for m in mods if m.bake is not None}
    for src in [PREVIEW_PATH] + [m.path / "lab.py" for m in mods]:
        if src.is_file():
            keys.update(_MANIFEST_WRITE.findall(src.read_text(encoding="utf-8")))
    return keys


def _check_parity(mods: list[ModuleSpec]) -> None:
    """Checks across all modules: names unique (also against CORE_PARITY_CASES), settings only live controls of the modules
    with hooks (gen_modules DEFAULTS), base a case, when.manifest a manifest key, tests in engine/tests,
    required (at least one entry in cases, sets or tests per module except the core and the lab-only modules that
    have no counterpart in the engine)."""
    core = core_parity_case_names()
    live = {qualified(m, n) for m in mods if m.hooks for n, p in m.params.items() if p.art == "live"}
    case_owner: dict[str, str] = {n: "core (CORE_PARITY_CASES)" for n in core}
    set_owner: dict[str, str] = {}
    keys = manifest_keys(mods)
    tests = _engine_test_names() if any(m.parity.tests for m in mods) else set()
    for m in mods:
        yml = m.path / "module.yaml"
        if m.stage != "core" and not m.lab_only and m.parity.empty():
            raise _fail(yml, "parity", f"required: at least one entry in cases, sets or tests (spec §5.8, module "
                                       f"{m.id}).")
        for i, c in enumerate(m.parity.cases):
            if c.name in case_owner:
                raise _fail(yml, f"parity.cases[{i}].name", f"'{c.name}' already exists ({case_owner[c.name]}).")
            case_owner[c.name] = f"module {m.id}"
            for q in c.settings:
                if q not in live:
                    raise _fail(yml, f"parity.cases[{i}].settings.{q}", f"not a live control of a module with hooks "
                                                                        f"(module {m.id}).")
            if "manifest" in c.when and c.when["manifest"] not in keys:
                raise _fail(yml, f"parity.cases[{i}].when.manifest", f"'{c.when['manifest']}' is not written to the manifest by "
                                                                     f"preview.bake (module {m.id}).")
        for i, s in enumerate(m.parity.sets):
            if s.name in set_owner:
                raise _fail(yml, f"parity.sets[{i}].name", f"'{s.name}' already exists (module {set_owner[s.name]}).")
            set_owner[s.name] = m.id
        for t in m.parity.tests:
            if t not in tests:
                raise _fail(yml, "parity.tests", f"TEST({t}) is in no file {ENGINE_TESTS_DIR}/*.cpp "
                                                 f"(module {m.id}).")
    for m in mods:
        for i, c in enumerate(m.parity.cases):
            if c.compare == "stats" and c.stats["base"] not in case_owner:
                raise _fail(m.path / "module.yaml", f"parity.cases[{i}].stats.base",
                            f"'{c.stats['base']}' is not a parity case (module {m.id}).")


def _loc_dict(path: Path, fld: str, v: Any) -> dict[str, str]:
    if not isinstance(v, dict) or not all(isinstance(k, str) and isinstance(s, str) for k, s in v.items()):
        raise _fail(path, fld, "expected a mapping language -> text (e.g. de/en).")
    return dict(v)


def _is_number(x: Any) -> bool:
    return isinstance(x, (int, float)) and not isinstance(x, bool)


def _parse_legacy(path: Path, fld: str, lg: Any) -> LegacyField:
    if not isinstance(lg, dict):
        raise _fail(path, fld, "expected a mapping.")
    if "index" in lg:
        raise _fail(path, f"{fld}.index", "dropped with Plan 4: the order of the control table follows the modules.")
    _check_keys(path, fld, lg, LEGACY_KEYS)
    for k in ("name", "c_field", "p_field"):
        if not isinstance(lg.get(k), str):
            raise _fail(path, f"{fld}.{k}", "is missing or not a text.")
    inv = lg.get("inverted", False)
    if not isinstance(inv, bool):
        raise _fail(path, f"{fld}.inverted", "bool expected.")
    return LegacyField(lg["name"], lg["c_field"], lg["p_field"], inv)


def _parse_param(path: Path, name: str, raw: Any) -> ParamSpec:
    fld = f"params.{name}"
    if not isinstance(raw, dict):
        raise _fail(path, fld, "expected a mapping.")
    _check_keys(path, fld, raw, PARAM_KEYS)
    kind = raw.get("kind")
    if kind not in PARAM_KINDS:
        raise _fail(path, f"{fld}.kind", f"{kind!r} is not allowed. Possible: {', '.join(PARAM_KINDS)}")
    art = raw.get("art", "live")
    if art not in PARAM_ARTS:
        raise _fail(path, f"{fld}.art", f"{art!r} is not allowed. Possible: {', '.join(PARAM_ARTS)}")
    level = raw.get("level", "basic")
    if level not in LEVELS:
        raise _fail(path, f"{fld}.level", f"{level!r} is not allowed. Possible: {', '.join(LEVELS)}")
    if "default" not in raw:
        raise _fail(path, f"{fld}.default", "is missing.")
    default = raw["default"]
    optional = raw.get("optional", False)
    if not isinstance(optional, bool):
        raise _fail(path, f"{fld}.optional", "bool expected.")
    if optional and art == "live":
        raise _fail(path, f"{fld}.optional", "only allowed for art: baked or lab (a live control always needs a "
                                             "number for the uniforms).")
    rng = None
    choices = None
    if kind == "list" and art != "baked":
        raise _fail(path, f"{fld}.kind", f"'list' exists only for art: baked (lists do not go into the uniform block, "
                                         f"and only baked values are checked by the schema), got art: {art}.")
    items = None
    if kind == "list":
        if raw.get("items") is None:
            raise _fail(path, f"{fld}.items", "list parameters need `items` (maximum count, word for one element, and "
                                              "fields, docs/46 §3.1).")
        items = _parse_items(path, f"{fld}.items", raw["items"])
        if isinstance(default, list) and default:
            from .module_bake import check_list  # late: module_bake needs numpy, the schema otherwise does not

            try:
                check_list(f"{fld}.default", default, list_schema_dict(items))
            except ValueError as exc:
                raise _fail(path, f"{fld}.default", f"does not match items: {exc}") from None
    elif "items" in raw:
        raise _fail(path, f"{fld}.items", f"only allowed for kind: list, got kind: {kind}.")
    if kind == "curve" and art != "lab":
        raise _fail(path, f"{fld}.kind", "'curve' exists only for art: lab (only the lab computes a curve from a "
                                         "file).")
    if default is None:
        if not optional:
            raise _fail(path, f"{fld}.default", "null is only allowed with optional: true.")
        if kind == "enum":
            choices = _parse_choices(path, fld, raw)
        if kind == "number" and raw.get("range") is not None:
            rng = _parse_range(path, fld, raw["range"])
    elif kind == "list":
        if not isinstance(default, list):
            raise _fail(path, f"{fld}.default", f"list expected, got {default!r}.")
    elif kind == "curve":
        if not (isinstance(default, str) and default.startswith("asset:")):
            raise _fail(path, f"{fld}.default", f"reference of the form 'asset:path' expected, got {default!r}.")
    elif kind == "number":
        if not _is_number(default):
            raise _fail(path, f"{fld}.default", f"number expected, got {default!r}.")
        r = raw.get("range")
        if r is not None:
            rng = _parse_range(path, fld, r)
            if not (rng[0] <= default <= rng[1]):
                raise _fail(path, f"{fld}.default", f"{default:g} is outside {rng[0]:g} … {rng[1]:g}.")
    elif kind == "enum":
        choices = _parse_choices(path, fld, raw)
        if default not in choices:
            raise _fail(path, f"{fld}.default", f"{default!r} is not allowed. Possible: {', '.join(choices)}")
    elif kind == "bool":
        if not isinstance(default, bool):
            raise _fail(path, f"{fld}.default", f"bool expected, got {default!r}.")
    else:  # vec3 | color
        if not (isinstance(default, (list, tuple)) and len(default) == 3 and all(_is_number(x) for x in default)):
            raise _fail(path, f"{fld}.default", f"list of 3 numbers expected, got {default!r}.")
        default = tuple(float(x) for x in default)
    lg = raw.get("legacy")
    legacy = None if lg is None else _parse_legacy(path, f"{fld}.legacy", lg)
    if legacy is not None and art != "live":
        raise _fail(path, f"{fld}.legacy", f"only allowed for art: live (the control table holds live controls), "
                                           f"got art: {art}.")
    pack = _parse_pack(path, fld, raw.get("pack"), art, legacy)
    choice_labels = _parse_choice_labels(path, fld, raw.get("choice_labels"), kind, choices)
    if pack is not None and kind in ("vec3", "color"):
        # The lab plugin has no kind vec3/color (plugins.base.Param); three numbers appear there as an object.
        raise _fail(path, f"{fld}.pack", f"kind: {kind} has no counterpart in the lab plugin; create three controls with "
                                         f"paths like strength.red, strength.green, strength.blue.")
    if kind == "number" and art == "live" and rng is None:
        # Shared presets clamp live controls to this range; the engine computes exp2/pow on them
        raise _fail(path, f"{fld}.range", "required for a live number: [min, max] (import limit, docs/46 §3.1).")
    return ParamSpec(
        kind=kind, art=art, default=default, range=rng, unit=str(raw.get("unit", "")), level=level,
        label=_loc_dict(path, f"{fld}.label", raw.get("label", {})),
        help=_loc_dict(path, f"{fld}.help", raw.get("help", {})),
        legacy=legacy, choices=choices, pack=pack, optional=optional, choice_labels=choice_labels, items=items,
    )


def _bound_ok(x: Any) -> bool:
    """Bound of a list field: number, multiple of 0.001 and below 1e9 in absolute value (bound_text equal in all
    languages)."""
    return _is_number(x) and math.isfinite(x) and abs(x) < 1e9 and abs(x * 1000 - round(x * 1000)) < 1e-6


def _parse_list_field(path: Path, fld: str, name: Any, raw: Any) -> ListField:
    if not (isinstance(name, str) and _LIST_FIELD_NAME.fullmatch(name)):
        raise _fail(path, fld, f"field name {name!r} is not valid (camelCase as in the pack, e.g. radiusMm).")
    if not isinstance(raw, dict):
        raise _fail(path, fld, "expected a mapping with kind and the limits.")
    _check_keys(path, fld, raw, LIST_FIELD_KEYS)
    kind = raw.get("kind")
    if kind not in LIST_FIELD_KINDS:
        raise _fail(path, f"{fld}.kind", f"{kind!r} is not allowed. Possible: {', '.join(LIST_FIELD_KINDS)}")
    allowed = {"number": ("kind", "range", "unit", "optional"), "enum": ("kind", "choices", "optional"),
               "points": ("kind", "range", "min", "max", "unit", "optional")}[kind]
    for k in raw:
        if k not in allowed:
            raise _fail(path, f"{fld}.{k}", f"not allowed for kind: {kind}. Possible: {', '.join(allowed)}")
    optional = raw.get("optional", False)
    if not isinstance(optional, bool):
        raise _fail(path, f"{fld}.optional", "bool expected.")
    unit = raw.get("unit", "")
    if not (isinstance(unit, str) and (unit == "" or _LIST_NOUN.fullmatch(unit))):
        raise _fail(path, f"{fld}.unit", f"text without whitespace expected, got {unit!r}.")
    rng = None
    if kind in ("number", "points"):
        r = raw.get("range")
        if not (isinstance(r, (list, tuple)) and len(r) == 2 and all(_bound_ok(x) for x in r) and r[0] <= r[1]):
            raise _fail(path, f"{fld}.range", f"required: [min, max] with min <= max, multiples of 0.001 below 1e9, "
                                              f"got {r!r}.")
        rng = (float(r[0]), float(r[1]))
    choices: tuple[str, ...] = ()
    if kind == "enum":
        c = raw.get("choices")
        if not (isinstance(c, list) and c and all(isinstance(x, str) and _LIST_NOUN.fullmatch(x) for x in c)
                and len(set(c)) == len(c)):
            raise _fail(path, f"{fld}.choices", f"required: non-empty list of distinct texts without whitespace, "
                                                f"got {c!r}.")
        choices = tuple(c)
    lo = hi = 0
    if kind == "points":
        lo, hi = raw.get("min"), raw.get("max")
        if not (isinstance(lo, int) and isinstance(hi, int) and not isinstance(lo, bool) and not isinstance(hi, bool)
                and 0 <= lo <= hi and hi >= 1):
            raise _fail(path, fld, f"points needs min and max (integers, 0 <= min <= max, max >= 1), got "
                                   f"min {lo!r}, max {hi!r}.")
    return ListField(name, kind, optional, rng, choices, lo, hi, unit)


def _parse_items(path: Path, fld: str, raw: Any) -> ListItems:
    """Field items of a list parameter (Plan 5b, task 6)."""
    if not isinstance(raw, dict):
        raise _fail(path, fld, "expected a mapping with max, noun, noun_plural and fields.")
    _check_keys(path, fld, raw, ITEMS_KEYS)
    mx = raw.get("max")
    if not (isinstance(mx, int) and not isinstance(mx, bool) and mx >= 1):
        raise _fail(path, f"{fld}.max", f"required: integer >= 1 (maximum number of elements), got {mx!r}.")
    nouns = []
    for k in ("noun", "noun_plural"):
        v = raw.get(k)
        if not (isinstance(v, str) and _LIST_NOUN.fullmatch(v)):
            raise _fail(path, f"{fld}.{k}", f"required: a word for one element in the messages (e.g. stroke, "
                                            f"strokes), got {v!r}.")
        nouns.append(v)
    fields = raw.get("fields")
    if not (isinstance(fields, dict) and fields):
        raise _fail(path, f"{fld}.fields", "required: non-empty mapping field name -> field.")
    return ListItems(mx, nouns[0], nouns[1],
                     tuple(_parse_list_field(path, f"{fld}.fields.{n}", n, f) for n, f in fields.items()))


def list_schema_dict(items: ListItems) -> dict:
    """Schema of a list parameter as a dict like in LIST_SCHEMAS (lab/nlglab/gen/modules.py), input of
    module_bake.check_list."""
    return {"max": items.max, "noun": items.noun, "noun_plural": items.noun_plural,
            "fields": tuple({"name": f.name, "kind": f.kind, "optional": f.optional, "range": f.range,
                             "choices": f.choices, "min": f.min, "max": f.max, "unit": f.unit} for f in items.fields)}


def _parse_choice_labels(path: Path, fld: str, raw: Any, kind: str,
                         choices: tuple[str, ...] | None) -> dict[str, dict[str, str]]:
    """Field choice_labels of a parameter: {<choice>: {de, en}}, only for kind: enum and only for allowed choices.
    Completeness is required only by the standard card (_check_standard_ui)."""
    if raw is None:
        return {}
    if kind != "enum":
        raise _fail(path, f"{fld}.choice_labels", f"only allowed for kind: enum, got kind: {kind}.")
    if not isinstance(raw, dict):
        raise _fail(path, f"{fld}.choice_labels", "expected a mapping choice -> {de, en}.")
    out: dict[str, dict[str, str]] = {}
    for c, texts in raw.items():
        if choices is not None and c not in choices:
            raise _fail(path, f"{fld}.choice_labels.{c}", f"not a choice of this control. Possible: {', '.join(choices)}")
        out[str(c)] = _loc_dict(path, f"{fld}.choice_labels.{c}", texts)
    return out


def _parse_range(path: Path, fld: str, r: Any) -> tuple[float, float]:
    if not (isinstance(r, (list, tuple)) and len(r) == 2 and all(_is_number(x) for x in r)):
        raise _fail(path, f"{fld}.range", "expected [min, max].")
    rng = (float(r[0]), float(r[1]))
    if rng[0] > rng[1]:
        raise _fail(path, f"{fld}.range", f"min {rng[0]:g} is greater than max {rng[1]:g}.")
    return rng


def _parse_choices(path: Path, fld: str, raw: dict) -> tuple[str, ...]:
    c = raw.get("choices")
    # Same pattern as list choices: the generator writes them unescaped into C++ string literals
    if not (isinstance(c, list) and c and all(isinstance(x, str) and _LIST_NOUN.fullmatch(x) for x in c)):
        raise _fail(path, f"{fld}.choices", "expected a non-empty list of names without whitespace, \", \\ and $.")
    return tuple(c)


def _parse_pack(path: Path, fld: str, raw: Any, art: str, legacy: LegacyField | None) -> PackRef | None:
    """Field pack of a parameter: required for art baked/lab, allowed for live; relative only for live with legacy."""
    if raw is None:
        if art in ("baked", "lab"):
            raise _fail(path, f"{fld}.pack", f"required for art: {art} (pack: {{path: <path in the plugin>}}).")
        return None
    if not isinstance(raw, dict):
        raise _fail(path, f"{fld}.pack", "expected a mapping {path, relative}.")
    _check_keys(path, f"{fld}.pack", raw, PACK_KEYS)
    p = raw.get("path")
    if not (isinstance(p, str) and _PACK_PATH.fullmatch(p)):
        raise _fail(path, f"{fld}.pack.path", f"expected a path like radiusUm or strength.red, got {p!r}.")
    rel = raw.get("relative", False)
    if not isinstance(rel, bool):
        raise _fail(path, f"{fld}.pack.relative", "bool expected.")
    if rel and (art != "live" or legacy is None):
        raise _fail(path, f"{fld}.pack.relative", "true only for art: live with legacy (factor on the preset value).")
    plugin = raw.get("plugin")
    if plugin is not None and not isinstance(plugin, str):
        raise _fail(path, f"{fld}.pack.plugin", f"expected the short name of a core plugin, got {plugin!r}.")
    return PackRef(p, rel, plugin)


def _parse_bake(path: Path, raw: Any, mid: str) -> BakeSpec | None:
    """Field bake: bake site, own values, tables written, C++ function (Plan 3)."""
    if raw is None:
        return None
    if not isinstance(raw, dict):
        raise _fail(path, "bake", f"expected a mapping {{site, out, writes, engine}} (module {mid}).")
    _check_keys(path, "bake", raw, BAKE_KEYS)
    site = raw.get("site")
    if site not in BAKE_SITES:
        raise _fail(path, "bake.site", f"{site!r} is not allowed (module {mid}). Possible: {', '.join(BAKE_SITES)}")
    out_raw = raw.get("out", {})
    if not isinstance(out_raw, dict):
        raise _fail(path, "bake.out", "expected a mapping name -> number of floats.")
    out: dict[str, int] = {}
    for name, n in out_raw.items():
        if not (isinstance(name, str) and _OUT_NAME.fullmatch(name)):
            raise _fail(path, f"bake.out.{name}", f"name is not valid as an identifier ([a-z][a-z0-9_]*; module {mid}).")
        if not isinstance(n, int) or isinstance(n, bool) or n < 1:
            raise _fail(path, f"bake.out.{name}", f"expected an integer >= 1, got {n!r} (module {mid}).")
        out[name] = n
    writes = raw.get("writes", [])
    if not (isinstance(writes, list) and all(isinstance(w, str) and _OUT_NAME.fullmatch(w) for w in writes)):
        raise _fail(path, "bake.writes", f"expected a list of table names, got {writes!r} (module {mid}).")
    if len(set(writes)) != len(writes):
        raise _fail(path, "bake.writes", f"duplicate table (module {mid}).")
    for w in writes:
        if w in CORE_TABLES:
            raise _fail(path, "bake.writes", f"'{w}' is a table of the core and belongs to no module (module {mid}).")
    engine = raw.get("engine", False)
    if not isinstance(engine, bool):
        raise _fail(path, "bake.engine", "bool expected.")
    return BakeSpec(site, out, tuple(writes), engine)


class _ModuleLoader(yaml.SafeLoader):
    """SafeLoader that always reads keys without quotation marks as text.

    YAML 1.1 (PyYAML) otherwise turns the keys off, no and false into the value False and 0 into the number 0. A
    key like parity.off would then not be recognized, or a typo (no:, 0:) silently read as off. With this
    loader every key stays the text that is written; _check_keys reports unknown ones. It resolves values as usual.
    """

    def construct_mapping(self, node, deep=False):
        if isinstance(node, yaml.MappingNode):
            for key_node, _value in node.value:
                if (isinstance(key_node, yaml.ScalarNode) and key_node.style is None
                        and key_node.tag != "tag:yaml.org,2002:merge"):
                    key_node.tag = "tag:yaml.org,2002:str"
        return super().construct_mapping(node, deep)


def load_yaml(text: str) -> Any:
    """Read module.yaml like yaml.safe_load, but keys always as text (_ModuleLoader)."""
    return yaml.load(text, Loader=_ModuleLoader)  # noqa: S506 - SafeLoader-Unterklasse


def _check_lab_only(path: Path, mid: str, stage: str, mod_dir: Path) -> None:
    """Lab-only modules (lab_only: true, Plan 5a, task 7): not the core, no stage.glsl and no engine.cpp."""
    if stage == "core":
        raise _fail(path, "lab_only", f"the core is not a lab-only module (module {mid}).")
    for name in ("stage.glsl", "engine.cpp", "prepass"):
        if (mod_dir / name).exists():
            raise ModuleError(f"{path}: file {mod_dir / name} not allowed for lab_only: true; a lab-only module "
                              f"has no counterpart in shader and engine (module {mid}).")


def _lab_only_fail(path: Path, fld: str, what: str, mid: str) -> ModuleError:
    return _fail(path, fld, f"{what} not allowed for lab_only: true; a lab-only module has no output in "
                            f"shader, engine or app (module {mid}).")


def _prepass_files(mod_dir: Path) -> list[Path]:
    """Entries in modules/<id>/prepass/ (without hidden ones like .DS_Store), sorted; empty without the folder."""
    d = mod_dir / "prepass"
    return sorted(f for f in d.iterdir() if not f.name.startswith(".")) if d.is_dir() else []


def shader_symbol(path: Path) -> str:
    """Name of the header file and the symbol of a shader: <name>.<ext> → <name>_<ext> (engine/CMakeLists.txt)."""
    return path.name.replace(".", "_")


def _check_prepass_dir(yaml_path: Path, mid: str, prepass: str | None, mod_dir: Path) -> None:
    """Folder prepass/ (Plan 5b, task 2): only files with PREPASS_EXTS, every name starts with the module ID, the
    class from prepass is declared there (or shared, SHARED_PREPASS_CLASSES). A folder without prepass is code
    for callers outside the registry; the README of the module explains it."""
    d = mod_dir / "prepass"
    files = _prepass_files(mod_dir)
    for f in files:
        if not f.is_file() or f.suffix not in PREPASS_EXTS:
            raise ModuleError(f"{yaml_path}: {f} not allowed in prepass/; allowed are files with "
                              f"{', '.join(PREPASS_EXTS)} (module {mid}).")
        stem = f.name[: -len(f.suffix)]
        if stem != mid and not stem.startswith(mid + "_"):
            raise ModuleError(f"{yaml_path}: {f}: file name must start with the module id ({mid}{f.suffix} or "
                              f"{mid}_<name>{f.suffix}); all shaders share one namespace (module {mid}).")
    if prepass is None:
        if d.is_dir():
            readme = mod_dir / "README.md"
            text = readme.read_text(encoding="utf-8") if readme.is_file() else ""
            if "prepass/" not in text:
                raise ModuleError(f"{yaml_path}: folder {d} without field prepass: the README.md must explain what the "
                                  f"code in prepass/ is for (code for callers, module {mid}).")
        return
    if prepass in SHARED_PREPASS_CLASSES:
        return
    # Definition, not a mere forward declaration (class X;)
    pattern = re.compile(rf"\bclass\s+{re.escape(prepass)}\b(?!\s*;)")
    if not any(f.suffix == ".h" and pattern.search(f.read_text(encoding="utf-8")) for f in files):
        raise _fail(yaml_path, "prepass", f"class {prepass} is not declared in {d}/*.h (class {prepass}) and "
                                          f"is not in SHARED_PREPASS_CLASSES (module {mid}).")


def _check_shader_names(mods: list[ModuleSpec]) -> None:
    """Shaders in prepass/ share a namespace with engine/shaders (header file and symbol <name>_<ext>): unique
    across all modules and against the central shaders."""
    owner: dict[str, str] = {}
    if ENGINE_SHADERS_DIR.is_dir():
        for f in sorted(ENGINE_SHADERS_DIR.iterdir()):
            if f.suffix in (".frag", ".comp", ".vert"):
                owner[shader_symbol(f)] = str(f)
    for m in mods:
        for f in _prepass_files(m.path):
            if f.suffix not in PREPASS_SHADER_EXTS:
                continue
            sym = shader_symbol(f)
            if sym in owner:
                raise ModuleError(f"{m.path / 'module.yaml'}: shader {f} yields {sym}.h like {owner[sym]}; shader names "
                                  f"are unique across all modules and engine/shaders (module {m.id}).")
            owner[sym] = str(f)


def _parse_module(yaml_path: Path) -> ModuleSpec:
    try:
        data = load_yaml(yaml_path.read_text(encoding="utf-8"))
    except (OSError, UnicodeDecodeError) as exc:
        raise ModuleError(f"{yaml_path}: file not readable: {exc}") from exc
    except yaml.YAMLError as exc:
        raise ModuleError(f"{yaml_path}: not valid YAML: {exc}") from exc
    if not isinstance(data, dict):
        raise ModuleError(f"{yaml_path}: expected a mapping at the top level.")
    mod_dir = yaml_path.parent
    _check_keys(yaml_path, "", data, TOP_KEYS)
    mid = _typed(yaml_path, data, "id", str)
    if mid != mod_dir.name:
        raise _fail(yaml_path, "id", f"'{mid}' must equal the folder name '{mod_dir.name}'.")
    version = _typed(yaml_path, data, "version", int)
    stage = _typed(yaml_path, data, "stage", str)
    if stage not in STAGES:
        raise _fail(yaml_path, "stage", f"{stage!r} is not allowed (module {mid}). Possible: {', '.join(STAGES)}")
    lab_only = _typed(yaml_path, data, "lab_only", bool, False)
    if lab_only:
        _check_lab_only(yaml_path, mid, stage, mod_dir)
    lab_hook = _typed(yaml_path, data, "lab_hook", str, None)
    if lab_hook is not None:
        if not lab_only:
            raise _fail(yaml_path, "lab_hook", f"only for lab_only: true; modules with an engine part use hooks (module "
                                               f"{mid}).")
        if lab_hook not in LAB_HOOKS:
            raise _fail(yaml_path, "lab_hook", f"unknown call site {lab_hook!r} (module {mid}). Possible: "
                                               f"{', '.join(LAB_HOOKS)}")
        if lab_hook.split(".")[0] != stage:
            raise _fail(yaml_path, "lab_hook", f"'{lab_hook}' does not belong to stage '{stage}' of module {mid}.")

    hooks: dict[str, int] = {}
    for hook, order in _typed(yaml_path, data, "hooks", dict, {}).items():
        if hook not in HOOKS:
            raise _fail(yaml_path, f"hooks.{hook}", f"unknown hook '{hook}' in module {mid}. Possible: {', '.join(HOOKS)}")
        if hook not in HOOK_SIGNATURES:
            raise _fail(yaml_path, f"hooks.{hook}", f"hook '{hook}' (module {mid}) has no signature in HOOK_SIGNATURES.")
        if not isinstance(order, int) or isinstance(order, bool):
            raise _fail(yaml_path, f"hooks.{hook}", f"order must be an integer, got {order!r}.")
        hooks[hook] = order
    if lab_only and hooks:
        raise _lab_only_fail(yaml_path, "hooks", "Shader hooks are", mid)
    # A module may serve hooks of several stages (e.g. film and paper part), but at least one belongs to stage.
    if hooks and not any(h.split(".")[0] == stage for h in hooks):
        raise _fail(yaml_path, "hooks", f"no hook belongs to stage '{stage}' of module {mid}.")

    prepass = _typed(yaml_path, data, "prepass", object, None)
    if prepass is not None:
        if not (isinstance(prepass, str) and _CLASS_NAME.fullmatch(prepass)):
            raise _fail(yaml_path, "prepass", f"expected the name of the prepass C++ class (e.g. Halation), "
                                              f"got {prepass!r} (module {mid}).")
    bake = _parse_bake(yaml_path, data.get("bake"), mid)
    if lab_only and prepass is not None:
        raise _lab_only_fail(yaml_path, "prepass", "A prepass is", mid)
    scope = _typed(yaml_path, data, "scope", str, None)
    if prepass is not None and scope is None:
        raise _fail(yaml_path, "scope", f"required for prepass (module {mid}). Possible: {', '.join(PREPASS_SCOPES)}")
    if prepass is None and scope is not None:
        raise _fail(yaml_path, "scope", f"only allowed for prepass (module {mid}).")
    if scope is not None and scope not in PREPASS_SCOPES:
        raise _fail(yaml_path, "scope", f"{scope!r} is not allowed (module {mid}). "
                                        f"Possible: {', '.join(PREPASS_SCOPES)}")
    if prepass in SHARED_PREPASS_SCOPES and scope != SHARED_PREPASS_SCOPES[prepass]:
        raise _fail(yaml_path, "scope", f"prepass {prepass} runs with scope: {SHARED_PREPASS_SCOPES[prepass]}, "
                                        f"not {scope} (module {mid}).")
    if not lab_only:
        _check_prepass_dir(yaml_path, mid, prepass, mod_dir)
    if lab_only and bake is not None:
        raise _lab_only_fail(yaml_path, "bake", "Baking from the pack is", mid)
    if hooks:
        if not (mod_dir / "stage.glsl").is_file():
            raise ModuleError(f"{yaml_path}: file {mod_dir / 'stage.glsl'} is missing (module {mid} has hooks).")
    elif prepass is None and bake is None and stage != "core" and not lab_only:
        raise _fail(yaml_path, "hooks", f"module {mid} has no hooks, no prepass and no bake and "
                                        f"would do nothing.")

    params = {str(n): _parse_param(yaml_path, str(n), p) for n, p in _typed(yaml_path, data, "params", dict, {}).items()}

    viewfinder = _typed(yaml_path, data, "viewfinder", str, "same")
    if viewfinder not in VIEWFINDER:
        raise _fail(yaml_path, "viewfinder", f"{viewfinder!r} is not allowed. Possible: {', '.join(VIEWFINDER)}")

    textures = []
    for i, t in enumerate(_typed(yaml_path, data, "textures", list, [])):
        if isinstance(t, dict):
            _check_keys(yaml_path, f"textures[{i}]", t, TEXTURE_KEYS)
        if not (isinstance(t, dict) and isinstance(t.get("name"), str) and t.get("source") in TEXTURE_SOURCES):
            raise _fail(yaml_path, f"textures[{i}]", f"expected name and source ({', '.join(TEXTURE_SOURCES)}).")
        if not _TEX_NAME.fullmatch(t["name"]):
            raise _fail(yaml_path, f"textures[{i}].name", f"'{t['name']}' is not valid as an identifier ([a-z][a-z0-9_]*).")
        fmt = t.get("format", "rgba16f")
        if fmt not in TEXTURE_FORMATS:
            raise _fail(yaml_path, f"textures[{i}].format",
                        f"{fmt!r} is not allowed. Possible: {', '.join(TEXTURE_FORMATS)}")
        dim = t.get("dim", "2d")
        if dim not in TEXTURE_DIMS:
            raise _fail(yaml_path, f"textures[{i}].dim", f"{dim!r} is not allowed. Possible: {', '.join(TEXTURE_DIMS)}")
        if t["source"] == "prepass" and prepass is None:
            raise _fail(yaml_path, f"textures[{i}].source",
                        f"'prepass' needs a prepass (field prepass, module {mid}).")
        textures.append(TextureSpec(t["name"], t["source"], fmt, dim))
    if sum(t.source == "prepass" for t in textures) > 1:
        raise _fail(yaml_path, "textures", f"at most one texture from the prepass per module (module {mid}).")

    reads = _typed(yaml_path, data, "reads", list, [])
    for r in reads:
        if not isinstance(r, str):
            raise _fail(yaml_path, "reads", f"expected names, got {r!r} (module {mid}).")
        # Spec §5.6: only outputs that arise in an earlier or the same hook. Prepasses compute their own
        # chain and are exempt. Whether the name exists is checked by load_modules (needs all modules).
        if r in HOOKS and hooks and prepass is None and HOOKS.index(r) > min(HOOKS.index(h) for h in hooks):
            raise _fail(yaml_path, "reads", f"module {mid} reads '{r}', which only exists after its own hook."
                                            f"{_renamed_hint(r)}")

    uniforms = _typed(yaml_path, data, "uniforms", int, 0)
    if uniforms < 0:
        raise _fail(yaml_path, "uniforms", "must be >= 0.")
    if not hooks and prepass is None and bake is not None and uniforms:
        raise _fail(yaml_path, "uniforms", f"a pure bake module (without hooks and prepass) has no uniforms, "
                                           f"expected 0 (module {mid}).")
    if not hooks and prepass is None and bake is not None:
        # Without hooks no shader reads live controls or textures of this module
        for n, p in params.items():
            if p.legacy is not None:
                raise _fail(yaml_path, f"params.{n}.legacy", f"a pure bake module (without hooks and prepass) has "
                                                             f"no live controls with legacy (module {mid}).")
        if textures:
            raise _fail(yaml_path, "textures", f"a pure bake module (without hooks and prepass) has no textures "
                                               f"(module {mid}).")

    selectable = _typed(yaml_path, data, "selectable", bool, False)
    plugin = _typed(yaml_path, data, "plugin", str, None)
    if lab_only:
        for n, p in params.items():
            if p.art != "lab":
                raise _fail(yaml_path, f"params.{n}.art", f"for lab_only: true all controls are art: lab, got "
                                                          f"art: {p.art} (module {mid}).")
        for fld, val, what in (("uniforms", uniforms, "Uniforms are"), ("textures", textures, "Textures are"),
                               ("reads", reads, "Inputs from the shader (reads) are"),
                               ("selectable", selectable, "A creative block (selectable) is")):
            if val:
                raise _lab_only_fail(yaml_path, fld, what, mid)
        if plugin is None:
            raise _fail(yaml_path, "plugin", f"required for lab_only: true: a lab-only module brings its own lab plugin "
                                             f"(module {mid}).")
    if plugin is not None and not _PLUGIN_NAME.fullmatch(plugin):
        raise _fail(yaml_path, "plugin", f"'{plugin}' is not valid as a short name (e.g. dodge-burn, module {mid}).")
    if plugin in CORE_PLUGINS:
        raise _fail(yaml_path, "plugin", f"'{plugin}' is a core plugin (nlg.op.{plugin}) and belongs to no module "
                                         f"(module {mid}).")
    for n, p in params.items():
        if p.pack is None:
            continue
        fld = f"params.{n}.pack.plugin"
        if stage != "core" and p.pack.plugin is not None:
            raise _fail(yaml_path, fld, f"only allowed in stage: core; a module uses its field plugin (module {mid}).")
        if stage == "core" and p.pack.plugin is None:
            raise _fail(yaml_path, fld, f"required in stage: core (core plugin, e.g. reciprocity; module {mid}).")
        if p.pack.plugin is not None and p.pack.plugin not in CORE_PLUGINS:
            raise _fail(yaml_path, fld, f"'{p.pack.plugin}' is not in CORE_PLUGINS ({', '.join(CORE_PLUGINS)}; "
                                        f"module {mid}).")
    packed = [n for n, p in params.items() if p.pack is not None and p.pack.plugin is None]
    if plugin is None and selectable:
        raise _fail(yaml_path, "plugin", f"required for selectable: true (module {mid}).")
    if plugin is None and packed:
        raise _fail(yaml_path, "plugin", f"required because controls have pack ({', '.join(packed)}; module {mid}).")
    role = _typed(yaml_path, data, "creative_role", str, None)
    if role is not None and not selectable:
        raise _fail(yaml_path, "creative_role", f"only allowed for selectable: true (module {mid}).")
    if selectable and role is None:
        raise _fail(yaml_path, "creative_role", f"required for selectable: true (module {mid}). "
                                                f"Possible: {', '.join(CREATIVE_ROLES)}")
    if role is not None and role not in CREATIVE_ROLES:
        raise _fail(yaml_path, "creative_role", f"{role!r} is not allowed (module {mid}). "
                                                f"Possible: {', '.join(CREATIVE_ROLES)}")
    exclusive = _typed(yaml_path, data, "exclusive", str, None)
    if exclusive is not None and not selectable:
        raise _fail(yaml_path, "exclusive", f"only allowed for selectable: true (module {mid}).")
    if exclusive is not None and bake is None:
        raise _fail(yaml_path, "exclusive", f"needs bake: the group takes effect while baking (module {mid}).")
    if exclusive is not None and not _OUT_NAME.fullmatch(exclusive):
        raise _fail(yaml_path, "exclusive", f"{exclusive!r} is not valid as a group name ([a-z][a-z0-9_]*; "
                                            f"module {mid}).")
    if exclusive is not None and bake is not None and bake.site == "exposure":
        raise _fail(yaml_path, "exclusive", f"at exposure every entry counts; exclusive only at film/output (module "
                                            f"{mid}).")
    variants = _parse_variants(yaml_path, data, selectable, mid)
    inputs = _parse_inputs(yaml_path, data, mid)
    ui, title = _parse_ui(yaml_path, data, stage, mid, lab_only)
    for n, p in params.items():
        if p.kind == "list" and ui != "own":
            raise _fail(yaml_path, f"params.{n}.kind", f"'list' needs ui: own: the standard card shows no lists "
                                                       f"(docs/46 §8), got ui: {ui} (module {mid}).")
        if p.kind == "list" and not selectable:
            raise _fail(yaml_path, f"params.{n}.kind", f"'list' needs selectable: true: engine, lab and app only emit "
                                                       f"the schema of a list for selectable modules "
                                                       f"(list_schemas); in a non-selectable module it would be "
                                                       f"checked nowhere (module {mid}).")
    own_card = _check_ui_dir(yaml_path, mid, ui, lab_only, mod_dir)
    objects = _parse_objects(yaml_path, data, params, mid)
    if lab_only and inputs:
        raise _lab_only_fail(yaml_path, "inputs", "Inputs (inputs) are", mid)
    if inputs and stage == "core":
        raise _fail(yaml_path, "inputs", f"the core has no inputs; only modules with uniforms read them "
                                         f"(module {mid}).")
    if selectable and bake is None:
        raise _fail(yaml_path, "bake", f"required for selectable: true (module {mid}). A selectable module takes effect "
                                       f"through its baked values.")
    # Non-selectable modules bake on every bake (bake_modules), at every bake site; the app always bakes them
    # itself (Plan 5b, task 1)
    if bake is not None and not selectable and not bake.engine:
        raise _fail(yaml_path, "bake.engine", f"required true for site: {bake.site} without selectable (module {mid}): the "
                                              f"app bakes non-selectable modules itself on every bake "
                                              f"(bake_from_pack_{mid} in engine.cpp).")
    # Per plugin (pack.plugin in the core, otherwise the plugin of the module) the paths are unique
    seen_paths: dict[tuple[str | None, str], str] = {}
    for n in (n for n, p in params.items() if p.pack is not None):
        owner_plugin, pp = params[n].pack.plugin or plugin, params[n].pack.path
        for (op, other), owner in seen_paths.items():
            if op == owner_plugin and (pp == other or pp.startswith(other + ".") or other.startswith(pp + ".")):
                raise _fail(yaml_path, f"params.{n}.pack.path", f"'{pp}' conflicts with '{other}' of control {owner}; "
                                                               f"paths are unique per module (module {mid}).")
        seen_paths[(owner_plugin, pp)] = n

    if ui == "standard":
        _check_standard_ui(yaml_path, mid, title, params, objects, selectable, variants)
    elif own_card:
        _check_own_card_texts(yaml_path, mid, title, params, objects, selectable)

    if lab_only:
        # before _param_values: there the values would otherwise fail with "only live controls" (for lab_only all controls are
        # art: lab), without naming the cause
        for fld in ("without_hq", "viewfinder_set"):
            if data.get(fld):
                raise _lab_only_fail(yaml_path, fld, "Values in the viewfinder are", mid)
        if viewfinder != "same":
            raise _lab_only_fail(yaml_path, "viewfinder", f"viewfinder: {viewfinder} is", mid)
    without_hq = _param_values(yaml_path, data, "without_hq", params, mid)
    viewfinder_set = _param_values(yaml_path, data, "viewfinder_set", params, mid)
    if viewfinder == "off" and not viewfinder_set:
        raise _fail(yaml_path, "viewfinder_set", f"required for viewfinder: off (module {mid}): control values in the viewfinder.")

    approx_hooks: tuple[str, ...] = ()
    if hooks:
        src = strip_comments((mod_dir / "stage.glsl").read_text(encoding="utf-8"))
        _check_namespace(mod_dir / "stage.glsl", src, mid)
        approx_hooks = tuple(h for h in hooks if re.search(rf"\b{mid}_{h.replace('.', '_')}_viewfinder\s*\(", src))
        if approx_hooks and viewfinder != "approx":
            raise _fail(yaml_path, "viewfinder", f"stage.glsl has a viewfinder approximation ({', '.join(approx_hooks)}), "
                                                 f"which requires viewfinder: approx (module {mid}).")
        if viewfinder == "approx" and not approx_hooks and prepass is None:
            raise _fail(yaml_path, "viewfinder", f"approx needs <id>_<hook>_viewfinder in stage.glsl or a prepass "
                                                 f"(prepass, approximation in Prepass::set_viewfinder) (module {mid}).")
    # before _parse_parity: off, sets and second_exposure would otherwise fail there on live controls or selectable, without
    # naming the cause. An empty parity ({} or only empty entries) is allowed.
    raw_parity = data.get("parity")
    if lab_only and isinstance(raw_parity, dict) and any(v not in (None, False, [], {}) for v in raw_parity.values()):
        raise _lab_only_fail(yaml_path, "parity", "Parity with the engine is", mid)
    parity = _parse_parity(yaml_path, data, mid, params, selectable, variants)
    depth_when = _parse_depth_when(yaml_path, data, mid, params, reads)
    if stage != "core":
        _check_required_files(yaml_path, mid)
    return ModuleSpec(
        id=mid, version=version, stage=stage, hooks=hooks, params=params, viewfinder=viewfinder,
        textures=textures, prepass=prepass, reads=list(reads),
        selectable=selectable, path=mod_dir, uniforms=uniforms,
        without_hq=without_hq, viewfinder_set=viewfinder_set, approx_hooks=approx_hooks,
        plugin=plugin, creative_role=role, exclusive=exclusive, bake=bake, variants=variants, inputs=inputs,
        ui=ui, title=title, objects=objects, parity=parity, lab_only=lab_only, lab_hook=lab_hook, scope=scope,
        own_card=own_card, depth_when=depth_when,
    )


def _parse_depth_when(path: Path, data: dict, mid: str, params: dict[str, ParamSpec], reads) -> str | None:
    """depth_when: the number control whose value ≠ 0 means that the module uses the scene depth. Required exactly
    when reads contains scene.depth (the app estimates the depth only for modules that are on)."""
    name = _typed(path, data, "depth_when", str, None)
    if name is None:
        if "scene.depth" in reads:
            raise _fail(path, "depth_when", f"required with reads: [scene.depth]: the number control that switches "
                                            f"the use of the depth on (module {mid}).")
        return None
    if "scene.depth" not in reads:
        raise _fail(path, "depth_when", f"only with reads: [scene.depth] (module {mid}).")
    p = params.get(name)
    if p is None or p.kind != "number" or p.art != "live":
        raise _fail(path, "depth_when", f"'{name}' is not a live number control of module {mid}.")
    return name


def pascal(mid: str) -> str:
    """Module ID in PascalCase for Kotlin names (light_leak -> LightLeak): prefix of the files in ui/ and of the card."""
    return "".join(part[:1].upper() + part[1:] for part in mid.split("_"))


def _check_ui_dir(path: Path, mid: str, ui: str, lab_only: bool, mod_dir: Path) -> bool:
    """Folder ui/ (Plan 5b, task 7): only with ui: own and not with lab_only. It contains exactly one file
    <Pascal(id)>Card.kt with an @Composable fun <Pascal(id)>Card(…); further files only as .kt with the prefix
    <Pascal(id)> (hidden ones like .DS_Store do not count). Every .kt file is in the package app.nlg.modules.<id>.
    Package and function name are checked by text search; the parameter list is checked only by the Kotlin compiler via the
    call in ModuleOwnCards.kt. True if the module has an own card."""
    d = mod_dir / UI_DIR
    if not d.exists():
        return False
    if lab_only:
        raise _fail(path, "ui", f"folder {d} (ui/) not allowed for lab_only: true; a lab-only module has no "
                                f"card in the app (module {mid}).")
    if ui != "own":
        raise _fail(path, "ui", f"folder {d} (ui/) needs ui: own, got ui: {ui} (module {mid}). The "
                                f"standard card comes from the generator; an own card is called ui: own.")
    if not d.is_dir():
        raise _fail(path, "ui", f"{d} must be a folder (own card in ui/, module {mid}).")
    name = pascal(mid)
    card = d / f"{name}Card.kt"
    files = []
    for f in sorted(d.iterdir()):
        if f.name.startswith("."):
            continue
        if not f.is_file() or f.suffix != ".kt" or not f.name.startswith(name):
            raise ModuleError(f"{path}: {f} not allowed in ui/; allowed are {name}Card.kt and further .kt files "
                              f"starting with {name} (module {mid}).")
        files.append(f)
    if not card.is_file():
        raise ModuleError(f"{path}: {card} is missing: ui/ needs exactly the card {name}Card.kt (module {mid}).")
    # Every file in ui/ lies in the package of the module: all ui/ folders are source folders of core/lookui, and equal
    # names in different modules would otherwise collide.
    package = f"{UI_PACKAGE}.{mid}"
    for f in files:
        if not re.search(rf"^\s*package\s+{re.escape(package)}\s*;?\s*$", f.read_text(encoding="utf-8"), re.M):
            raise ModuleError(f"{path}: {f}: expected package {package} (module {mid}).")
    text = card.read_text(encoding="utf-8")
    if not re.search(rf"@Composable\s+(?:(?:public|internal)\s+)?fun\s+{name}Card\s*\(", text):
        raise ModuleError(f"{path}: {card}: expected @Composable fun {name}Card(…) with the parameter list of the "
                          f"standard card (module {mid}).")
    return True


def _parse_ui(path: Path, data: dict, stage: str, mid: str, lab_only: bool = False) -> tuple[str, dict[str, str]]:
    """Fields ui (default standard, for the core and for lab_only none) and title. Only the core and the lab-only modules
    have no card (ui: none)."""
    ui = _typed(path, data, "ui", str, "none" if stage == "core" or lab_only else "standard")
    if ui not in UI_KINDS:
        raise _fail(path, "ui", f"{ui!r} is not allowed (module {mid}). Possible: {', '.join(UI_KINDS)}")
    if lab_only and ui != "none":
        raise _fail(path, "ui", f"none expected for lab_only: true; a lab-only module has no card in the app "
                                f"(module {mid}).")
    if ui == "none" and stage != "core" and not lab_only:
        raise _fail(path, "ui", f"none only for stage: core or lab_only: true; every other module has a card (own "
                                f"or standard, module {mid}).")
    if stage == "core" and ui != "none":
        raise _fail(path, "ui", f"the core has no card, expected none (module {mid}).")
    return ui, _loc_dict(path, "title", data.get("title", {}))


def _parse_objects(path: Path, data: dict, params: dict[str, ParamSpec], mid: str) -> dict[str, ObjectSpec]:
    """Field objects: {<path prefix>: {level, label, help}}. The path prefix is before a dot in at least one pack.path of the
    module (without pack.plugin)."""
    raw = _typed(path, data, "objects", dict, {})
    paths = [p.pack.path for p in params.values() if p.pack is not None and p.pack.plugin is None]
    out: dict[str, ObjectSpec] = {}
    for prefix, o in raw.items():
        fld = f"objects.{prefix}"
        if not (isinstance(prefix, str) and _PACK_PATH.fullmatch(prefix)):
            raise _fail(path, fld, f"expected a path prefix like strength or layerFactors (module {mid}).")
        if not any(pp.startswith(prefix + ".") for pp in paths):
            raise _fail(path, fld, f"'{prefix}' is not before a dot in any pack.path of the module (module {mid}).")
        if not isinstance(o, dict):
            raise _fail(path, fld, f"expected a mapping {{level, label, help}} (module {mid}).")
        _check_keys(path, fld, o, OBJECT_KEYS)
        level = o.get("level", "basic")
        if level not in LEVELS:
            raise _fail(path, f"{fld}.level", f"{level!r} is not allowed. Possible: {', '.join(LEVELS)}")
        out[prefix] = ObjectSpec(level, _loc_dict(path, f"{fld}.label", o.get("label", {})),
                                 _loc_dict(path, f"{fld}.help", o.get("help", {})))
    return out


def param_group(p: ParamSpec) -> str | None:
    """Object of a parameter (subheading of the standard card, ParamInfo.group): pack.path without the last
    segment if the path has a dot (attenuation for attenuation.green), otherwise None."""
    if p.pack is None or "." not in p.pack.path:
        return None
    return p.pack.path.rsplit(".", 1)[0]


def _card_params(params: dict[str, ParamSpec], selectable: bool) -> list[str]:
    if selectable:
        return [n for n, p in params.items() if p.art == "baked" and p.pack is not None and p.kind in STANDARD_KINDS]
    return [n for n, p in params.items() if p.art == "live"]


def standard_card_params(spec: ModuleSpec) -> list[str]:
    """Controls that the standard card shows (scope cut 3), in YAML order: for non-selectable modules the
    live controls, for selectable ones the baked values (art: baked) with pack of the kinds number, enum and bool. It does not show baked values of non-selectable
    modules, lists and live controls of selectable modules."""
    return _card_params(spec.params, spec.selectable)


def _need_texts(path: Path, fld: str, texts: dict[str, str], mid: str, optional: bool = False,
                who: str = "ui: standard") -> None:
    """Texts in all languages (TEXT_LANGS); optional: either none at all or all. who names the card in the
    message."""
    if optional and not texts:
        return
    missing = [lang for lang in TEXT_LANGS if not texts.get(lang)]
    if missing:
        raise _fail(path, fld, f"{who} needs texts in {', '.join(TEXT_LANGS)}, {', '.join(missing)} is missing "
                               f"(module {mid}).")


OWN_CARD_WHO = "ui: own with ui/"


def card_text_params(spec: "ModuleSpec") -> list[str]:
    """Controls whose texts the generator writes into module_strings.xml/ModuleStrings.kt, in YAML order: for
    ui: standard the controls shown (standard_card_params), for an own card in ui/ (own_card) all controls
    except art: lab, because only the card knows which of them it shows. Otherwise none."""
    if spec.ui == "standard":
        return standard_card_params(spec)
    if spec.own_card:
        return [n for n, p in spec.params.items() if p.art != "lab"]
    return []


def _check_own_card_texts(path: Path, mid: str, title: dict[str, str], params: dict[str, ParamSpec],
                          objects: dict[str, ObjectSpec], selectable: bool) -> None:
    """Texts of an own card in ui/ (Plan 5b, acceptance U3) that it fetches via ModuleStrings: title and label of the
    controls that the standard card would also show (_card_params) are required in all languages. label of further
    controls (except art: lab), help, choice_labels and the texts of the objects are optional, but then complete."""
    _need_texts(path, "title", title, mid, who=OWN_CARD_WHO)
    shown = set(_card_params(params, selectable))
    for n, p in params.items():
        if p.art == "lab":
            continue
        _need_texts(path, f"params.{n}.label", p.label, mid, optional=n not in shown, who=OWN_CARD_WHO)
        _need_texts(path, f"params.{n}.help", p.help, mid, optional=True, who=OWN_CARD_WHO)
        for c, texts in p.choice_labels.items():
            _need_texts(path, f"params.{n}.choice_labels.{c}", texts, mid, who=OWN_CARD_WHO)
    for prefix, o in objects.items():
        _need_texts(path, f"objects.{prefix}.label", o.label, mid, optional=True, who=OWN_CARD_WHO)
        _need_texts(path, f"objects.{prefix}.help", o.help, mid, optional=True, who=OWN_CARD_WHO)


def _check_standard_ui(path: Path, mid: str, title: dict[str, str], params: dict[str, ParamSpec],
                       objects: dict[str, ObjectSpec], selectable: bool, variants: tuple[str, ...]) -> None:
    """Requirements of the standard card: title, texts of the controls shown (label, help optional, for enum every choice),
    texts of the objects, range and a default (not null) for every number shown (range and initial value of the
    slider); a selectable module has no live controls (R51) and no variants."""
    _need_texts(path, "title", title, mid)
    if variants:
        raise _fail(path, "variants", f"ui: standard shows no variant picker; a selectable module with "
                                      f"variants ({', '.join(variants)}) needs ui: own, otherwise variants: [] "
                                      f"(module {mid}).")
    if selectable:
        for n, p in params.items():
            if p.art == "live":
                raise _fail(path, f"params.{n}.art", f"live controls of a selectable module are not supported on the standard card "
                                                     f"(ui: standard with selectable: true); "
                                                     f"use ui: own (module {mid}).")
    for n in _card_params(params, selectable):
        p = params[n]
        _need_texts(path, f"params.{n}.label", p.label, mid)
        _need_texts(path, f"params.{n}.help", p.help, mid, optional=True)
        if p.kind == "number" and p.range is None:
            raise _fail(path, f"params.{n}.range", f"ui: standard shows the number as a slider and needs range "
                                                   f"[min, max] for it (module {mid}).")
        if p.kind == "number" and p.default is None:
            raise _fail(path, f"params.{n}.default", f"ui: standard shows the number as a slider and needs "
                                                     f"a default for it; default: null is not allowed here "
                                                     f"(module {mid}).")
        if p.kind == "enum":
            missing = [c for c in (p.choices or ()) if c not in p.choice_labels]
            if missing:
                raise _fail(path, f"params.{n}.choice_labels", f"ui: standard needs texts for every choice, "
                                                               f"{', '.join(missing)} is missing (module {mid}).")
            for c in p.choices or ():
                _need_texts(path, f"params.{n}.choice_labels.{c}", p.choice_labels[c], mid)
        group = param_group(p)
        if group is not None and group not in objects:
            raise _fail(path, f"objects.{group}", f"control {n} is under the subheading of its object "
                                                  f"'{group}'; ui: standard needs objects.{group}.label for it "
                                                  f"(module {mid}).")
    for prefix, o in objects.items():
        _need_texts(path, f"objects.{prefix}.label", o.label, mid)
        _need_texts(path, f"objects.{prefix}.help", o.help, mid, optional=True)


def _input_value(v: Any) -> float | None:
    """A default value of an input: number or nan (YAML reads nan as text, .nan as float); otherwise None."""
    if _is_number(v):
        return float(v)
    if isinstance(v, str) and v.lower() in ("nan", ".nan"):
        return math.nan
    return None


def _parse_inputs(path: Path, data: dict, mid: str) -> tuple[InputSpec, ...]:
    """Field inputs: list of {name, size (default 1), default (default 0: number, nan or list of length size),
    set_by (default caller)}. Names [a-z][a-z0-9_]*, not size or *_size (collides with <MODULE>_<INPUT>_SIZE in
    ModuleInputs.kt) and unique per module; together at most MODULE_INPUT_COUNT values."""
    raw = _typed(path, data, "inputs", list, [])
    out: list[InputSpec] = []
    total = 0
    for i, r in enumerate(raw):
        fld = f"inputs[{i}]"
        if not isinstance(r, dict):
            raise _fail(path, fld, f"expected {{name, size, default}}, got {r!r} (module {mid}).")
        _check_keys(path, fld, r, INPUT_KEYS)
        name = r.get("name")
        if not (isinstance(name, str) and _OUT_NAME.fullmatch(name)):
            raise _fail(path, f"{fld}.name", f"{name!r} is not valid as a name ([a-z][a-z0-9_]*; module {mid}).")
        if name == "size" or name.endswith("_size"):
            raise _fail(path, f"{fld}.name", f"'{name}' is forbidden: size and *_size collide with "
                                             f"<MODULE>_<INPUT>_SIZE in ModuleInputs.kt (module {mid}).")
        if any(o.name == name for o in out):
            raise _fail(path, f"{fld}.name", f"'{name}' is duplicate; names are unique per module (module {mid}).")
        size = r.get("size", 1)
        if not isinstance(size, int) or isinstance(size, bool) or size < 1:
            raise _fail(path, f"{fld}.size", f"expected an integer ≥ 1, got {size!r} (module {mid}).")
        dv = r.get("default", 0.0)
        if isinstance(dv, list):
            vals = [_input_value(x) for x in dv]
            if len(vals) != size or any(x is None for x in vals):
                raise _fail(path, f"{fld}.default", f"list of {size} numbers (or nan) expected, got {dv!r} "
                                                    f"(module {mid}).")
        else:
            one = _input_value(dv)
            if one is None:
                raise _fail(path, f"{fld}.default", f"number, nan or list of length size expected, got {dv!r} "
                                                    f"(module {mid}).")
            vals = [one] * size
        set_by = r.get("set_by", "caller")
        if set_by not in INPUT_SET_BY:
            raise _fail(path, f"{fld}.set_by", f"{set_by!r} is not allowed. Possible: {', '.join(INPUT_SET_BY)} "
                                               f"(module {mid}).")
        total += size
        out.append(InputSpec(name, size, tuple(vals), set_by))
    if total > MODULE_INPUT_COUNT:
        raise _fail(path, "inputs", f"{total} values in total, at most {MODULE_INPUT_COUNT} (kModuleInputCount; "
                                    f"module {mid}).")
    return tuple(out)


def _parse_variants(path: Path, data: dict, selectable: bool, mid: str) -> tuple[str, ...]:
    """Field variants: IDs of the blocks of a selectable module (required for selectable, list may be empty).
    Uniqueness across all modules is checked by load_modules."""
    if "variants" not in data:
        if selectable:
            raise _fail(path, "variants", f"required for selectable: true (module {mid}); without blocks: [].")
        return ()
    if not selectable:
        raise _fail(path, "variants", f"only allowed for selectable: true (module {mid}).")
    raw = data["variants"]
    if not isinstance(raw, list):
        raise _fail(path, "variants", f"expected a list of IDs, got {raw!r} (module {mid}).")
    for v in raw:
        if not (isinstance(v, str) and _VARIANT_ID.fullmatch(v)):
            raise _fail(path, "variants", f"{v!r} is not valid as a variant ID ([a-z0-9][a-z0-9-]*; module {mid}).")
    if len(set(raw)) != len(raw):
        raise _fail(path, "variants", f"duplicate ID (module {mid}).")
    return tuple(raw)


def _param_values(path: Path, data: dict, key: str, params: dict[str, ParamSpec], mid: str) -> dict[str, float]:
    """Field without_hq or viewfinder_set: {control: value}. The control must exist and be a live control of kind: number,
    with or without legacy (the engine sets it in FilmSettings, field as in set_module_param); the value must lie in
    range."""
    out: dict[str, float] = {}
    for name, v in _typed(path, data, key, dict, {}).items():
        fld = f"{key}.{name}"
        p = params.get(name)
        if p is None:
            raise _fail(path, fld, f"control '{name}' does not exist in module {mid}. Possible: {', '.join(params) or '-'}")
        if p.kind != "number" or p.art != "live":
            raise _fail(path, fld, f"only live controls of kind: number (field in FilmSettings) are possible, got "
                                   f"kind: {p.kind}, art: {p.art} (module {mid}).")
        if not _is_number(v):
            raise _fail(path, fld, f"number expected, got {v!r}.")
        if p.range is not None and not (p.range[0] <= v <= p.range[1]):
            raise _fail(path, fld, f"{v:g} is outside {p.range[0]:g} … {p.range[1]:g}.")
        out[name] = float(v)
    return out


_COMMENT_RE = re.compile(r"//[^\n]*|/\*.*?\*/", re.S)


def strip_comments(src: str) -> str:
    """GLSL without comments (line breaks stay)."""
    return _COMMENT_RE.sub(lambda m: "\n" * m.group(0).count("\n"), src)


def _top_level(src: str) -> str:
    """Text at the top level: content of {...} and (...) is dropped (function bodies, parameter lists)."""
    out, depth = [], 0
    for ch in src:
        if ch in "{(":
            if depth == 0:
                out.append(ch)
            depth += 1
        elif ch in "})":
            depth -= 1
            if depth == 0:
                out.append(ch)
        elif depth == 0:
            out.append(ch)
    return "".join(out)


def _check_namespace(path: Path, src: str, mid: str) -> None:
    """Functions, constants and #define at the top level start with <id>_ or <ID>_: all modules end up in one
    translation unit. src without comments."""
    names = re.findall(r"^\s*#\s*define\s+(\w+)", src, re.M)
    top = _top_level(re.sub(r"^\s*#[^\n]*", "", src, flags=re.M))
    for stmt in re.split(r"[;}]", top):
        stmt = " ".join(stmt.split())
        if not stmt:
            continue
        fn = re.fullmatch(r"(?:\w+ )+(\w+) ?\(\) ?\{?", stmt)
        if fn:
            names.append(fn.group(1))
            continue
        decl = re.fullmatch(r"(?:const )?\w+ (.+)", stmt)
        if decl:
            names += re.findall(r"(?:^|,) ?(\w+) ?(?:\[[^\]]*\])? ?(?:=|$)", decl.group(1))
    for n in names:
        if not (n.startswith(f"{mid}_") or n.startswith(f"{mid.upper()}_")):
            raise ModuleError(f"{path}: '{n}' at the top level must start with {mid}_ or {mid.upper()}_ "
                              f"(all modules share one translation unit; module {mid}).")


def _pattern_re(pat: str) -> re.Pattern:
    tail = r"\b" if pat[-1].isalnum() or pat[-1] == "_" else ""
    return re.compile(r"(?<![\w.])" + re.escape(pat) + tail)


def _renamed_hint(r: str) -> str:
    """Hint for a former read name of the core that is now only the hook (otherwise empty)."""
    new = RENAMED_CORE_READS.get(r)
    return f" Note: '{r}' is a hook; the core data has been called '{new}' since Plan 4a." if new else ""


def _check_core_tables() -> None:
    """Tables of the schema: no read name of the core (CORE_READS) is also a hook."""
    both = sorted(set(CORE_READS) & set(HOOKS))
    if both:
        raise ModuleError(f"CORE_READS: {', '.join(both)} is also a hook; read names of the core must differ from "
                          f"the hooks.")


def _check_reads(m: ModuleSpec, mods: list[ModuleSpec]) -> None:
    """reads check (§5.6) on stage.glsl: read names of the core, uniforms and textures of other modules."""
    path = m.path / "stage.glsl"
    src = strip_comments(path.read_text(encoding="utf-8"))
    covered: set[str] = set()
    for name, pats in CORE_READS.items():
        for pat in pats:
            if pat.startswith("f."):
                covered.add(pat[2:])
            if _pattern_re(pat).search(src) and name not in m.reads:
                old = [r for r in m.reads if RENAMED_CORE_READS.get(r) == name]
                hint = _renamed_hint(old[0]) if old else ""
                raise ModuleError(f"{path}: '{pat}' needs reads: [{name}] in module.yaml (module {m.id}).{hint}")
    for fld in sorted(set(re.findall(r"(?<![\w.])f\.(\w+)", src))):
        if fld == f"mod_{m.id}":
            continue
        if fld.startswith("mod_"):
            other = fld[4:]
            if other not in m.reads:
                raise ModuleError(f"{path}: f.{fld} belongs to module {other} and needs reads: [{other}] (module {m.id}).")
            continue
        if fld not in covered:
            raise ModuleError(f"{path}: f.{fld} is not covered by any read name of the core (CORE_READS: "
                              f"{', '.join(CORE_READS)}) (module {m.id}).")
    for o in mods:
        if o.id == m.id:
            continue
        for t in o.textures:
            if re.search(rf"\b{o.id}_{t.name}(_t)?\b", src) and f"{o.id}.{t.name}" not in m.reads:
                raise ModuleError(f"{path}: texture {o.id}_{t.name} needs reads: [{o.id}.{t.name}] (module {m.id}).")


def _sort_key(m: ModuleSpec) -> tuple:
    # Modules without a hook (prepass only) come last.
    if not m.hooks:
        return (len(HOOKS), 0, m.id)
    first = min(m.hooks, key=HOOKS.index)
    return (HOOKS.index(first), m.hooks[first], m.id)


def _check_plugins_and_writes(mods: list[ModuleSpec], by_id: dict[str, ModuleSpec]) -> None:
    """plugin is unique across all modules. bake.writes: exactly one module writes an own table, a shared
    output (SHARED_BAKE_OUTPUTS) needs its owner."""
    plugins: dict[str, str] = {}
    writers: dict[str, str] = {}
    for m in mods:
        yml = m.path / "module.yaml"
        if m.plugin is not None:
            if m.plugin in plugins:
                raise _fail(yml, "plugin", f"'{m.plugin}' (module {m.id}) is already used by module {plugins[m.plugin]}.")
            plugins[m.plugin] = m.id
        if m.bake is None:
            continue
        for w in m.bake.writes:
            owner = SHARED_BAKE_OUTPUTS.get(w)
            if owner is not None:
                if owner != "core" and owner not in by_id:
                    raise _fail(yml, "bake.writes", f"'{w}' requires module {owner}, which is missing (module {m.id}).")
                continue
            if w in writers:
                raise _fail(yml, "bake.writes", f"table '{w}' is already written by module {writers[w]}; own tables "
                                                f"belong to exactly one module (module {m.id}).")
            writers[w] = m.id


def _check_variants(mods: list[ModuleSpec], by_id: dict[str, ModuleSpec]) -> None:
    """Variant IDs are unique across all modules and are not a module ID."""
    owner: dict[str, str] = {}
    for m in mods:
        yml = m.path / "module.yaml"
        for v in m.variants:
            if v in by_id:
                raise _fail(yml, "variants", f"'{v}' is a module ID (module {m.id}).")
            if v in owner:
                raise _fail(yml, "variants", f"'{v}' already belongs to module {owner[v]} (module {m.id}).")
            owner[v] = m.id


def _check_pack_namespace(mods: list[ModuleSpec]) -> None:
    """Namespace of the pack keys (Plan 5b, scope cut 10): a pack key <plugin>.<path> of a module equals
    neither a pack key nor a recipe name <module>.<control> of another module. Both name forms lie
    close together (aging.years of the lab module film_aging, plugin aging, next to the shader module aging); equality
    would make recipe and pack keys ambiguous. Checked across all modules including lab_only."""
    names: dict[str, list[tuple[str, str, str]]] = {}  # name -> [(module, control, kind)]
    for m in mods:
        for n, p in m.params.items():
            names.setdefault(qualified(m, n), []).append((m.id, n, "recipe name"))
            if p.pack is not None and (p.pack.plugin or m.plugin):
                names.setdefault(pack_key(m, n), []).append((m.id, n, "pack key"))
    for key, owners in names.items():
        packs = [o for o in owners if o[2] == "pack key"]
        for pm, pn, _ in packs:
            other = next((o for o in owners if o[0] != pm), None)
            if other is not None:
                om, on, what = other
                raise _fail(_yaml_of(mods, pm), f"params.{pn}.pack.path",
                            f"pack key '{key}' (module {pm}, control {pn}) equals the {what} '{key}' of module "
                            f"{om} (control {on}); pack keys and recipe names of other modules must differ"
                            f".")


def _yaml_of(mods: list[ModuleSpec], mid: str) -> Path:
    return next(m.path for m in mods if m.id == mid) / "module.yaml"


def load_modules(root: Path) -> list[ModuleSpec]:
    """Reads all `<root>/*/module.yaml`, checks them and sorts by hook order, then `order`."""
    _check_core_tables()
    root = Path(root)
    if not root.is_dir():
        raise ModuleError(f"{root}: module directory is missing.")
    mods = [_parse_module(p) for p in sorted(root.glob("*/module.yaml"))]
    owner: dict[tuple[str, int], ModuleSpec] = {}
    legacy_seen: dict[tuple[str, Any], str] = {}
    for m in mods:  # the id equals the folder name, so it is unique
        yml = m.path / "module.yaml"
        for hook, order in m.hooks.items():
            other = owner.get((hook, order))
            if other is not None:
                raise ModuleError(f"{yml}: Field 'hooks.{hook}': order {order} is already taken in the hook by module {other.id}.")
            owner[(hook, order)] = m
        for pname, p in m.params.items():
            if p.legacy is None:
                continue
            for what, val in (("c_field", p.legacy.c_field), ("name", p.legacy.name)):
                prev = legacy_seen.get((what, val))
                if prev is not None:
                    raise _fail(yml, f"params.{pname}.legacy.{what}", f"{val!r} is already taken ({prev}).")
                legacy_seen[(what, val)] = f"module {m.id}, control {pname}"
    by_id = {m.id: m for m in mods}
    _check_shader_names(mods)
    _check_plugins_and_writes(mods, by_id)
    _check_variants(mods, by_id)
    for m in mods:
        yml = m.path / "module.yaml"
        for r in m.reads:
            if r in HOOKS or r in CORE_READS:
                continue
            if r in by_id:
                if r == m.id:
                    raise _fail(yml, "reads", f"module {m.id} names itself.")
                # Spec §5.6: not from the future. The module read runs earlier (earlier hook, in the same hook
                # smaller order); without hooks (prepass only) there is no order in the film shader.
                o = by_id[r]
                if m.hooks and o.hooks and _sort_key(o)[:2] >= _sort_key(m)[:2]:
                    raise _fail(yml, "reads", f"module {m.id} reads module {r}, which only runs afterwards (reading from the "
                                              f"future, spec §5.6).")
                continue
            mod_id, _, tex = r.partition(".")
            if mod_id in by_id and tex:
                if not any(t.name == tex for t in by_id[mod_id].textures):
                    raise _fail(yml, "reads", f"unknown texture '{r}': module {mod_id} has no texture '{tex}' "
                                              f"(module {m.id}).")
                continue
            raise _fail(yml, "reads", f"unknown input {r!r} in module {m.id}. Possible: a hook, "
                                      f"{', '.join(CORE_READS)}, a module id or <module>.<texture>.")
        if m.hooks:
            _check_reads(m, mods)
        check_lab_imports(m)
    for hook, sig in HOOK_SIGNATURES.items():
        users = [m.id for m in mods if hook in m.hooks]
        if sig.kind == "source" and len(users) > 1:
            raise ModuleError(f"{root}: hook {hook} is a source and allows at most one module, "
                              f"got {', '.join(users)}.")
    in_modules = sum(len(m.textures) for m in mods)
    if CORE_TEXTURES + in_modules > TEXTURE_BUDGET:
        raise ModuleError(
            f"{root}: texture budget exceeded: {CORE_TEXTURES + in_modules} textures ({CORE_TEXTURES} in the core plus "
            f"{in_modules} in modules), {TEXTURE_BUDGET} allowed."
        )
    _check_pack_namespace(mods)
    _check_parity(mods)
    return sorted(mods, key=_sort_key)


# --- Imports of the module files (Plan 5a, task 2) ------------------------------------------------------------------

# Modules from nlglab that module files (modules/<id>/*.py except test_*.py) may import. Value: allowed names
# (None = all public ones). Further ones only if they are a shared library (inventory at the start of Plan 5a, baseline.md).
ALLOWED_LAB_IMPORTS: dict[str, tuple[str, ...] | None] = {
    # the public interface for modules: effect-neutral infrastructure (blurring, tables, color spaces,
    "nlglab.modkit": None,
    # Family packages (Plan 5b, task 5): domain logic that several modules share (one entry per family)
    "nlglab.effects.sabattier": None,
    "nlglab.effects.silver": None,
    "nlglab.effects.plate": None,
    # Light-source operations of the modules for scene_optics (module id -> scene_op); the registry is the only way
    # between modules. It loads all modules on import, so import late
    "nlglab.gen.modules": ("SCENE_OPS",),
    # Base class of the lab plugins (PLUGIN in lab.py) and their parameter description
    "nlglab.plugin_base": ("Plugin", "Param"),
    # Schema of the lab plugin from module.yaml; the rest is generator tooling
    "nlglab.modules_schema": ("plugin_schema",),
    # Masks in mm on the film (gradient, light leak, edges) and noise like in the shader
    "nlglab.masks": None,
    # Sampling the scene at shifted positions (register offset, color fringing), color matrices
    "nlglab.scene_sample": None,
    # Depth map of the scene (read name scene.depth), like scene_depth in film_common.glsl
    "nlglab.scene_depth": None,
    # Spectra: wavelength grid, standard spectral values, light sources
    "nlglab.spectral": None,
    # Context and output of baking from the pack (bake_from_pack)
    "nlglab.module_bake": None,
    # Pack path: light source from the pack and number of density steps, without renderer (until Plan 5b, task 5 late from
    # nlglab.pack_bake; R68)
    "nlglab.pack_basis": ("illuminant_from_cct", "N_D"),
}
# Explicitly forbidden: the renderer and the plugins (modules should know only modkit). Also all names with a
# leading _ from nlglab.* and absolute imports of other module folders (nlg_modules.<other id>).
FORBIDDEN_LAB_IMPORTS: dict[str, str] = {
    "nlglab.preview": "the renderer is not an interface, helpers via nlglab.modkit",
    "nlglab.plugins": "the plugins are not an interface, helpers via nlglab.modkit",
}
MODULE_PACKAGE = "nlg_modules"  # package of the module folders in the lab registry (nlg_modules.<id>.lab)
LAB_PACKAGE_DIR = Path(__file__).resolve().parent  # nlglab/, source of the modules for __all__ (ALLOWED_LAB_IMPORTS)


def _public_names(module: str) -> tuple[str, ...] | None:
    """__all__ of an nlglab module, read from the source via ast (without import); None if it has none."""
    rel = Path(*module.split(".")[1:])
    for path in (LAB_PACKAGE_DIR / rel.with_suffix(".py"), LAB_PACKAGE_DIR / rel / "__init__.py"):
        if path.is_file():
            tree = ast.parse(path.read_text(encoding="utf-8"), filename=str(path))
            for node in tree.body:
                if (isinstance(node, ast.Assign) and any(isinstance(t, ast.Name) and t.id == "__all__"
                                                         for t in node.targets)):
                    return tuple(ast.literal_eval(node.value))
            return None
    return None


def _module_files(spec: ModuleSpec) -> list[Path]:
    """Python files of the module folder without tests (test_*.py) and without __pycache__."""
    return sorted(p for p in spec.path.rglob("*.py")
                  if not p.name.startswith("test_") and "__pycache__" not in p.relative_to(spec.path).parts)


def _import_problem(spec: ModuleSpec, module: str, names: tuple[str, ...]) -> str | None:
    """Reason why `module` (absolute) with the names names (empty for `import module`) is not allowed, otherwise None."""
    top = module.split(".")[0]
    if top in ("numpy", "scipy") or top in sys.stdlib_module_names:
        return None
    if top == MODULE_PACKAGE:
        parts = module.split(".")
        others = [parts[1]] if len(parts) > 1 else list(names)
        if others and all(o == spec.id for o in others):
            tests = [t for t in (*parts[2:], *(names if len(parts) > 1 else ())) if t.startswith("test_")]
            return f"test module {', '.join(tests)}; tests are not helper files" if tests else None
        return (f"module folder {', '.join(o for o in others if o != spec.id) or MODULE_PACKAGE} belongs to another "
                f"module; data of other modules only via reads")
    if top != "nlglab":
        return "only standard library, numpy, scipy, relative imports in the module folder and ALLOWED_LAB_IMPORTS"
    if module == "nlglab" and names:  # from nlglab import masks -> nlglab.masks
        for n in names:
            why = _import_problem(spec, f"nlglab.{n}", ())
            if why:
                return f"nlglab.{n}: {why}"
        return None
    for bad, why in FORBIDDEN_LAB_IMPORTS.items():
        if module == bad or module.startswith(bad + "."):
            return why
    private = [n for n in (*module.split(".")[1:], *names) if n.startswith("_")]
    if private:
        return f"private name {', '.join(private)}; public helpers via nlglab.modkit"
    if module not in ALLOWED_LAB_IMPORTS:
        return f"not in ALLOWED_LAB_IMPORTS ({', '.join(ALLOWED_LAB_IMPORTS)})"
    allowed = ALLOWED_LAB_IMPORTS[module]
    if allowed is not None:
        if not names:
            return f"only via from {module} import {', '.join(allowed)}"
        extra = [n for n in names if n not in allowed]
        if extra:
            return f"{', '.join(extra)} not allowed, only {', '.join(allowed)}"
        return None
    public = _public_names(module)  # None = all public ones; with __all__ only its names
    extra = [n for n in names if public is not None and n not in public]
    if extra:
        return f"{', '.join(extra)} not in __all__ of {module}"
    return None


def check_lab_imports(spec: ModuleSpec) -> None:
    """Checks the imports of all Python files of the module folder except test_*.py via ast, also in function bodies.

    Allowed: standard library, numpy, scipy, relative imports in the own folder (also absolute as
    nlg_modules.<own id>, but no test modules test_*) and ALLOWED_LAB_IMPORTS (for None only names from __all__ of the
    target module, if it has one). A violation is a ModuleError with file, line and import.
    """
    for path in _module_files(spec):
        try:
            tree = ast.parse(path.read_text(encoding="utf-8"), filename=str(path))
        except SyntaxError as e:
            raise ModuleError(f"{path}:{e.lineno}: syntax error (module {spec.id}): {e.msg}") from None
        depth = len(path.parent.relative_to(spec.path).parts)
        for node in ast.walk(tree):
            if isinstance(node, ast.Import):
                checks = [(a.name, (), f"import {a.name}") for a in node.names]
            elif isinstance(node, ast.ImportFrom):
                names = tuple(a.name for a in node.names)
                text = f"from {'.' * node.level}{node.module or ''} import {', '.join(names)}"
                if node.level:
                    if node.level - 1 <= depth:
                        target = (node.module.split(".") if node.module else []) + [a.name for a in node.names]
                        tests = [t for t in target if t.startswith("test_")]
                        if tests:
                            raise ModuleError(f"{path}:{node.lineno}: import '{text}' not allowed (module {spec.id}): "
                                              f"test module {', '.join(tests)}; tests are not helper files.")
                        continue  # relative within the own module folder
                    others = [node.module.split(".")[0]] if node.module else list(names)
                    raise ModuleError(f"{path}:{node.lineno}: import '{text}' not allowed (module {spec.id}): "
                                      f"leaves the module folder ({', '.join(others)}); data of other modules only via "
                                      f"reads.")
                checks = [(node.module, names, text)]
            else:
                continue
            for module, names, text in checks:
                why = _import_problem(spec, module, names)
                if why:
                    raise ModuleError(f"{path}:{node.lineno}: import '{text}' not allowed (module {spec.id}): {why}.")


# --- Pack and recipe keys, lab plugin (Plan 3) ----------------------------------------------------------------------

def qualified(spec: ModuleSpec, name: str) -> str:
    """Name of the control name to the outside (recipe format 3, catalog): <id>.<name>."""
    return f"{spec.id}.{name}"


def pack_key(spec: ModuleSpec, name: str) -> str:
    """Outer key of the control name in the pack: <plugin>.<pack.path>; plugin is pack.plugin (stage: core only)
    or the field plugin of the module."""
    p = spec.params[name]
    plugin = (p.pack.plugin or spec.plugin) if p.pack is not None else None
    if plugin is None:
        raise ModuleError(f"{spec.path / 'module.yaml'}: Field 'params.{name}.pack': control {spec.id}.{name} has "
                          f"no pack key (pack and plugin required).")
    return f"{plugin}.{p.pack.path}"


def device(spec: ModuleSpec, name: str) -> str:
    """Effect on the device like pack_adjust.DEVICE: live:<legacy.name>[:rel], bake or lab."""
    p = spec.params[name]
    if p.art == "baked":
        return "bake"
    if p.art == "lab":
        return "lab"
    if p.legacy is None:
        raise ModuleError(f"{spec.path / 'module.yaml'}: Field 'params.{name}.legacy': live control {spec.id}.{name} "
                          f"without legacy has no name on the device.")
    rel = ":rel" if p.pack is not None and p.pack.relative else ""
    return f"live:{p.legacy.name}{rel}"


_MODULES_CACHE: dict[Path, dict[str, ModuleSpec]] = {}


def _modules_by_id(root: Path | None) -> dict[str, ModuleSpec]:
    root = Path(root) if root is not None else Path(__file__).resolve().parents[2] / "modules"
    if root not in _MODULES_CACHE:
        _MODULES_CACHE[root] = {m.id: m for m in load_modules(root)}
    return _MODULES_CACHE[root]


def module_spec(module_id: str, root: Path | None = None) -> ModuleSpec:
    """Description of a module from root (default modules/ in the repo), loaded once per directory."""
    spec = _modules_by_id(root).get(module_id)
    if spec is None:
        raise ModuleError(f"unknown module {module_id!r}.")
    return spec


def live_settings(root: Path | None = None) -> list[str]:
    """Qualified names of all live controls (<module>.<control>) from root (default modules/ in the repo), as used by
    factory settings (block `settings` of the film YAML, film.json "defaults") and recipes."""
    return [qualified(m, n) for m in _modules_by_id(root).values() for n, p in m.params.items() if p.art == "live"]


def plugin_schema(module_id: str, root: Path | None = None) -> dict:
    """Schema of the lab plugin from the controls with pack (dict[str, Param], YAML order).

    Paths with a dot become Param("object", fields=…), with level and doc (help.de) from objects if the module
    describes the object there. Taken over are default, range, unit, level, help.de (as doc), choices and
    optional. root: module directory (default modules/ in the repo); the modules are loaded once per directory.
    """
    # here, so that gen_modules.py loads nothing from the lab on import; plugin_base instead of plugins.base because the
    # module lab.py files call plugin_schema while the registry loads (plugins/__init__.py loads the registry itself)
    from .plugin_base import Param

    spec = _modules_by_id(root).get(module_id)
    if spec is None:
        raise ModuleError(f"plugin_schema: unknown module {module_id!r}.")
    if spec.stage == "core":  # the core has no lab plugin; its controls point to core plugins with pack.plugin
        raise ModuleError(f"plugin_schema: module {module_id!r} is the core (stage: core) and has no plugin.")
    tree: dict = {}
    for p in spec.params.values():
        if p.pack is None or p.pack.plugin is not None:  # pack.plugin: value of another plugin, not this one
            continue
        *parents, leaf = p.pack.path.split(".")
        node = tree
        for part in parents:
            node = node.setdefault(part, {})
        # Copy: Param is frozen, but the list inside it is not; the cached ParamSpec stays intact this way
        node[leaf] = Param(p.kind, copy.deepcopy(p.default), unit=p.unit, range=p.range, choices=p.choices, level=p.level,
                           doc=p.help.get("de", ""), optional=p.optional)

    def build(node: dict, prefix: str) -> dict:
        out = {}
        for k, v in node.items():
            if isinstance(v, Param):
                out[k] = v
                continue
            obj = spec.objects.get(prefix + k)
            texts = {} if obj is None else {"level": obj.level, "doc": obj.help.get("de", "")}
            out[k] = Param("object", fields=build(v, f"{prefix}{k}."), **texts)
        return out

    return build(tree, "")
