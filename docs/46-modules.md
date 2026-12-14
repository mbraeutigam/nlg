# 46 – Modules of the Render Pipeline

Basis: docs/08 §4 (film preview as one shader pass), docs/12 §6 (parity engine ↔ lab), docs/33 N1 (vignette), spec `docs/superpowers/specs/2026-11-29-modulare-pipeline-design.md` (§5). Status: after Plan 5b (guide "Writing a Module" in §7, standard card of the UI since Plan 4b, recipe format 3 since Plan 4a).

Plan 2a created all hooks, chains and viewfinder fields in the generator. It moved the modules `vignette`, `halation`, `misregister`, `fringe` (hook `scene.light`), `lateral_ca` (hook `scene.layers`) and `scene_optics` (hook `scene.source`, with prepass).

Plan 2b, task 1 brings the creative blocks `graduated` (hook `exposure.model`) and `light_leak` (hook `exposure.sum`). They are the first modules with baked textures.
Task 2 brings the multiple exposure `multi_exposure` (hook `exposure.sum`). It is the first module with an externally supplied texture (`source: external`) and with inputs through `set_module_inputs`.
Task 3 brings the Sabattier effect as two modules: `sabattier_film` (hook `negative.develop`) and `sabattier_paper` (hook `print.paper`). It also brings the adjacency effects `adjacency` (hook `negative.density`).
All three use the per-strip prepass `TileBlurPrepass` (since Plan 5b, task 4, before that `Adjacency`). Their order follows from `reads`.
Task 4 brings the color crossover `crossover` and the grain `grain` (both hook `negative.density`). With that, the core helper `negative_core` is gone. The order crossover → adjacency effects → grain follows from `order` alone (100, 200, 300).
Task 5 brings the dodging `dodge` (hook `print.ev`, baked texture from `print_ev`). It also brings the highlights `highlights`, the split toning `split_tone` and matte `matte` (hook `print.color`, order 100, 200, 300).
Task 6 brings the aging as three modules in the hook `aging.color`: fading and yellowing `aging`, paper texture `paper_texture` and dust with scratches `dust` (order 100, 200, 300). The core function `aged` is gone. `hash12` and `vnoise` remain as free helper functions in the core.
Task 7 completes Plan 2. The viewfinder fetches its values through `preview::viewfinder_settings`. The final-state tests pin the core down. The documentation is at the state after Plan 2.

Plan 3 moves baking into the modules (§8.1). Baked values and lab values are in the `module.yaml` (`art: baked` or `lab`, with `pack.path`). All creative blocks are selectable modules (`selectable`, §8.2). The four pure baking modules `toning`, `glow`, `diffusion` and `veil` are new (26 modules in total). Plan 3 removes the old baking paths in `Pack::bake`, `pack_creative` and in the manifest. `creative.json` names the module for each block (field `module`). `schema.json` has format 2 (§8.2).

Plan 4a introduces the names `<module>.<control>` at the file boundary (recipe, own and shared preset, XMP, `film.json` "defaults", lab YAML, docs/09 §2). The control table, the struct fields, the Kotlin table and the inputs of the modules come from the `module.yaml` files (§4, §7.3). `legacy.index` and the facades `set_multi_balance`/`set_multi_transform` are gone (§8). The UI and the shaders remain unchanged.

Plan 4b also generates the UI for every module. Title, labels and help texts are in the `module.yaml`. A module with `ui: standard` gets its card from the catalog (§3.4). Selectable modules can be switched on without a variant (§8.2). A new module is not selectable and has live controls, but no texture and no prepass. It needs only its folder and a generator run (§7). The shaders did not change in Plan 4b.

Plan 5b moves the prepasses into the module folders (§5.1). It splits the helpers of `modkit` by effect (§6). It turns the lists into a general schema (§3.1). It brings the own card in the folder `ui/` (§3.4). It writes the guide "Writing a Module" (§7). §8.3 lists what remains open, with the reason for each item.

## 1. Idea

A module is a folder `modules/<id>/`. It serves engine, lab and app at the same time. Only the `module.yaml` defines controls, hooks, textures and viewfinder behavior. A Python generator (`lab/tools/gen_modules.py`) reads all modules and checks them. It generates the code that is hooked into the film shader (`film.frag`). The shader remains a single pass.

- The generated files are checked in. The build does not need Python.
- A test and `gen_modules.py --check` fail if someone changes the `module.yaml` and forgets the generator (§4).
- Plan 1 built the framework and moved two modules. The core controls are in the module `core` (until Plan 4a `_legacy`, §8).

## 2. Stages and hooks

The fixed chain of the film preview has six stages (`STAGES` in `lab/nlglab/modules_schema.py`): `core`, `scene`, `exposure`, `negative`, `print`, `aging`. `core` is the fixed core without hooks (only the module `core`). There are 13 hooks. `HOOKS` lists them in call order. `HOOK_SIGNATURES` gives the kind, type, parameters and place in the core for each hook. Both are in `modules_schema.py`. Generator and lab use the same table. An `assert` checks at import that both contain the same hooks:

| Hook | Kind | Module function (GLSL) | Place in the core |
|---|---|---|---|
| `scene.source` | source | `vec3 <id>_scene_source(vec2 p, vec2 px)`. Without a module `scene_xyz(p)` | `lens_light`: scene light |
| `scene.light` | chain | `vec3 <id>_scene_light(vec3 xyz, vec2 p, vec2 px)` | `lens_light`: light after the lens |
| `scene.layers` | chain | `LensLight <id>_scene_layers(LensLight L, vec2 p, vec2 px, int layers)` | `lens_light`: layer light (lateral chromatic aberration) |
| `exposure.light` | chain | `vec3 <id>_exposure_light(vec3 xyz, vec2 p, vec2 px)` | `exposure_layers`, `neutral_color`: light before `expose()` |
| `exposure.model` | chain | `vec3 <id>_exposure_model(vec3 ln_h, vec3 lut, vec2 px)`. `lut` = coordinate in the A-LUT | `expose_t`: ln H from the A-LUT |
| `exposure.sum` | chain | `vec3 <id>_exposure_sum(vec3 log_h, vec2 px)` | end of `exposure_layers` |
| `exposure.logh` | chain | `vec3 <id>_exposure_logh(vec3 log_h, vec2 px)` | `chain_logh` |
| `negative.develop` | chain | `vec3 <id>_negative_develop(vec3 dens, vec3 log_h, vec2 px)` | `chain_negative_develop` |
| `negative.density` | chain | `vec3 <id>_negative_density(vec3 dens, vec3 log_h, vec2 px)` | `chain_negative`: after `negative.develop` (color crossover, adjacency effects, grain) |
| `print.ev` | chain | `float <id>_print_ev(float ev, vec2 px)`. Start 0 | `film_out` |
| `print.paper` | chain | `float <id>_print_paper(float d, vec2 px)` | `film_out`, black-and-white paper branch |
| `print.color` | chain | `vec3 <id>_print_color(vec3 c, vec2 px)` | `film_out`: output (linear) |
| `aging.color` | chain | `vec3 <id>_aging_color(vec3 c, vec2 px)` | `chain_film`: after `film_out` (fading, paper, dust) |

**Rule for `scene.light` and `scene.layers` modules that move the scene** (zoom, blur, remap, shift): keep the earlier light with `keep_light(xyz, g, s)` from `film_common.glsl` (lab: `nlglab.scene_sample.keep_light`), with `g` = moved scene and `s` = scene at the image point, never with `xyz + g − s`. The plain difference goes below zero next to a bright lamp whose earlier light is softer (bloom of `scene_optics`, light already smeared by `zoom_burst`) and is clipped to black: a dark or coloured hairline outline around the lamp. `keep_light` gives the same value where the earlier change brightens and never falls below `g · clamp(xyz / s, 0, 1)` (test `lab/tests/test_keep_light.py`).

Assignment of the hooks (unchanged since Plan 2b). The `order` is in parentheses after the module. Source: `modules/*/module.yaml`:

| Hook | Modules |
|---|---|
| `scene.source` | `scene_optics` (100) |
| `scene.light` | `misregister` (100), `fringe` (200) |
| `scene.layers` | `lateral_ca` (100) |
| `exposure.light` | `vignette` (100) |
| `exposure.model` | `graduated` (100) |
| `exposure.sum` | `multi_exposure` (100), `light_leak` (200) |
| `exposure.logh` | `halation` (100) |
| `negative.develop` | `sabattier_film` (100) |
| `negative.density` | `crossover` (100), `adjacency` (200), `grain` (300) |
| `print.ev` | `dodge` (100) |
| `print.paper` | `sabattier_paper` (100) |
| `print.color` | `highlights` (100), `split_tone` (200), `matte` (300) |
| `aging.color` | `aging` (100), `paper_texture` (200), `dust` (300) |

In addition there is the module `core` (stage `core`, no hooks). Since Plan 3, there are also four pure baking modules without a hook: `toning`, `glow`, `diffusion` and `veil` (§8.1). That makes 26 modules with an engine part and 11 lab-only modules (§3.5). The generator counts 37 in total.

State of Plan 2a, task 4: The core calls the dispatchers at the places in the table.

- `lens_light` calls `scene.*`. Since task 7, the module `scene_optics` in the hook `scene.source` supplies light sources and bloom.
- `expose_t` calls `exposure.model`. Since Plan 2b, task 1, the graduated filter (module `graduated`) uses this hook.
- `exposure_layers` calls `exposure.light` and at the end `exposure.sum` (multiple exposure, module `multi_exposure`, then light leak, module `light_leak`).
- `neutral_color` calls `exposure.light`. `film_out` calls `print.*`.
- The remaining hooks call the chains. Since Plan 2b, task 4, this includes `negative.density` (`chain_negative`).
- `film.frag` and the prepass shaders (`halation_src`, `adjacency_src`, `sabattier_film_src`, `sabattier_paper_src`) call only chains, no dispatcher. Since Plan 5b, they are in the module folders.
- `multi_exposure_src` and `scene_optics_src` use only the core (`expose_t` with `exposure.model`, `scene_xyz`). `multi_exposure_src` also reads the time of the further exposures from the uniform of its module (`mod_multi_exposure[0].z`).
- The viewfinder approximation of the lateral chromatic aberration in `exposure_layers` depends on `NLG_VIEWFINDER`.
- Since task 6, `lens_light` sets only `L.ca_w = 0` and every layer to `L.xyz`. The module `lateral_ca` fills layer light and weight in the hook `scene.layers`.
- With `paper_density_only`, `film_out` returns the paper density D before `print.paper` (thus before the paper Sabattier effect). `sabattier_paper_src` computes p · D from it (`sabattier_paper_first`). For the film, `sabattier_film_src` computes `sabattier_film_first(develop(…))`.
- Plan 5b, task 4 resolved the former coupling between core and modules. The shader `mackie_src.frag` lived in `engine/shaders/`. It chose between the two kinds through `f.mod_sabattier_paper[0].x`. Plan 5b splits it into two source shaders, each with its own branch. They live in the folders `modules/sabattier_film/prepass/` and `modules/sabattier_paper/prepass/`. The choice is dropped because the two modules exclude each other (group `sabattier`) and never run together. Each shader calls only the functions of its own module.
- In the core, `film_out(…, paper_density_only)` remains as a chain. It returns the paper density before `print.paper` and knows no module. For this reason it is core.

- `p` is the position in the scene image in uv. `px` is the pixel center of the point that the shader currently computes in the output image. Position-dependent modules (vignette) compute with `p`. `px` serves pixel-bound patterns, masks and the sampling of prepass textures (halation). The two are not related the same way everywhere. `halation_src` samples the scene at `q` (`p = q`), and `px` there is the sampling point in the full output image (comment in `engine/src/film/module.h`).
- **What a hook sees:** It gets only the arguments from the table. `p` exists only in the hooks `scene.*` and `exposure.light`. From `exposure.model` on, `px`, the value and, depending on the hook, `lut` (`exposure.model`) or `log_h` (`negative.*`) remain. The light after all `scene.*` hooks (`L.xyz`, read name `scene.lens_light`) is an argument only in `scene.layers`. A later hook may need such a value at the same image point. In this case, the module passes it on through its own variable (§7.4, lab: §7.7). In the lab, `u["scene"]` (the unshifted scene before the hooks) exists only in `scene.*` (§6).
- **Kind `chain`:** The dispatcher `<type> hook_<stage>_<name>(<type> v, …)` calls the modules of the hook in the order of their `order` (smaller first). It skips a switched-off module: `if (f.mod_<id>[0].x > 0.5) v = <id>_<hook>(v, …);`. A module that is off costs only this branch.
- **Kind `source`:** A hook has at most one module (otherwise `load_modules` aborts). Dispatcher: `if (f.mod_<id>[0].x > 0.5) return <id>_scene_source(p, px); return scene_xyz(p);`.
- **Viewfinder approximation in the shader:** If `stage.glsl` additionally defines `<id>_<hook>_viewfinder` with the same signature, the dispatcher calls `NLG_VIEWFINDER ? <id>_<hook>_viewfinder(…) : <id>_<hook>(…)`. `NLG_VIEWFINDER` is `(f.expo.z > 0.5)`, i.e. the camera image as input (equal to `ModuleFrame::camera_input`).
- In the name of the function, an underscore replaces the dot of the hook name (`exposure.light` → `<id>_exposure_light`).

**Position in the shader:** `film_common.glsl` includes `gen/module_decls.glsl` after the helper functions (after `quarter_coord`). It includes `gen/module_hooks.glsl` at the end of the file after all core functions. The declarations contain the module textures, `NLG_VIEWFINDER` and prototypes of all dispatchers and chains. In this way the core can call them before they are defined. The module code is at the end. In this way modules of the stages `negative`, `print` and `aging` can use core functions such as `develop`, `film_out`, `quarter_coord` and `hash12`. Therefore `struct LensLight` comes before the textures.

**Chains** (fixed template `_CHAINS` in `lab/tools/gen_modules.py`, generated into `module_hooks.glsl`). They call core functions with fixed names and the dispatchers in call order:

| Chain | Content |
|---|---|
| `LensLight chain_scene(vec2 p, vec2 px, int layers)` | `lens_light` (hooks `scene.*`) |
| `vec3 chain_exposure(LensLight L, vec2 p, vec2 px, int layers)` | `exposure_layers` (up to `exposure.sum`) |
| `vec3 chain_logh(LensLight L, vec2 p, vec2 px)` | `hook_exposure_logh(chain_exposure(L, p, px, 3), px)` |
| `vec3 chain_negative_develop(vec3 log_h, vec2 px)` | `hook_negative_develop(develop(log_h), log_h, px)` |
| `vec3 chain_negative(vec3 log_h, vec2 px)` | `hook_negative_density(chain_negative_develop(log_h, px), log_h, px)` |
| `vec3 chain_film(LensLight L, vec2 p, vec2 px, bool paper_density_only)` | `film_out` (hooks `print.*`), then `hook_aging_color`. With `paper_density_only`, only `film_out` |

Whoever inserts a stage changes only the template. The core helper `negative_core` has not existed since Plan 2b, task 4. Color crossover (`crossover`, order 100), adjacency effects (`adjacency`, 200) and grain (`grain`, 300) all belong to the hook `negative.density`. The core function `film_color` no longer exists. `chain_film` takes its place.

## 3. Structure of a module folder

```
modules/<id>/
  module.yaml     description (required)
  stage.glsl      GLSL function per hook (required for modules with hooks; pure baking modules have none)
  engine.cpp      pack_<id> (required for uniforms), make_prepass_<id> (required for a prepass),
                  bake_from_pack_<id> (required for bake.engine: true), bake_<id>_<name> (for source: baked)
  lab.py          Python reference, one function per hook (required for modules with hooks),
                  bake_from_pack(ctx, values, out) (required for bake), plugin class with
                  schema = plugin_schema("<id>") and PLUGIN = <class> (required for plugin)
  test_<id>.py    lab test
  README.md       what the module does, source of the method (section "## Source and License")
```

Required files: Every module except `core` has `lab.py`, `test_<id>.py` and `README.md` with the heading "## Source and License". `load_modules` checks this while loading. A violation is a `ModuleError` with module and file. The section names the source of the method (paper, book or general expertise, with author and year as far as known). It also names the sentence "Method implemented independently, no code or text taken over" and the license of the code. Without a source it says "Own implementation based on general expertise".

The example folders are `modules/vignette` and `modules/halation`. `modules/README.md` summarizes this briefly. The folder name is the `id`.

### 3.1 Fields of `module.yaml`

Unknown keys are an error (typos should not be ignored silently). The check is in `lab/nlglab/modules_schema.py`.

Top level (`TOP_KEYS`):

| Field | Type | Meaning |
|---|---|---|
| `id` | text | Required. Must equal the folder name. For modules with hooks, uniforms or a prepass, it must be valid as an identifier in C++, GLSL and Kotlin (`[a-z][a-z0-9_]*`, no keyword, no `__`). It appears in `mod_<id>` and `pack_<id>`. It is part of the package `app.nlg.modules.<id>` of an own card. |
| `version` | integer | Required. Version of the description. |
| `stage` | text | Required. One of `core`, `scene`, `exposure`, `negative`, `print`, `aging`. |
| `hooks` | mapping hook → `order` | Which hooks the module serves (§2), with an integer `order`. At least one hook must belong to the `stage`. Others may be in other stages (e.g. film part and paper part). The `order` is unique within the same hook. Default: empty. |
| `params` | mapping name → control | The controls of the module (table below). Default: empty. |
| `viewfinder` | text | `same`, `approx` or `off`. Default `same`. `approx` requires a viewfinder approximation in the shader (`<id>_<hook>_viewfinder` in `stage.glsl`, §2) or a prepass (approximation in `Prepass::set_viewfinder`, like the halation). A function `<id>_<hook>_viewfinder` without `approx` is an error. `off` requires `viewfinder_set`. The viewfinder keeps calling `Prepass::set_viewfinder(true)` for all prepasses, regardless of the entry. |
| `without_hq` | mapping control → number | Values in the viewfinder without HQ preview (plus `Prepass::set_hq(false)`). Only live controls with `kind: number` are allowed, with or without `legacy`. The field is as in `set_module_param`. A control without `legacy` is called `<id>_<control>`. This generates `apply_module_without_hq`, which calls `preview::without_hq`, and `module_viewfinder_values` for tests. Halation: `{strength: 0}`. |
| `viewfinder_set` | mapping control → number | Values in the viewfinder always (`apply_module_viewfinder`, called by `preview::viewfinder_settings`). As with `without_hq`, with or without `legacy`. Required for `viewfinder: off`. |
| `textures` | list | Module textures in the film shader (table below). Default: empty. |
| `prepass` | text | Name of the C++ class of the prepass (e.g. `Halation`), derived from `Prepass`, or a class from `SHARED_PREPASS_CLASSES` (today `TileBlurPrepass`). The class and its shaders are in the folder `modules/<id>/prepass/` (§5). For halation these are `halation.h`/`halation.cpp`, `halation_src.frag` and `halation_blur.frag`. The factory `make_prepass_<id>` is in `modules/<id>/engine.cpp`. The framework creates the class through the generated registry (§5). Requires `scope`. |
| `scope` | text | `global` or `tile` (Plan 5b, task 2): scope of the prepass. `global` computes once for the whole image. `tile` computes per strip with margin (`PrepassScope`, §5). Required for `prepass`, forbidden without `prepass`. The generator writes the scope per entry into the registry (`prepass_scope(i)`). The `module.yaml` is the source of truth. `scope()` of the class must be equal (test `prepass_registry_has_all`). A global prepass must not read a texture of a per-strip prepass (`reads`, §3.2). |
| `reads` | list | What the module reads (§3.2, reads check): a hook, a read name of the core (`CORE_READS`), the id of another module (its uniforms `f.mod_<id>`) or a module texture `<module>.<texture>`. The read name `scene.depth` gives the depth of the scene (§5.3). A hook must not be later in the sequence than the earliest hook of the module. Modules with a prepass are exempt because the prepass computes its own chain. If a prepass names the texture of another prepass, the other one runs first (§5). Default: empty. |
| `depth_when` | text | Name of a control of the module. Required exactly when `reads` contains `scene.depth`, otherwise forbidden. It must name a live number control of the module. The module needs the depth map while this control is not 0. The generator writes it as `ModuleInfo.depthWhen` (`"<module>.<control>"`) to `ModuleCatalog.kt` (§5.3). |
| `selectable` | bool | Creative block that is switched on in the recipe (spec §5.1). Default `false`. Requires `plugin`, `creative_role`, `bake` and `variants`. A selectable module acts through its baked values. |
| `variants` | list of IDs | Required for `selectable`, otherwise forbidden (the list may be empty). The IDs of the blocks of this module from `creative.json` (block `modules`), form `[a-z0-9][a-z0-9-]*`, unique across all modules and never the ID of a module. This way the catalog knows the mapping variant → module when translating recipes, without loading the pack. The lab test `test_variants_match_creative_presets` keeps the list congruent with `creative.json`. |
| `plugin` | text | Short name of the block (e.g. `dodge-burn`, form `[a-z][a-z0-9]*(-[a-z0-9]+)*`), unique across all modules. Required for `selectable` and when a control has `pack` (except in the module `core`, where `pack.plugin` applies). The names of the core plugins (`CORE_PLUGINS`: `film-exposure`, `reciprocity`, `develop`, `dyes`, `scan`, `print`, `paper-color`, `paper-bw`, `reflection`, `projection`, `neutral-view`) are forbidden. The lab requires `PLUGIN =` in `lab.py`. |
| `creative_role` | text | Role of the block: `filter`, `lens`, `lab`, `capture` or `darkroom`. Required for `selectable`, otherwise forbidden. |
| `exclusive` | text | Group of mutually exclusive blocks (identifier `[a-z][a-z0-9_]*`). Allowed only for `selectable` and with `bake`, because the group acts during baking. Allowed only at the bake sites `film` and `output`. At `exposure`, every entry counts and there is no exclusion group (§8.1). |
| `inputs` | list | Named inputs of the module that a caller sets and that are not controls (weighting and position of the multiple exposure). The engine itself sets the count (`set_by: engine`). Per entry: `name` (`[a-z][a-z0-9_]*`, unique per module), `size` (integer ≥ 1, default 1), `default` (number, `nan` or list of length `size`, default 0) and `set_by` (`caller`, default, or `engine`). The name must not be `size` or `*_size`. These names collide with `<MODULE>_<INPUT>_SIZE` in `ModuleInputs.kt`. Only the engine sets an input with `set_by: engine`. `ModuleInputStore::set` rejects it, and so do the viewfinder, development space, C API and JNI. `ModuleInputs.kt` has no constant for it. Examples: `multi_exposure.count`, `multi_exposure.image_px`, `adjacency.amount`. At most 16 values per module in total (`kModuleInputCount`). Not allowed in the module `core`. `FilmPass::create` sets defaults. The caller sets values by module and name (§5). An input `orientation` (size 1, default 1) needs no further code: the development (`set_scene_orientation` in `develop.cpp`) and the viewfinder (`ModuleInputs.ORIENTATION_MODULES`) give the EXIF orientation of the photo (1, 3, 6, 8) to every module that declares it. The input `dim_ev` (`set_by: engine`; `collodion` and `sequence`) is the light that a plate with one emulsion is missing, in EV, for the control `auto_exposure`. The engine measures it on the whole scene (`engine/src/develop/plate_light.h`) and sets it in the preview image, in the region, in the development and, smoothed, in the viewfinder. |
| `bake` | mapping | Bake site of the module (table below). A module with `bake` or `prepass` needs no `stage.glsl` if it has no hooks. A pure baking module (without hooks and without a prepass) has `uniforms: 0`, no textures and no controls with `legacy`. |
| `uniforms` | integer ≥ 0 | Number of `vec4` of the module in the uniform block. Modules with hooks need at least 1. `[0].x` is the on switch of the dispatcher (on at > 0.5). Own values belong in `[0].y` … or `[1]` …. `uniforms` must cover them. Default 0. |
| `ui` | text | UI of the module (§3.4): `standard` (card from the catalog), `own` (hand-written card) or `none` (only `core`, the core has no card). Default `standard`, in the module `core` `none`. All modules with an engine part except `core` use `own`. |
| `title` | mapping language → text | Title of the card, `de` and `en`. Required for `ui: standard`. |
| `objects` | mapping path prefix → text | Subheading for controls whose `pack.path` contains a dot (e.g. `attenuation.green` behind `attenuation`). Per entry `level` (`basic` or `expert`, default `basic`), `label` and `help` (de, en). The path prefix must appear before a dot in at least one `pack.path` of the module. `plugin_schema` gives the object `level` and `doc` from it, the catalog the heading (`ParamInfo.group`). With `ui: standard`, every object whose controls the card shows needs a `label`. |

Only the stage `core` (module `core`) may have a module without hooks, without a prepass and without `bake`. A module with hooks needs a `stage.glsl`. A module with a pure prepass does not need one.

Fields of a control in `params` (`PARAM_KEYS`):

| Field | Type | Meaning |
|---|---|---|
| `kind` | text | Required: `number`, `enum`, `bool`, `vec3`, `color`, `list`. `list` is allowed only with `art: baked` and `ui: own`, and only in a selectable module. In a non-selectable module, the generator rejects the list, because engine, lab and app emit the schema only for selectable modules. The default value is then a list (e.g. brush strokes), and `items` is required. |
| `items` | mapping | Only and required for `kind: list`: the schema of the list elements. `max` (integer, highest element count), `noun` and `noun_plural` (word for one element and for several, without whitespace, `"`, `\` and `$`, for the messages) and `fields` (mapping field name → field, field names in camelCase). A field has a kind: `number` (with `range` and `unit`), `enum` (with `choices`) or `points` (point list with `min` and `max` points as well as `range` for each coordinate and `unit`). Required is only what does not carry `optional: true`. A missing optional field takes the default of the module. Limits are multiples of 0.001 below 1e9, so that the messages in C++, Python and Kotlin read the same. Example: `dodge.strokes`, where only `points` is required and `radiusMm`, `edgeMm`, `ev` and `exposure` are optional. The generator writes the schema as `list_schema_table` into the registry (C++), `LIST_SCHEMAS` into the lab and `ModuleCatalog.LIST_SCHEMAS` into Kotlin. A general checker replaces the three earlier hand-written checkers. |
| `art` | text | `live` (uniform, changes without rebaking), `baked` (triggers rebaking), `lab` (only in the exact lab pipeline). Default `live`. |
| `default` | depends on `kind` | Required. Number for `number`, a name from `choices` for `enum`, `true`/`false` for `bool`, list of 3 numbers for `vec3` and `color`. On the standard card (§3.4), `default: null` is forbidden for a shown number: The default is the starting value of the slider. |
| `range` | `[min, max]` | Only `number`. `min` ≤ `default` ≤ `max`. Required for every live number (`art: live`, checked in `lab/nlglab/modules_schema.py`). The range is that of the slider on the standard card (§3.4). The generator writes it as `kMin_<id>_<control>` and `kMax_<id>_<control>` into `module_ids.h`, and the `engine.cpp` of the module clamps the value with them. |
| `unit` | text | Unit for display (e.g. `EV`). |
| `level` | text | `basic` or `expert` (default `basic`). The standard card shows `expert` controls only after the "Experte" (expert) switch (§3.4). |
| `label`, `help` | mapping language → text | Label and help text, `de` and `en`. Effective since Plan 4b. With `ui: standard`, `label` is required for every shown control, `help` optional (then in both languages). The generator turns them into `module_strings.xml` (§4). |
| `choice_labels` | mapping choice → language → text | Only `kind: enum`: label of each choice from `choices` (de, en). Required for every choice if the standard card shows the control. |
| `choices` | list of names | Required for `enum`. |
| `legacy` | mapping | Names of the fields in the structs and in Kotlin for a live control (below). Only with `art: live`. A live control without `legacy` still gets a place in the control table (§4, §7.3). |
| `pack` | mapping | Location of the value in the pack (`PACK_KEYS`): `path` (path of camelCase parts with dots, each part `[a-z][A-Za-z0-9]*`, unique per module. A leaf must not have a subpath) and `relative` (bool, default `false`. `true` only with `art: live` with `legacy`. The live control is then a factor on the preset value). `plugin` (short name of a core plugin from `CORE_PLUGINS`, allowed only in the module `core` and required there. The location in the pack is `<pack.plugin>.<pack.path>`, e.g. `reciprocity.amount` for `core.reciprocity_amount`). Required for `art: baked` and `lab`. Otherwise it presupposes a `plugin` of the module. Not allowed for `kind: vec3`/`color`. The lab plugin does not know these kinds. There, three numbers are an object (three controls with `strength.red`, `strength.green`, `strength.blue`). |
| `optional` | bool | The value may be missing. `default: null` is allowed only with `optional: true`. Allowed only for `art: baked` and `lab`, because a live control always needs a number for the uniforms. Default `false`. |

Fields of `bake` (`BAKE_KEYS`). Every module with `bake` needs `def bake_from_pack(` in `lab.py`, regardless of `engine`:

| Field | Meaning |
|---|---|
| `site` | Bake site: `exposure`, `film` or `output` (`BAKE_SITES`). |
| `out` | Mapping name → size (identifier `[a-z][a-z0-9_]*`, size ≥ 1) of the baked values. This generates `kBaked_<id>_<name>` and `kBakedSize_<id>` in `module_ids.h`. Default: empty. |
| `writes` | List of the tables the module writes. Tables of the core (`CORE_TABLES`) are forbidden. Only one module writes an own table. Modules share `paper_view` (core) and `scene_ops` (presupposes the module `scene_optics`). Default: empty. |
| `engine` | bool, default `false`. `true` requires `bake_from_pack_<id>` in `modules/<id>/engine.cpp`, otherwise `module_bake_table` contains a `nullptr`. Required for every module with `bake` that is not `selectable`, at every bake site (§3.3). |

Fields of `legacy` (`LEGACY_KEYS`): `name` (name of the Kotlin property in `Viewfinder.FilmSettings`, e.g. `vignetteEv`), `c_field` (field in `nlg_film_settings`), `p_field` (field in `preview::FilmSettings`), `inverted` (bool, default `false`: the C struct holds 1 − value). An `index` no longer exists. An `index` entry is an error ("unknown key"). The place in the table follows from the module order (§4). Controls with `legacy` must have `kind: number`. `name` and `c_field` are unique across all modules. A `p_field` must not be named like a fixed field of `preview::FilmSettings` that is not a control (`RESERVED_P_FIELDS` in `gen_modules.py`: `camera_input`, `encode_srgb`, `frame`, `um_per_px`, `frame_w`, `frame_h`).

Fields of a module texture in `textures` (`TEXTURE_KEYS`):

| Field | Meaning |
|---|---|
| `name` | Identifier (`[a-z][a-z0-9_]*`). In the shader the texture is available as `<id>_<name>`. |
| `source` | `prepass` (from the prepass of the module, at most one per module, `prepass` must be set), `baked` (computed from the tables when the film is loaded in `create()`. Requires `bake_<id>_<name>` in `modules/<id>/engine.cpp`) or `external` (supplied by a caller outside `FilmExtras` through `FilmPass::set_module_texture`. Needs no prepass). |
| `dim` | `2d` (default) or `3d`. 3D textures appear in the shader as `sampler3D`. |
| `format` | `r16f`, `rg16f` or `rgba16f` (default `rgba16f`). It is the format of the placeholder until the first output of the prepass. It is also the format of baked textures and of the view that a prepass or a caller binds. |

### 3.2 Further checks during loading

`load_modules` additionally checks across all modules and aborts with an English message that names file and field (`ModuleError`):

- unknown hook, `stage` or key
- `id` not equal to the folder name
- **Namespace of the pack keys (Plan 5b, task 6):** A pack key `<plugin>.<path>` of a module must not equal a pack key of another module. It must not equal a recipe name `<module>.<control>` of another module either. This applies also to `lab_only` modules. Otherwise loading aborts with "pack key … equals the … of module …" (`_check_pack_namespace`). Today there is no collision (`aging.years` of the lab module `film_aging` next to the shader module `aging`). A rename would change pack and signature and would be a format change
- duplicate `order` in the same hook
- duplicate `legacy` values (`c_field`, `name`)
- `exclusive` on a module with the bake site `exposure`
- `pack.plugin` outside `core` or without an entry in `CORE_PLUGINS`
- `variants` without `selectable`, duplicate variant IDs or ones equal to a module ID
- missing `stage.glsl` for hooks
- **Prepass (Plan 5b, task 2):** `scope` with `prepass`, never without. The rules for the folder `prepass/` are in §5. A global prepass that names in `reads` the texture of a per-strip prepass aborts with "prepass <id> (global) reads <module>.<texture> of a per-strip prepass"
- default value outside `range`
- more textures than the budget allows (§8)
- a hook without an entry in `HOOK_SIGNATURES`
- more than one module on a hook of kind `source`
- `without_hq`/`viewfinder_set`: unknown control, control not `art: live` or not `number`, value outside `range`
- `viewfinder: off` without `viewfinder_set`
- `approx` without viewfinder approximation and without a prepass
- **UI (`ui`):** `ui` is `own`, `standard` or `none`. `none` is allowed only in the module `core` and required there. `kind: list` needs `items` (§3.1), `art: baked` and `ui: own`. Without `items`, loading aborts with "list parameters need `items`". With `ui: standard`, these rules apply:
  - `title` in `de` and `en`
  - `label` for every shown control
  - `help` either not at all or in both languages
  - for `enum`, texts for every choice (`choice_labels`)
  - `range` and a default (not `null`) for every shown number
  - an `objects` entry with `label` for every path prefix of a shown control
  - a selectable module has no live controls (R51, §3.4)
  - `ui: standard` together with a non-empty `variants` aborts, because the standard card shows no variant selection. A selectable module with variants needs `ui: own`, otherwise `variants: []` (§3.4).
- **Namespace of the shaders:** Functions, constants and `#define`s at the top level of `stage.glsl` begin with `<id>_` or `<ID>_`, because all modules form one translation unit
- **reads check** (spec §5.6) on `stage.glsl` without comments: Every name in `reads` must exist (unknown module texture: error). If `stage.glsl` uses a pattern from `CORE_READS`, the read name must be in `reads`. Every access `f.<name>` must be covered by such a pattern, except `f.mod_<own id>`. `f.mod_<other id>` requires `reads: [<other id>]`. The other module must run earlier (earlier hook, smaller `order` in the same hook). Otherwise it is reading from the future. Modules without a hook are exempt. Limits of the check "not from the future": It compares only the earliest hook of each of the two modules (with its `order`). If a module has several hooks, it can still read in a later hook values of a module that runs only after it there. The check does not notice this. It does not test the order of `reads: [<module>.<texture>]` at all. It tests only that the texture exists. The order of the prepasses follows from it topologically (§4). Helper functions of the core are free (`tc`, `curve`, `LN10`, `LOG10_2`, `lens_aspect`, `hash12`, `vnoise`, `srgb_to_linear`, `linear_to_srgb`, `SRGB_TO_XYZ_L`, `XYZ_TO_SRGB_L`, `global_px`), as is `NLG_VIEWFINDER`.

| Read name (`CORE_READS`) | Pattern in `stage.glsl` |
|---|---|
| `scene.xyz` | `scene_xyz(`, `scene_tex` |
| `scene.lens_light` | `L.xyz` (in the hook `scene.layers`) |
| `frame.geo` | `f.geo`, `quarter_coord(` |
| `frame.tile` | `f.tile` |
| `exposure.reference` | `f.expo` |
| `exposure.lut` | `a_lut`, `a_reach` |
| `exposure.reciprocity` | `recip_tab` |
| `negative.curves` | `d_curves`, `f.fog`, `f.d_lo`, `f.d_hi`, `f.shift`, `f.gain`, `f.dfog` |
| `print.tables` | `b_lut`, `c_lut`, `print_curves` |
| `print.paper_params` | `f.paper`, `f.paper2`, `paper_view` |
| `output.kind` | `f.out_kind` |
| `scene.depth` | `scene_depth(`, `depth_map` |

Every core texture counts with its macro name and with the texture `<name>_t`, except `scene_tex` (without macro). A test in `lab/tests/test_gen_modules.py` checks that the table covers every binding from `film_common.glsl`.

**No read name is a hook:** The names in `CORE_READS` differ from all hooks (§2), so that `reads` is unambiguous. That is why the data of the core are called `scene.lens_light` (instead of `scene.light`, the hook) and `print.paper_params` (instead of `print.paper`, the hook). A `module.yaml` with the old name aborts with a pointer to the new one (`RENAMED_CORE_READS`). The test `test_core_reads_not_hook_names` checks the table.

The order of the modules follows from hook and `order`. Modules without a hook (only prepass or pure baking modules) come last.

### 3.3 Parameter kinds and baking

The kind of a control (`art`, §3.1) decides where its value acts:

- **`live`:** Uniform in the film shader. The value changes without rebaking, the engine sets it via `legacy` or `set_module_param`.
- **`baked`:** The value enters the baking from the pack. A change triggers rebaking. `pack.path` names the location in the pack (for blocks: `moduleValues`).
- **`lab`:** The value acts only in the exact lab pipeline, also with `pack.path`.

Baking runs at three bake sites (`BakeSite`: `exposure`, `film`, `output`). The module gets a `BakeContext` and writes through `ModuleBakeOut`. Non-selectable modules with `bake` (halation, adjacency effects and grain at the site `film`) need `engine: true`. The rule applies at all bake sites. The generator rejects every module with `bake` that is neither `selectable` nor `engine: true`, because otherwise its result would stay empty without an engine function. `bake_modules` calls such modules at their site on every bake. In the engine it passes values `null`, in the lab an empty dict (`{}`). `selected` then means "data present" (for halation, adjacency effects and grain: the section is in `film.json`). The baked results of a module are in `PreviewTables::modules[kModule_<id>]` (`selected`, `values[kBaked_<id>_<name>]`) and in the manifest block `"modules"`. The sequence is in §8.1. The limits `kMaxModuleLevels = 8` and `kMaxModuleRadiusUm = 10000` for levels and radii are in `engine/src/film/module_bake.h`, no longer in `pack.cpp`.

### 3.4 UI (Plan 4b)

A `module.yaml` also describes the UI of the module. The generator turns it into the catalog (`ModuleInfo.ui`, `title`, `ParamInfo.group`) and the texts as resources (`module_strings.xml` in `values/` and `values-de/`, `ModuleStrings.kt` maps them to `R.string`, §4). There are three kinds:

- **`ui: own`:** The module has a hand-written card. This applies to all 25 modules that existed before Plan 4b (spec §5.9). The texts stay in the existing resources there (`ParamLabels.kt`). `title` and `label` in the `module.yaml` are optional for them. This does not apply to a card in the folder `ui/` (below). For such a card, `title` and the `label` of the controls that the standard card would show are required in de and en. Also a new module with list controls (`kind: list`) or controls that the standard card does not show (color, `vec3`) needs `ui: own` and an own card.
- **`ui: standard`:** The card is generated from the catalog (default for every new module). It has the design of the existing controls (`LookSlider`, `FilterChip`). Tags: `modcard_<id>`, `modcard_<id>_<control>`, `modcard_<id>_expert` and `modcard_<id>_on`. The prefix is `modcard_`, because `StepSwitch` already assigns `module_<id>`.
- **`ui: none`:** only the module `core`.

**What the standard card shows** (Plan 4b, scope cut 3):

| Module | Shown | Effect of the value |
|---|---|---|
| not selectable | live controls (`kind: number`) | `FilmSettings.with(name, v)`. Without `legacy` in `FilmSettings.extra`, otherwise in the Kotlin property |
| selectable | baked values (`art: baked` with `pack`, kinds `number`, `enum`, `bool`) | `Adjustments.moduleValues`, key `ParamInfo.packKey`. The engine knows the defaults from the generator (`MODULE_DEFAULTS`, §8.2) |

Controls whose `pack.path` contains a dot appear under the subheading of their object (`objects`, `ParamInfo.group`, e.g. `attenuation` for `attenuation.green`). `param_group` in the generator is the whole path up to the last dot (`a.b.c` → `a.b`).

**What it does not show:**

- Baked values of non-selectable modules: They live in `film.json`, and a new pack needs the signing key that contributors do not have (§8).
- `kind: list`, `vec3` and `color` (there is no control for color controls yet, R52). The recipe preserves the value.
- Variants: `ui: standard` together with a non-empty `variants` makes the generator abort. A selectable module with variants needs `ui: own`, otherwise `variants: []`.
- Live controls of selectable modules: `ui: standard` with `selectable: true` and `art: live` makes the generator abort (R51). Also `ui: standard` with `default: null` for a shown number is forbidden (§3.1).

**Where it appears** (scope cut 4):

- Non-selectable standard modules are at the end of `ModuleControls` (`LookModules.kt`, the "Bausteine" (blocks) tab in darkroom and factory), one card per module. Their live controls belong to `RecipeSettings.MODULE_NAMES`. Therefore the "dot on the tab" (`modulesDiffer`), "reset section" ("Bereich zurücksetzen", `withModulesOf`) and `sectionChanged` treat them as blocks. If the module has `expert` controls, the card has its own "Experte" (expert) switch. Without it, the card shows only the `basic` controls.
- Selectable standard modules are in `EffectsControls` (`LookSections.kt`, the "Effekte" (effects) tab) after the block groups, one group per module with on/off (`SelectableModuleGroups`). The module is then in `Adjustments.modules` with its module ID without a variant. When switched on, the group shows its card. The dot on the "Effekte" tab and the reset also count the `moduleValues` of these modules.
- **Visible only in Pro:** Both places are in Pro mode. Pro is currently switched off in the build (`UiMode.SWITCH_VISIBLE = false`). This is a product decision. `activeUiMode` is then always `SIMPLE`. Until then, standard cards are invisible to users. docs/34 describes the mode.

**Own card in the module folder (`ui/`, Plan 5b, task 7):** A module with `ui: own` can keep its card in its own folder instead of in the core. The folder looks like this:

```
modules/<id>/ui/
  <Pascal(id)>Card.kt      required, exactly one
  <Pascal(id)>….kt         further files if their name begins with <Pascal(id)>
  (every file in the package app.nlg.modules.<id>)
```

`<Pascal(id)>` is the ID in PascalCase (`light_leak` → `LightLeak`). `core/lookui` takes all existing `modules/*/ui` as additional source folders (`core/lookui/build.gradle.kts`). A new module needs no change there. The generated dispatcher `ModuleOwnCards.kt` (`core/lookui/.../gen/`, §4) calls the card. `ModuleOwnCards.Tune` is in `ModuleControls` next to `ModuleCards` ("Bausteine" tab). `ModuleOwnCards.Effect` is in `EffectsControls` next to `SelectableModuleGroups` ("Effekte" tab). `ModuleOwnCards.ids` names the modules with `ui/`.

The card is a `@Composable fun <Pascal(id)>Card(…)` with the parameter list of the standard card:

| Module | Signature |
|---|---|
| not selectable | `(info: ModuleInfo, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, edit: SettingsEdit)` |
| selectable | `(info: ModuleInfo, look: Look, onLook: (Look) -> Unit)` |

The card sets the test tag `modcard_<id>` itself (like the standard card). The dispatcher does not set it. For the controls, `modcard_<id>_<control>` applies as with the standard card (the control name without module prefix). The template is the standard card in `ModuleCards.kt`. `ValueSlider` (`LookSections.kt`) is `internal` in `core/lookui` and usable from `ui/`, because Gradle compiles `ui/` into the same Gradle module.

**Texts of an own card in `ui/`:** They are in the `module.yaml`. The generator writes them like those of the standard card to `module_strings.xml` (de, en) and `ModuleStrings.kt`. The card fetches them with `ModuleStrings.title(info.id)?.let { stringResource(it) }` (title) or `ModuleStrings.label(<qualified name>)` and `ModuleStrings.help(…)`. A choice by `LocalConfiguration` is not necessary. Both languages are required for `title` and for the `label` of the controls that the standard card would show. These controls are the live controls for non-selectable modules and the baked values with `pack` for selectable ones. Optional are `label` of further controls (except `art: lab`), `help`, `choice_labels` and `objects`. If such a text is present, it must be in both languages (`_check_own_card_texts`). If an optional text is missing, `ModuleStrings` returns `null`, and the card falls back to the name like the standard card. A card in the core (`ui: own` without `ui/`) keeps its texts in `strings.xml`. Only a live number control `kind` of such a module also gets `label` and `help` through `ModuleStrings`, because the names of the kinds are in its help text (example: `paper_texture.kind`).

**Limits:**

- `ui/` is allowed only with `ui: own` and not with `lab_only`. In `ui/` there are only `.kt` files with the prefix `<Pascal(id)>`, no subfolders. Hidden files (`.DS_Store`) do not count. Each of these files is in the package `app.nlg.modules.<id>`. The check runs during loading (`_check_ui_dir`).
- The generator checks by text search only the package of each file (`package app.nlg.modules.<id>`) and the function name (`@Composable fun <Pascal(id)>Card(`). It does not check the parameter list. A wrong parameter list causes an error only in the Kotlin build (`:core:lookui:compileDebugKotlin`, `:app:assembleDebug`), not in `gen_modules.py --check`.
- A non-selectable module with `ui/` has no list (`kind: list`, §3.1. The generator rejects it there). Its card works only with `FilmSettings`.
- `build.gradle.kts` computes the source folders while configuring through `listFiles()`. If the Gradle configuration cache is switched on, check whether it detects a newly created `ui/` folder.
- The existing cards stay in the core (R69). Modules with `ui: own` without `ui/` keep their card there. The dispatcher calls nothing for them.
- These cards, too, are visible only in Pro. The build switches Pro off (R57, see above).

Texts come only from the `module.yaml`. The help texts `help.de` of the live controls `halation.strength`, `adjacency.strength` and `grain.strength` remain the short plugin texts (they are in `schema.json` as `doc`, R48). The more detailed texts return only when such a module moves to `ui: standard`.

### 3.5 Lab-only modules (`lab_only`, Plan 5a, task 7)

`lab_only: true` marks a module that acts only in the lab (R47). It has no shader, engine or app part, so neither `stage.glsl` nor `engine.cpp`. The generator includes it only in the lab registry, not in engine, Kotlin, strings or test lists. `modules_schema.py` checks these rules during loading:

- All controls have `art: lab`. These entries are not allowed: hooks, uniforms, inputs, textures, `reads`, prepass, `bake`, `selectable`, viewfinder values and parity. `viewfinder` stays `same`. `ui` is `none` (default). The message "… not allowed for lab_only: true" comes first, before possible follow-up errors, as long as the entry is valid. A formally wrong entry reports the form error first (e.g. an `inputs` element with a wrong structure). The message applies to `inputs`, `without_hq`, `viewfinder_set`, `viewfinder` other than `same` and to `parity` with `cases`, `sets`, `off`, `second_exposure` or `tests`. An empty `parity` remains allowed. `plugin` is required. `stage: core` is not allowed. The obligation to have a parity entry (§3.2) does not apply to `lab_only`.
- `lab_hook` names a call site in the lab renderer and is allowed only with `lab_only`. `LAB_HOOKS` (table in `modules_schema.py`) knows `scene.frames` (input `frames`, function `scene_frames(value, ctx, u)`, stage `scene`, module `stack`) and `negative.second` (input `sandwich`, function `negative_second(value, ctx, u)`, stage `negative`, module `sandwich`). The `lab.py` must define the function with this name (`_hook_fn` in the generator). The renderer calls it through `apply_lab_hook(name, …)` from the registry: `scene.frames` before the exposure, `negative.second` after `negative.density`. The renderer no longer knows any module names.
- The parameter kind `curve` (only with `art: lab`) carries a curve, today `filter.curve`.
- Namespace: The check of the pack keys from §3.2 also applies to `lab_only` modules (`aging.years` of the lab module `film_aging` against the shader module `aging`). The plugin ID comes from the class (`PLUGIN_CLASSES = {cls.id: cls …}`), not from the module name: The module `filter` keeps `nlg.mod.filter`.
- The pack files `schema.json` and the preset values do not contain `lab_only` plugins (`pack_adjust.export_schema` and `preset_values` skip them).

Since task 7, eleven lab plugins are such modules (the plugin is in parentheses if it differs from the module): `filter` (stage `exposure`), `film_aging` (`aging`, `negative`), `cross_process` (`negative`), `silver_retention` (`negative`), `silver_retention_print` (`print`), `sandwich` (`negative`, `lab_hook: negative.second`), `stack` (`scene`, `lab_hook: scene.frames`), `pinhole`, `starburst`, `defocus` (all three `scene`) and `irradiation` (`exposure`). **Name resolution:** The module `film_aging` (plugin `nlg.op.aging`) is not the shader module `aging` (fading and yellowing). The test `test_aging_names_distinct` keeps the two apart. `plugins/__init__.py` holds only the 11 core plugins (`CORE_PLUGINS`) and takes the rest from `PLUGIN_CLASSES`.

## 4. Generator

Commands from the repo root directory:

```bash
lab/.venv/bin/python lab/tools/gen_modules.py            # writes all generated files
lab/.venv/bin/python lab/tools/gen_modules.py --check    # only compares; exit code 1 if files are stale
```

The generator is in `lab/tools/gen_modules.py` and finds the repo from the location of the script. It runs from any directory. Options:

- `--check`: writes nothing and names the stale files.
- `--modules-dir <path>`: reads the modules from there (default `modules/`). Serves the tests with artificial modules.
- `--out-root <path>`: root folder for the outputs (default: the repo). Also serves the tests.

Errors in a module (section 3.2) abort the run with an English message before the generator writes any file. The same applies to missing functions or files (hook function in `stage.glsl` or `lab.py`, `bake_from_pack_<id>` in `engine.cpp`, `bake_from_pack` in `lab.py`, for a prepass `make_prepass_<id>` and the class from `prepass`). Half-written files never occur. Of `engine.cpp`, the generator checks whether the file exists (for `uniforms` > 0), for a prepass additionally `make_prepass_<id>` and the class name. A missing `pack_<id>` appears only at linking.

Generated files (all checked in, all with the header "Generated by lab/tools/gen_modules.py"). Do not change them by hand:

| File | Content |
|---|---|
| `engine/src/film/film_settings_fields.h` | Control table `NLG_FILM_SETTINGS_FIELDS(X)`: one line per live control with Kotlin name, qualified name `<module>.<control>`, C field, C++ field, default and `inverted`. The order comes from the modules. First comes `core`, then the modules in the order of `load_modules`. Within a module, the controls are in the order of the `module.yaml` (no index anymore). It is the layout of `nlg_film_settings` and of the JNI float array, but not a file format. This yields copying, packing and the factory settings from the pack. A control without `legacy` is called `<id>_<control>` in C and C++. |
| `engine/include/nlg/gen/film_settings_fields.inc` | Fields of `nlg_film_settings` (`nlg/nlg.h` includes them in the struct) and `NLG_FILM_SETTING_COUNT`. Each field has the qualified name as a comment. `static_assert(kSettingCount == NLG_FILM_SETTING_COUNT)` in `jni.cpp` keeps the JNI array matching (no fixed number anymore). |
| `engine/src/film/gen/film_settings_params.inc` | Control fields of `preview::FilmSettings` with the defaults from the `module.yaml` files (`film_pass.h` includes them in the struct). |
| `engine/src/film/gen/module_ids.h` | `kModule_<id>` for all modules except the core (`stage: core`) and `kModuleCount`. `kBaked_<id>_<name>` and `kBakedSize_<id>` for modules with `bake`. `kInput_<id>_<name>` (start index) and `kInputSize_<id>_<name>` for the `inputs`. `kMin_<id>_<control>` and `kMax_<id>_<control>` (the `range`) for every live number. |
| `engine/src/film/gen/module_uniforms.h` | `struct ModuleUbo` (one field `float <id>[n][4]` per module with uniforms), `static_assert` on size and offsets, `kModuleTex_<id>_<name>`, `kModuleTextureCount`, `kModuleUboVec4` and `kModuleTextureSlots`/`kModuleTextureSlotCount` (module slots). It includes `module_ids.h`. |
| `engine/src/film/gen/module_registry.cpp` | Registry of the modules. It contains: `module_table` (one entry per module, with `selectable` and `plugin`), `module_bake_table` (declarations in `engine/src/film/module_bake.h`. `ModuleBakeInfo::defaults` holds the default values of selectable modules for the selection without a variant), `pack_modules`, `module_texture_table`, `prepass_table` (sorted topologically by `reads` on module textures, otherwise in module order. A cycle is an error), `apply_module_without_hq`, `apply_module_viewfinder`, `module_input_table` (per input: module, name, position in `ModuleInputs::v`, defaults and `set_by_engine`. `FilmPass::create` sets them. `ModuleInputStore::set` rejects inputs with `set_by_engine`), `module_viewfinder_values` (per entry of `without_hq` and `viewfinder_set`: qualified name, value and `without_hq_only`. Device test `viewfinder_settings_follow_module_yaml`), `standard_live_params` (per live control of a module with `ui: standard`: qualified name, range and default. Device test `film_standard_modules_change_image`) and `set_module_param` (live controls only: `<module>.<control>` → field `legacy.p_field` or `<id>_<control>` in `FilmSettings`, `false` for an unknown name. Declared in `module.h`). |
| `engine/shaders/gen/module_uniforms.glsl` | Fields `vec4 mod_<id>[n]` at the end of the uniform block `Film`. Mirror image of `ModuleUbo`. |
| `engine/shaders/gen/module_decls.glsl` | Bindings of the module textures, `#define NLG_VIEWFINDER (f.expo.z > 0.5)` and prototypes of all dispatchers `hook_<stage>_<name>` and chains `chain_*`. |
| `engine/shaders/gen/module_hooks.glsl` | The `stage.glsl` of all modules verbatim, a dispatcher per hook and the chains (§2). |
| `core/engine/src/main/kotlin/app/nlg/core/engine/gen/FilmSettingFields.kt` | Control table for Kotlin (`FilmSettingFields`): names, qualified names (`QUALIFIED`), defaults, `indexOf`, packing and unpacking of `Viewfinder.FilmSettings` including `extra`, access by qualified name. Replaces the former Gradle task that parsed the C header. |
| `core/engine/src/main/kotlin/app/nlg/core/engine/gen/ModuleInputs.kt` | Constants `ModuleInputs.<MODULE>` (module ID), `<MODULE>_<INPUT>` (name) and `…_SIZE` (number of values) for `Viewfinder.setModuleInputs` and `DarkroomSession.setModuleInputs`. Only inputs with `set_by: caller`. |
| `core/presets/src/main/kotlin/app/nlg/core/presets/gen/ModuleCatalog.kt` | Catalog of the modules and parameters for the app (`ModuleCatalog.MODULES`: stage, `ui`, `selectable`, `plugin`, variants, parameters with kind, range, default, level `expert` and object `group`). Basis of the file names `<module>.<control>` (docs/09 §2). |
| `lab/nlglab/gen/modules.py` | Registry of the lab references (`LAB`, `DEFAULTS`, `PARAMS`, `HOOKS`, `HOOK_ARGS`, `CORE_SETTINGS`, `RETIRED_NAMES`, plus `PLUGIN_MODULE`, `BAKES`, `BAKE_OUT`, `BAKE_WRITES`, `SELECTABLE`, `MODULE_DEFAULTS`, `EXCLUSIVE`, `BAKE_SITE`, `PLUGIN_CLASSES`) and the dispatcher `apply_hook`. `DEFAULTS`, `PARAMS` and `CORE_SETTINGS` have only live controls. `RETIRED_NAMES` serves only the error message. `SELECTABLE` is a dict module ID → `bool` over all modules except `core`. `MODULE_DEFAULTS` holds the default values of the selectable modules. |
| `core/lookui/src/main/kotlin/app/nlg/core/lookui/gen/ModuleOwnCards.kt` | Dispatcher of the own cards (`ModuleOwnCards`: `ids`, `Tune`, `Effect`, §3.4) for all modules with `ui/`. Without such modules `ids` is empty and both functions have an empty body. |
| `core/lookui/src/main/kotlin/app/nlg/core/lookui/gen/ModuleStrings.kt` | Mapping of the texts of the modules with `ui: standard` and of the own cards in `ui/` to `R.string` (title, `label`, `help`, `choice_labels`, `objects`), without `getIdentifier`. Empty without such modules. |
| `core/lookui/src/main/res/values/module_strings.xml`, `values-de/module_strings.xml` | The texts themselves, en and de, like the other resources of `core/lookui`. |

The three GLSL files are included by `engine/shaders/film_common.glsl` (§2, position in the shader). The generator assigns the texture binding from `MODULE_TEXTURE_SLOTS` in module order (current assignment: §8, texture limit).

The C interface of the table remains hand-written: `engine/src/core/settings_api.cpp` (`nlg_film_setting_count`, `nlg_film_setting_name`). When loading the library, the app compares its table (`FilmSettingFields`) with these names and throws on a mismatch.

**Parity (`parity:` in `module.yaml`, Plan 5a, task 6):** Parity cases, switch-offs and bake sets are in the module, no longer in `cli.py` and `run_tests.sh`. Keys (`PARITY_KEYS`):

| Field | Meaning |
|---|---|
| `cases` | List of cases: `name`, `settings` (live controls under `<module>.<control>`), `frame` (`frame_w`, `frame_h`), `input` (`chart`, `lamp`, `gray_ramp`, `bright`), `when` (`manifest`: key that `preview.bake` can write, `output_kind`: list of output kinds), `compare` (`exact` or `stats`) and for `stats` the field `stats` (`stat`: `factor`, `coverage` or `noise`, `base`: a case without the module, `tolerance` required, `ac_tolerance`). |
| `off` | Controls of the module that are switched off in the cases of other modules (necessary for randomness, e.g. grain). The loader `load_yaml` always reads keys as text (keys with and without quotation marks). `no:`, `false:` or `0:` are therefore an unknown key and not an `off`. |
| `sets` | Bake sets (`name`, `film`, `output`, `cct`, `select`, `values`): `pack-bake` with `--modules <select> --parity` under `pack_ref/<name>`. `select` is an own variant or the own ID of a selectable module. `values` are parameters with `pack` of the own module. All values, including name, film, output and selection, contain neither whitespace nor the glob characters `*`, `?`, `[` and `]`. `engine/run_tests.sh` forwards the lines of `module_parity_sets.tsv` unquoted, and the shell would otherwise split at whitespace and expand globs. Lists and texts with spaces therefore do not belong in bake sets (message while loading). |
| `tests` | Device tests of the module as `TEST(<name>)` in `engine/tests/*.cpp`. |

Mandatory check: Every module except `core` has at least one entry in `cases`, `sets` or `tests`. Otherwise loading aborts. Case and set names are unique, also against the core cases `CORE_PARITY_CASES` in `cli.py`. Lab-only modules (`lab_only`, §3.5) are exempt. The switch-offs from `parity.off` (today halation, adjacency effects, grain) are in `uniforms` in the cases of other modules. `check_parity` sets only these.

All cases get a second exposure (`second.bin`) if a selected module sets `parity.second_exposure: true` in its `module.yaml` (bool, only with `selectable`, today only `multi_exposure`). `cli._parity_second_exposure` reads it through `gen_modules.PARITY_SECOND_EXPOSURE` and the manifest. The function `parity_info(case, manifest)` of `lab.py` supplies module-dependent additional data of a case (e.g. `lags`, `color`).

From this the generator produces `PARITY_CASES`, `PARITY_OFF` and `PARITY_SETS` in `lab/nlglab/gen/modules.py`. It also produces `engine/tests/gen/module_parity_sets.h` (`kModuleParitySets`, source of `kCreativeSets`) and `module_parity_sets.tsv`, the list of bake sets for the loop in `engine/run_tests.sh`. That makes 19 generated files.

The pytest cases `test_check_ok_on_current_state` and `test_settings_fields_match_checked_in` in `lab/tests/test_gen_modules.py` fail if the generated files do not match `modules/`. `test_settings_fields_follow_modules` and `test_struct_fields_generated` check order and struct fields.

## 5. Interface `Prepass`

A prepass computes an intermediate image before the film pass (example: the halo of the halation) and binds it to the module texture. The interface is in `engine/src/film/prepass.h`. Since Plan 5b (task 2, ledger R14), the code of a prepass is in the module folder under `prepass/`. In this way an effect remains one folder (§1). All prepasses moved: `scene_optics`, `halation`, `multi_exposure`, `adjacency`, `sabattier_film` and `sabattier_paper`. The last three share the class `TileBlurPrepass` (see below).

| Part | Meaning |
|---|---|
| `Prepass` | Abstract class. `module_id()` (id of the module), `scope()`, `enabled(const FilmSettings&)`, `tile_margin_px(const FilmSettings&, float um_per_px)`, `prepare(w, h, um_per_px, error)`, `record(cmd, set0_layout, set0, push, error)`, `output()`, `set_viewfinder(bool)`, `set_hq(bool)` (HQ preview in the viewfinder, `FilmExtras::set_hq`. `false`: skip expensive parts. The photo never calls it), `warm(set0_layout, error)`, `forget_pipelines()`, `invalidate()`. |
| `PrepassScope` | `Global`: once for the whole image (`record_global`). `Tile`: per strip, with margin via `tile_margin_px`. `scene_optics` and halation are `Global`, the prepasses of Sabattier and adjacency effects `Tile`. The field `scope` of the `module.yaml` (§3.1) determines the scope. |
| `tile_margin_px` | Margin of a strip in pixels (only `Tile`). Contract: upper bound for all control values, computed only from tables/pack and `um_per_px`, never from live controls. The `OffscreenRenderer` computes the margin once in `setup` (via `set_input`, often before `update`). `draw` and `render_region_rgba8` then call `prepare_global` and `prepare_tile` with the current controls for every image. The margin stays. |
| `PrepassFactory` | `std::unique_ptr<Prepass> (*)(const vk::Context&, FilmPass&)`. The factory `make_prepass_<id>` is in `modules/<id>/engine.cpp`. |
| `prepass_table(int* count)` | Generated list (id, factory), ordered topologically by `reads` on module textures, otherwise in module order (`engine/src/film/gen/module_registry.cpp`). `FilmExtras` (`engine/src/film/film_extras.cpp`) creates all prepasses from it and calls them by `scope()`. There is no fixed list anymore. |

Sequence:

1. `module.yaml` names the class (`prepass: Halation`) and the texture (`source: prepass`).
2. `modules/<id>/engine.cpp` contains `make_prepass_<id>`. The class itself is in `modules/<id>/prepass/` (for halation `halation.h`/`halation.cpp`), and `engine.cpp` includes it as `#include "prepass/<id>.h"`. The generator checks that the function and the class name occur in the file.
3. The prepass reports its image with `FilmPass::set_module_texture(module_id(), view, geo)` (`engine/src/film/film_pass.h`). The binding comes from the generated `module_texture_table`. As long as the prepass reports nothing, a placeholder stays bound.
   - The call returns `bool`. An unknown module, a module without a bindable texture (`prepass`/`external`) or an unknown texture name returns `false` and a message in the log (`nlg.film`).
   - With `view = VK_NULL_HANDLE`, the call releases the texture. The placeholder is bound again, `bound = false`, `geo = {}`.
   - For modules with several textures there is the overload `set_module_texture(module, name, view, geo)`. The view must match `dim` and `format` of the texture.
   - The halation releases its texture only when it frees its intermediate images (`destroy_targets`, also in the destructor. `FilmExtras` never lives longer than its `FilmPass`). It binds the new ones right away. If the halation is off, the valid texture stays bound. The dispatcher skips the module through `[0].x`.
   - `TileBlurPrepass` (adjacency effects and Mackie lines) releases its texture in `destroy_targets`. As before, it also releases the texture as soon as it no longer computes (otherwise the Mackie lines would read a stale image). Each instance remembers by itself whether its texture is bound (`bound_`), not through a comparison of handles. It writes the set only on a change.
   - `SceneOptics` also releases its texture in `prepare` if it draws nothing. Its flag `bound_view_` applies per instance. The code sets it to `VK_NULL_HANDLE` before every destruction of the targets. The comparison of the view is therefore safe and cannot hit a newly assigned handle.
4. `geo` is a `ModuleTextureGeometry`: `factor` (reduction relative to the output image), `width`/`height` (size of the texture) and `full_w`/`full_h` (size of the output image for which the prepass computes it).
5. `pack_<id>` reads the state from `ModuleFrame::textures[kModuleTex_<id>_<name>]` (`ModuleTextureState`: `bound`, `geo`) and the baked values from `ModuleFrame::tables`.
6. **Order `pack` ↔ `prepare` ↔ `record`:** For the photo, the engine calls `update` (packs) before and after `prepare` (`film_pass.cpp`: `pass.update(settings)` before `prepare_global`, then once more). In the viewfinder, `film_->update` (packs) runs **before** `extras_->prepare` and `extras_->record` (`viewfinder.cpp`). In the first viewfinder image after creation, the texture is therefore not yet bound when `update` packs. Some modules pack like the halation (on only when the texture is bound). In this image, such a module is off, and the factor in the uniform is 0. A prepass shader that reads the factor from `f.mod_<id>` must survive the value 0 (e.g. `n = max(int(fct + 0.5), 1)` as in `halation_src.frag`). Otherwise it divides by 0. The film shader does not read the result of this image.

Together with `engine/src/film/module.h`:

- `ModuleFrame`: Data about the image that are not controls: `frame_w`/`frame_h` (image section), `camera_input` (viewfinder), `um_per_px`, `tables` (baked values of the film), `textures` (state of the module textures), `inputs` (named inputs per module from `FilmPass::set_module_inputs(module, input, v, n)` with name and size from the `module.yaml`, index `kModule_<id>`. `FilmPass::create` sets the defaults from `module_input_table`) and `caches` (intermediate state per module, `ModuleCache` with `key` and `data`, index `kModule_<id>`).
- `PackFn`: `void (*)(const FilmSettings&, const ModuleFrame&, float (*vec4s)[4])` fills the `vec4`s of a module. The first `vec4` has the on value (0 or 1) in `x`.
- `ModuleInfo` (`id`, `ubo_offset_vec4`, `ubo_count_vec4`, `pack`, `selectable`, `plugin`. One entry per `kModule_<id>`, modules without uniforms with `ubo_count_vec4 = 0` and `pack = nullptr`), `module_table`, `pack_modules` (from the registry) and `ModuleTextureInfo` (`module`, `name`, `binding`, `format`, `source`, `is_3d`, `bake`) with `module_texture_table`.

### 5.1 The folder `prepass/`

`lab/nlglab/modules_schema.py` checks during loading:

- Allowed extensions are `.h`, `.cpp`, `.frag`, `.comp` and `.glsl`. `engine/CMakeLists.txt` compiles `modules/*/prepass/*.cpp` into `nlg_core` and `*.frag`/`*.comp` into SPIR-V. `.glsl` files are includes of these shaders (`-I ../modules/<id>/prepass`).
- Every file name begins with the module ID (`halation.h`, `halation_src.frag`), because all shaders share one namespace (`shader_<name>_<ext>`, header file `<name>_<ext>.h`). The base names of the shaders (`<name>.<ext>`) are unique across all modules and against `engine/shaders/`.
- `prepass: <class>` requires one of two things. Either `modules/<id>/prepass/*.h` declares the class as `class <class>`, or the class is in `SHARED_PREPASS_CLASSES` (classes that several modules share, today `TileBlurPrepass`).
- Since Plan 5b, task 4, `SHARED_PREPASS_CLASSES` is `("TileBlurPrepass",)`. `SHARED_PREPASS_SCOPES` (`{"TileBlurPrepass": "tile"}`) determines which `scope` a shared class requires. If a module has `prepass: TileBlurPrepass` with `scope: global`, the generator aborts. `PENDING_PREPASS_CLASSES` (the transition list of Plan 5b) no longer exists. A class that is neither in the module folder nor in `SHARED_PREPASS_CLASSES` is an error. The test `test_prepass_code_lives_in_modules` pins this down. In `engine/src/film/*.h` there is no class `: public Prepass` except `TileBlurPrepass`. The old source shaders (`halo_src`, `halo_blur`, `dens_src`, `mackie_src`, `optics_src`, `optics_scale`, `expo_src`) are missing from `engine/shaders/`.
- `TileBlurPrepass` (`engine/src/film/tile_blur_prepass.{h,cpp}`) is a shared building block without module knowledge. The three prepasses for adjacency effects and Mackie lines (`adjacency`, `sabattier_film`, `sabattier_paper`) come from it. Before, they were in one class as `Adjacency::Kind`. A source shader computes an intermediate image per strip. `adj_blur` blurs it per layer. The result goes to the film shader as a module texture. What differs per module is in `TileBlurConfig` (`modules/<id>/prepass/<id>.cpp`, access through `tile_blur_config_<id>()`). Its fields are:
  - `module_id`
  - `texture`
  - `src_spv` with `src_spv_size` (source shader from the module folder)
  - `active` (whether the prepass runs, with which σ per layer)
  - `margin_px` (margin per strip, upper bound only from the baked values)
  - `after_prepare`

  `after_prepare(film, s, b, um_per_px, ok)` sets the inputs of the module (today only `adjacency`: strength per layer via `set_module_inputs`) after `prepare` decides on on/off. It gets `um_per_px` (the strength is 0 where σ < 0.5 pixel) and `ok` (`false` after an error when creating the targets, then the strength is 0). The factory `make_prepass_<id>` stays in `modules/<id>/engine.cpp`. A further difference between modules comes as a field in `TileBlurConfig`, never as an `if` on the module ID.
- A folder `prepass/` without `prepass:` is allowed if the module brings code for callers. The README of the module must explain that.
  Example: `sequence` folds the frames of a burst into the scene image before the film pass (`sequence_fold.frag`, drawn by `MultiExposure::record_fold`). The counterpart in the lab is `fold_burst(scene, frames, u)` in its `lab.py`: the renderer calls it on every module that has it, before the exposure; `None` = off.
- A `lab_only` module (§3.5) has no folder `prepass/`.

### 5.2 Device limit for textures

The film shader binds the core textures and all module textures in one shader stage. The generator writes the number as `kFilmTextureCount = CORE_TEXTURES + <number of module textures>` to `engine/src/film/gen/module_uniforms.h` (state without a new module: 19, all slots used). During generation, the fixed limit `TEXTURE_BUDGET` (19) still applies. At runtime, `FilmPass::create` calls `check_texture_limit(need, limit, error)` (`engine/src/film/film_pass.h`) with `kFilmTextureCount` and `VkPhysicalDeviceLimits::maxPerStageDescriptorSampledImages` of the device. If the number is larger, it reports "Film shader needs <n> textures, the device allows <m>", and `create` returns `false`. The device test `film_texture_count_within_device_limit` checks this and the error text.

Strips and whole image must remain bit-identical (test `film_shader_tiles_equal_whole`). That is why the halation is `Global`: The prepass creates the halo once for the whole image, and the strips read from it.

### 5.3 Depth of the scene (`scene.depth`)

A module can read a depth map of the scene. The core read name is `scene.depth` (`CORE_READS`). The GLSL function `float scene_depth(vec2 p)` in `engine/shaders/film_common.glsl` reads the core texture `depth_map_t` (macro `depth_map`) at binding 18 of set 1.

- **Value:** relative inverse depth, 1 = near, 0 = far. The map covers the whole film-pass input image in its orientation (sensor orientation, not rotated). A negative value means "no depth map": the placeholder is a 1×1 texture with the value −1. A module must keep a fallback for this case.
- **`depth_when`:** a module that reads `scene.depth` names a live number control in `depth_when: <control>` (§3.1). The module needs the depth while this control is not 0. The generator writes it to `ModuleCatalog.kt` as `ModuleInfo.depthWhen` (`"<module>.<control>"`). The Kotlin helper `app.nlg.core.presets.ModuleDepth` (`CONTROLS`, `needed(settings)`) tells whether a module with `depth_when` is on.
- **Engine:** `FilmPass::set_scene_depth(const float* depth, int w, int h, std::string& error)` uploads a float16 texture (`r16f`) and binds it. `nullptr` removes it. `create()` removes it too. `has_scene_depth()` tells whether a map is bound. The function uses its own GPU job and rewrites the descriptor set. Call it only while no image of this pass runs on the GPU.
- **Development:** the adjust JSON has the top-level key `"depth": "<path of the .depth sidecar>"` (`Request::depth_path`). `Developer::develop` reads the `DepthMap` (docs/37), maps it with `depth_for_scene` onto a grid of at most 1024 px on the long side in sensor orientation (with the crop aspect and the zoom of the output) and calls `set_scene_depth`. A missing or broken map only logs a warning, and the modules run without depth. In the darkroom, `DarkroomSession::set_scene_depth(path)` takes the key `"depth"` from `nlg_darkroom_set_look`. It applies to the preview pass and to the region pass (there the map covers the whole cropped image).
- **Viewfinder:** `Viewfinder::set_scene_depth(vector, w, h)`, C API `nlg_viewfinder_set_scene_depth`, Kotlin `Viewfinder.setSceneDepth`. `frame()` hands the map to the film once the previous image is finished, and again after a film change. Detection images come whenever `detect_hz > 0` (not only with the bokeh on). `ViewfinderDepth` (Kotlin, `feature/viewfinder`) runs the estimation loop while the bokeh is on or a module with `depth_when` is on (`ModuleDepth.needed` on the current film settings).
- **When the app estimates:** `DevelopService` (`depthFirst`, `saveDepth`) and `Leftovers.open` estimate for the bokeh or if `ModuleDepth.needed(recipe.settings)` is true. `engineAdjust` passes `"depth"` only while such a module is on. `darkroomAdjust` always passes it when the file exists. Depth estimation exists only in the debug build (`EngineFeatures.BOKEH`, `NLG_BOKEH`). The release build has no LiteRT and no model, so there the modules always run without depth.
- **Lab:** `nlglab/scene_depth.py` has `NO_DEPTH`, `PARITY_DEPTH_SHAPE` (24, 32), `parity_depth(bottom)`, `as_depth(value)` (with float16 quantization) and `sample(depth, p)` (bilinear, clamp to edge). The frame input `depth` is in `LAB_FRAME_INPUTS` and `FRAME_KEYS`. The parity frame key `depth` (`PARITY_FRAME_KEYS`) is a number: a synthetic map that rises from 0 at the top to this value at the bottom. The engine parity test builds the same map. The parity frame key `dim_ev` is a number too: it replaces the measurement in the lab, and the engine parity test sets it in every module input of this name. `ALLOWED_LAB_IMPORTS` includes `nlglab.scene_depth`.
- **First users:** the modules `haze` (`depth_when: density`), `motion_blur` (`depth_when: parallax`, docs/47), `zoom_burst` (`depth_when: dolly`) and `ground_fog` (`depth_when: density`, docs/48).

## 6. The lab

Every module with hooks has in `lab.py` a Python function with the same computation as the `stage.glsl`:

- Per hook `def <stage>_<hook>(value, ctx, u)`, e.g. `exposure_light(xyz, ctx, u)` and `exposure_logh(log_h, ctx, u)`. `ctx` is a `dict` with the named arguments of the hook (`HOOK_ARGS`, from `HOOK_SIGNATURES`, e.g. `{"p": p, "px": px}`). Source hooks get the whole scene image as `value`. `u` is a `dict` with the controls of the module (without prefix) and the image data (`FRAME_KEYS` in `lab/nlglab/gen/modules.py`):
  - `frame_w`, `frame_h`, `width`, `height`, `um_per_px`, `manifest`, `state`, `prepass_source`
  - `dens_src`: density after `negative.develop`, only during `negative.density` (see below)
  - `arrays`: baked tables of the renderer
  - `scene`: unshifted scene in XYZ for sampling at shifted places like `scene_xyz(p)`, hook `scene.light`. Bilinear like `textureLod` through `nlglab.scene_sample.scene_at`
  - `expose`: core function `expose(scene_xyz, shutter_s=None)`. It exposes a scene like the main exposure and returns log10 H `(N, 3)`
  - `extra_scenes`: the further scenes of the multiple exposure, which the module exposes itself through `expose`
- In the lab, the names `<module>.<control>` already apply (`vignette.ev`, `halation.strength`). In the engine, `set_module_param` sets them. In Kotlin and in the files they apply since Plan 4a (`FilmSettingFields.QUALIFIED`, `FilmSettings.extra`, `RecipeSettings`). The Kotlin properties of `Viewfinder.FilmSettings` are still named as in `legacy.name`. Since Plan 5a, task 4, the lab accepts controls only by name. `PreviewRenderer.uniforms(settings=None, **frame)` and `render(…, settings=…, **frame)` expect controls under `settings` as `<module>.<control>` or `core.<control>`. The defaults of the core are in `CORE_SETTINGS` (from `modules/core`). Image data (`LAB_FRAME_INPUTS`, e.g. `frame_w`, `frame_h`) do not belong under `settings`, controls not under `frame`. The lab rejects old names (e.g. `vignette_ev`) with a pointer to the new name. The mapping for this is in `RETIRED_NAMES` (every `legacy.p_field` of a live control, plus the lab vectors `filtration` and `printer_points`). It is used only for this message. The lab computes `core.shadows` since docs/49 TST-16 (scanner black density, paper D-max and stray light, like `film_pass.cpp`; core parity case `shadows`). Before, it rejected every value except the neutral one (R58). The lab computes `core.strength` since Plan 5a, task 5. The strength is core and not a module. The lab reference is in `PreviewRenderer` (`neutral_color` for the gray reference, `film_with_strength` for the blend), verbatim after `film_common.glsl` and `docs/27`.
- The generated registry `lab/nlglab/gen/modules.py` loads every module as the package `nlg_modules.<id>` (namespace package without `__init__.py`, `__path__` = module folder) and within it `nlg_modules.<id>.lab`. A `lab.py` may therefore import helper files of its folder relatively (`from . import cells`). `lab_module(id)` returns the loaded `lab.py`. `LAB` remains. The registry looks for the module folder (`MODULES_DIR`) in this order: environment variable `NLG_MODULES_DIR`, then `modules/` in the repository (with `core/module.yaml`), then upward from the working directory. `NLG_MODULES_DIR` is resolved and needs `core/module.yaml`. An already loaded package `nlg_modules` must point to the same folder. If the registry finds none, it aborts with "Module folder not found: set NLG_MODULES_DIR". The registry also collects `EXACT_BAKES` (`bake_exact(plugin, ctx, m, out)` per lab plugin, which the renderer calls in chain order after D and before B), `FILM_EXPORTS` (`export_film(plugin, ctx)`, e.g. grain) and, through `table_layouts()`, the texts of the module tables. The registry also provides `apply_hook(name, value, ctx, settings)`. If a name from `HOOK_ARGS` is missing in `ctx`, there is a `ValueError` with hook and name.

  `PreviewRenderer` (`lab/nlglab/preview.py`) calls all 13 hooks through `apply_hook` at the same places as the shader:
  - `scene.source`, `scene.light`, `scene.layers` and `exposure.light` only for the main exposure
  - `exposure.model` in `_expose_a` (like `expose_t`, thus for every partial exposure, also through `settings["expose"]`). The graduated filter `graduated` is attached there
  - `exposure.sum` on the main exposure. The multiple exposure `multi_exposure` and the light leak `light_leak` are attached there. `multi_exposure` exposes and adds its further scenes from `settings["extra_scenes"]` through `settings["expose"]`
  - `exposure.logh`
  - `negative.develop` after the development (the film Sabattier effect `sabattier_film` is attached there)
  - `negative.density` (color crossover `crossover`, adjacency effects `adjacency` and grain `grain` are attached there, like `chain_negative` in the shader)
  - `print.ev` (start 0, dodging `dodge` is attached there), `print.paper` (paper density of the black-and-white paper, the paper Sabattier effect `sabattier_paper` is attached there) and `print.color` (highlights `highlights`, split toning `split_tone` and matte `matte` are attached there)
  - `aging.color` after that (fading and yellowing `aging`, paper texture `paper_texture` and dust `dust` are attached there, like `chain_film`)

  `settings` contains everywhere the image data, `state` and `arrays` (`PreviewRenderer._settings`), plus `exposure_offset` (log10 h_white + EV · log10 2, like `f.expo.y`, color crossover) and `frame` (image number of the renderer, grain). The test `test_preview_calls_every_hook` (`lab/tests/test_gen_modules.py`) checks that every name from `HOOKS` occurs in `preview.py` through `apply_hook`.
- **Form of the values in the lab:** The shader computes per pixel, the lab per image. `PreviewRenderer` therefore passes the values as arrays, depending on the place in one of two forms: as an image `(h, w, …)` or flat as `(N, …)` with `N = h · w` (row by row). `px` has the same form as the value, with 2 instead of 3 channels. A module may rely on the form of its hook:

  | Hook | Value | `ctx` |
  |---|---|---|
  | `scene.source`, `scene.light` | `xyz` (h, w, 3) | `p`, `px` (h, w, 2) |
  | `scene.layers` | `L`: dict with `xyz` (h, w, 3), `ca_w` (number), `layer` (list of 3 × (h, w, 3)) | `p`, `px` (h, w, 2), `layers` (int) |
  | `exposure.light` | `xyz` (h, w, 3) | `p`, `px` (h, w, 2) |
  | `exposure.model` | `ln_h` (N, 3) | `lut` (N, 3) coordinate in the A-LUT as in the shader, `px` (N, 2) |
  | `exposure.sum`, `exposure.logh` | `log_h` (h, w, 3) | `px` (h, w, 2) |
  | `negative.develop`, `negative.density` | `dens` (h, w, 3) | `log_h` (h, w, 3), `px` (h, w, 2) |
  | `print.ev` | `ev` (N, 1) | `px` (N, 2) |
  | `print.paper` | `d` (N,) | `px` (N, 2) |
  | `print.color`, `aging.color` | `c` (N, 3) | `px` (N, 2) |

  Modules that need the whole image (blurring, drawing a texture onto the image) read `h` and `w`. In image form they read them from the shape of the value. In flat form they read them from `u["height"]` and `u["width"]`. `graduated` recomputes the axes of the table (`uu`, `c1`, `c2`, grid `mi`) from `lut`, as `Lut3D` expects them.
- **Plugin classes of the blocks:** They are in `modules/<id>/lab.py` (`PLUGIN = <class>`). `plugin_schema("<id>")` (`lab/nlglab/modules_schema.py`) builds the lab schema from the `module.yaml`. The base `Plugin`/`Param` is in `lab/nlglab/plugin_base.py`, outside `nlglab.plugins`, so that there is no import cycle: `plugins/__init__.py` loads `gen.modules`, and that loads all `lab.py`. A `lab.py` therefore imports only what `ALLOWED_LAB_IMPORTS` allows (see below), never `nlglab.plugins`. `_plugin_classes({module: plugin})` builds the generated table `PLUGIN_CLASSES` (plugin ID → class). It checks whether the ID of the class matches the field `plugin` of the `module.yaml`. It supplements the classes in `plugins/__init__.py`. `creative_plugins()` (`lab/nlglab/pack_creative.py`) returns the selectable modules with `bake`. `export_modules` and the field `module` in `creative.json` go through it.
- **Interface `nlglab.modkit`:** For computation helpers, modules use `lab/nlglab/modkit.py`. `__all__` is the interface, every function has a docstring with unit and shape. The bodies come verbatim from renderer and plugins (only `pixel_grid` and `require` are new). The results are bit-identical. `XYZ_TO_RGB` is a constant with the same computation as before in `nlglab.output`.
- **The line for the scope cut (Plan 5b, task 5):** `modkit` contains only effect-neutral infrastructure, and none of its functions accepts the values dict of a module. Allowed as a `dict` parameter is only the renderer contract `u` (`frame_prepass`, `require`). `test_modkit_takes_no_module_values` checks this through `inspect.signature`. `test_modkit_is_effect_neutral` keeps the names that moved out outside. What belongs to an effect is in the module folder. If several modules share an effect, it is in a family package `nlglab.effects.*`. A name in the family package must be used by at least two files. Otherwise it belongs in the one module (this is why `tinted_density` is in `modules/graduated/lab.py`, R72, and there is no `effects/filters.py`).

  | Group | Names |
  |---|---|
  | Blurring, scale | `blur`, `blur_downscaled`, `scene_blur`, `multi_scale`, `downsample`, `upsample` |
  | Tables | `half`, `lerp1d`, `bilinear`, `Lut3D` |
  | Color spaces | `to_rgb` (XYZ → RGB), `from_rgb` (RGB → XYZ), `XYZ_TO_RGB` |
  | Randomness, ramps (from `nlglab.masks`, float32 as in the shader) | `hash12`, `vnoise`, `smoothstep` |
  | Grid, checking | `pixel_grid` (returns `p` = uv and `px` = pixel center, float64), `require` (`KeyError` with module and value if an image datum is missing in `u`) |
  | Renderer contracts | `frame_prepass`, `PREPASS_KEY` (storage per image, see below) |
  | Physical building blocks without module values | `DIFFRACTION_LAMBDA_UM`, `disk_kernel`, `gauss_kernel`, `convolve_primaries` |

  Moved out of `modkit` are:

  | Name | New location |
  |---|---|
  | `starburst_directions`, `starburst_kernels`, `spike_kernel` | `modules/starburst/lab.py` |
  | `pinhole_kernels`, `pinhole_vignetting` | `modules/pinhole/lab.py` |
  | `mackie`, `mackie_source`, `sabattier_partial`, `sabattier_remaining` (`K_RATE` stays in the package) | `nlglab.effects.sabattier` (family `sabattier_film`, `sabattier_paper`) |
  | `install_silver` (`silver_spectrum` stays in the package) | `nlglab.effects.silver` (family `silver_retention`, `silver_retention_print`) |
  | `tinted_density(stops, color, wl=None, v_bar=None)` (single source, also for the pack path) | `modules/graduated/lab.py` (only user, R72) |
  | `toner_spectra`, `toning_components` (previously `pack_creative`) | `modules/toning/lab.py` |
  | `paper_density` (previously `pack_creative`) | `modules/sabattier_paper/lab.py` |
  | `illuminant_from_cct`, `N_D` (previously a late import from `pack_bake`) | `lab/nlglab/pack_basis.py`: core file with only numpy and `cie_approx`, so that modules load it without a late import and without plugins (R68) |
  | `keep_noise_free`, `NOISE_FREE_KEY` | dropped together with the fp16 rounding (see §8) |

- **`SCENE_OPS` (R73):** Stars and pinhole also act on the light sources of the film. For this, each of the two modules explicitly sets `SCENE_OP = scene_op` in `lab.py` (`scene_op(xyz, values, um, f_number)`, body verbatim from the former `diffraction_op`). The generator looks for the assignment `SCENE_OP` and writes the table `SCENE_OPS` (module ID → `SCENE_OP`) into `lab/nlglab/gen/modules.py`. `scene_optics` calls `SCENE_OPS[op["op"]](…)` but does not import `starburst` and `pinhole`. The registry is the only way between modules, as with `HOOKS`. The explicitness is deliberate. A function named `scene_op` with a matching signature is not enough (`scene_optics` itself has one with a different signature). A module without `SCENE_OP` is missing from the table (`test_scene_ops_from_registry`, `test_scene_ops_need_explicit_scene_op`). `SCENE_OPS` is in `ALLOWED_LAB_IMPORTS`. Because the registry loads all modules on import, `scene_optics` imports it only inside the function body.

  `blur` and `blur_downscaled` do **not** compute the same: `blur` is a Gaussian with edge mode `nearest` (unchanged below σ 0.15 px). `blur_downscaled` is the exact path of the plugins and computes on a reduced image from σ > 12 px. Whoever needs a result bit-identical to the previous behavior uses the same function as before.
- **Helper files in the module folder:** Everything that only one module needs is in its folder (e.g. `helper.py` next to `lab.py`). The module imports it relatively. Other modules are taboo: A module reads data of another module only through `reads`.
- **Allowed imports** (`check_lab_imports` in `lab/nlglab/modules_schema.py`, when loading all modules): The generator checks with `ast` all `*.py` in the module folder except `test_*.py`, including imports in function bodies. Allowed are the standard library, `numpy`, `scipy`, relative imports in the own folder and the modules from `ALLOWED_LAB_IMPORTS` (each entry with a reason): `nlglab.modkit`, the family packages `nlglab.effects.sabattier`, `nlglab.effects.silver` and `nlglab.effects.plate` (early plates: sensitivity `plate_weights`, shared by `collodion` and `daguerreotype`, and the longer exposure in low light `auto_exposure`, shared by `collodion` and `sequence`; in the shader `PLATE_W_BLUE`, `PLATE_W_ORTHO` in `film_common.glsl`), `nlglab.gen.modules` (only `SCENE_OPS`), `nlglab.plugin_base` (only `Plugin`, `Param`), `nlglab.modules_schema` (only `plugin_schema`), `nlglab.masks`, `nlglab.scene_sample`, `nlglab.spectral`, `nlglab.module_bake` and `nlglab.pack_basis` (only `illuminant_from_cct`, `N_D`). Since Plan 5b, task 5, `nlglab.pack_bake` and `nlglab.pack_creative` are no longer allowed (`test_no_late_core_imports_in_modules` also checks tests and imports in function bodies). If the target module has an `__all__`, only its names are allowed. Without `__all__`, all public names are allowed. Imports from `test_*` (relative or `nlg_modules.<own id>.test_*`) are forbidden. Also forbidden are `nlglab.preview`, `nlglab.plugins` including subpackages, names with a leading `_` from `nlglab.*` and `nlg_modules.<other id>`. A violation is a `ModuleError` "<file>:<line>: import '<text>' not allowed (module <id>): <reason>." Tests may import anything.
- **No transition list anymore:** Task 7 dropped `LAB_IMPORTS_UNTIL_TASK7` (`test_lab_import_transit_list_gone` enforces this). Before Plan 5b, task 5, the diffraction kernels of stars and pinhole were in `nlglab.modkit`. Since then they are in their modules, and `scene_optics` reaches them through `SCENE_OPS` (see above). Lateral chromatic aberration (`modules/lateral_ca/ca.py`) and cell grain (`modules/grain/cells.py`) are helper files of the modules since task 3.
- Its `lab.py` decides whether a module is off (it then returns the value unchanged).
- **Image data (`FRAME_KEYS`, commented in `lab/tools/gen_modules.py`):** `frame_w`, `frame_h` (image section), `width`, `height` (size of the scene image in pixels), `um_per_px`, `manifest`, `state`, `prepass_source`, `viewfinder` (viewfinder instead of photo), `arrays`, `scene`, `expose`, `extra_scenes`, `exposure_offset` (log10 h_white + EV · log10 2, like `f.expo.y`), `frame` (image number of the renderer, like `s.frame`), `dens_src` and `develop` (core function of the development, next to `expose`), `base_glow` (share 0 … 1 by which the film lacks an anti-halation layer; `infrared` sets it through its controls, `halation` reads it), `plate` (share and weights of a single emulsion instead of three film layers: `plate(u)` in the `lab.py` of `collodion`, `sequence` and `infrared`, the largest share wins; `lateral_ca` reads it), `dim_ev` (per module the light that its plate is missing, in EV; measured by the renderer like the engine input, or given as the frame input `dim_ev`). Not every image datum is in `u` in every hook:

  | Image datum | Present in |
  |---|---|
  | `scene` | only `scene.*`, namely the unshifted scene before the hooks (`lens = dict(settings, scene=…)` in `PreviewRenderer._expose`), not the light after them. The light after the `scene.*` hooks is only in `scene.layers` as `L["xyz"]` |
  | `dens_src` | only during `negative.density` |
  | all others (`frame_w`, `frame_h`, `width`, `height`, `um_per_px`, `manifest`, `state`, `prepass_source`, `viewfinder`, `arrays`, `expose`, `develop`, `extra_scenes`, `exposure_offset`, `frame`) | in all hooks (`state` and `frame` also in `scene.*`) |
- **Strength ≠ 1 and prepasses:** With a strength other than 1, the hooks `exposure.model`, `negative.develop`, `print.ev`, `print.paper`, `print.color` and `exposure.light` run a second time. They run in the gray reference on a gray surface with the same image number. Everything that depends on the image (such as the Mackie source) therefore belongs in a prepass through `modkit.frame_prepass`. Otherwise the second run would compute it from the gray surface instead of from the image.
- Prepasses remember their image in the `state` of the renderer (key = module id). For per-image prepasses there is `modkit.frame_prepass(u, key, make)`. The first call per image number computes `make()`. Further calls in the same `render` get the result. The result is stored under `state[modkit.PREPASS_KEY]` and is valid only for one `render`. The renderer removes it afterwards, also on an abort. The gray reference of the strength runs after the main image in the same `render`. In this way it reads the Mackie source of the main image (like `sabattier_film_src` or `sabattier_paper_src` in the engine). `sabattier_film` and `sabattier_paper` do not compute it from the gray surface.
- `dens_src` is the density after `negative.develop` (like the prepass `adjacency_src` of the engine, without the color crossover). Since Plan 5a, task 4, it is no longer a module datum in the `state`. It is an image datum of the core (`FRAME_KEYS`). It is present only for the duration of `negative.density`. Afterwards it is gone. The adjacency effects (`adjacency`) blur it.
- `prepass_source` selects frame N (`current`) or N−1 (`previous`, viewfinder approximation). `viewfinder` selects viewfinder instead of photo.
- The hook `scene.source` (`scene_optics`, `scene_source` in `modules/scene_optics/lab.py`) applies in the lab only to the main exposure.

## 7. Writing a Module

This guide leads from the idea to the finished module. It is meant for humans and for AI agents. Item 13 gives agents fixed steps with stop rules. Entry point and short checklist are in `modules/README.md`.

**State of the acceptance:** Plan 4b accepted a non-selectable module with live controls, without texture, without prepass, without `inputs` and without `bake`. The trial module was in a throwaway worktree and is not checked in (stage `print`, hook `print.color`, `ui: standard`, two live controls without `legacy`). Plan 5b, task 9 accepted three things on a second trial module (`probe_soften`, likewise not checked in): a global prepass, a texture from the prepass (`source: prepass`) and an own card in `ui/`. It also made the counter-check for the scope (`prepass_registry_has_all` reports `scope: tile` instead of `global`). The card appeared in "Bausteine" (blocks). The control changed the preview. Parity, strips and golden images stayed within bounds. No test needed a manual change, except two lab tests with fixed bindings (N1, fixed) and one app test with a fixed assumption (U1, fixed). 7.1 to 7.13 include what the trial found in the guide. The measured values are in `docs/superpowers/plans/2026-11-29-baseline.md`. **Not accepted on a trial module** are selectable modules, lists, baked textures (`source: baked`), baked values and the per-strip prepass (`TileBlurPrepass`). Only generator tests cover them, with no date set (§8.3).

### 7.1 Clarify beforehand

| Question | Where to look, what follows |
|---|---|
| Which stage and which hook? | Table in §2 and `HOOK_SIGNATURES` in `lab/nlglab/modules_schema.py` (kind, type, parameters, place in the core). Several modules on the same hook run by `order`. On a hook of kind `source`, at most one module is allowed. |
| Does the module run the same, approximated or not at all in the viewfinder? | `viewfinder: same`, `approx` (second function `<id>_<hook>_viewfinder` in `stage.glsl` or approximation of the prepass) or `off` (requires `viewfinder_set`), §3.1. |
| Is randomness involved? | The sine hash `hash12` rounds differently on the GPU than in the lab. Then the parity test uses statistics (`compare: stats`, item 9). |
| Does it need a prepass? Global or per strip? | An intermediate image before the film pass (blurring, halo). `scope: global` computes once for the whole image, `tile` per strip with margin. Strips and whole image must remain bit-identical (§5.2). A global prepass must not read a texture of a per-strip prepass. |
| Is it selectable? | Only creative blocks that the recipe switches on (`selectable`, §8.2). They act through baked values. They have no live controls on the standard card. They need `plugin`, `creative_role`, `bake` and `variants`. |
| Is there a free texture slot? | At most 19 textures are allowed (`TEXTURE_BUDGET`, 19 of 19 is permitted). `CORE_TEXTURES` is 10 (binding 18 is the core depth map, §5.3), the repository adds 9 module textures, so 19 of 19. No module slot is free: a new module texture needs a larger budget or merged textures. The module order decides which binding it gets (§8). |
| Does a hook need values that it does not get as an argument? | `p` exists only in `scene.*` and `exposure.light`, the light after `scene.*` only in `scene.layers` (§2). Then the module additionally hooks into the earlier hook and passes the value on via a variable (7.4, 7.7). |
| Lab-only? | `lab_only: true` (§3.5): no shader, no engine, no app. |
| License and patent situation? | AGENTS.md and docs/39: only own implementation, name the source of the method in the README. The functions with an open patent situation (AGENTS.md, section "Functions with an open patent situation") do not come back, not even in the lab. |

### 7.2 Choose a template

Copy the folder of the closest module and change it. The names in the files begin with the `id` of the module. Change all of them to the new `id`.

| Case | Template |
|---|---|
| simple: one hook, live control | `modules/vignette` |
| with global prepass | `modules/halation` |
| with per-strip prepass (`TileBlurPrepass`) | `modules/adjacency` |
| selectable, baked texture | `modules/graduated` |
| pure baking module (no shader) | `modules/toning` |
| with list (`kind: list`) | `modules/dodge` |
| lab-only | `modules/starburst` |

When copying, change `ui: own` to `standard` with `title` (unless there is `ui/`). Remove `legacy`. Empty `variants` or enter your own. Assign `plugin`, `order` and the names of the cases anew. For `halation` and `adjacency`, copy only prepass and texture. Do not copy `bake`, `plugin`, `inputs` and the baked values. A new, non-selectable module with `bake` needs a new pack (§3.4 and §8).

### 7.3 `module.yaml` field by field

All fields and checks are in §3.1 and §3.2. Unknown keys are an error. Required are `id` (equal to the folder name), `version` and `stage`. The rest follows from what the module does:

| The module … | needs |
|---|---|
| has hooks | `hooks` (hook → integer `order`, unique in the hook), `uniforms` ≥ 1, `stage.glsl`, in `lab.py` one function per hook |
| has live controls | `params` with `kind: number`, `art: live`, `default`, `range`. `legacy` only if the name of an existing control has to stay. Without `legacy` the field is called `<id>_<control>` in C and C++. |
| has baked values | `params` with `art: baked` or `lab` and `pack.path`, plus `plugin` and `bake` (`site`: `exposure`, `film` or `output`, `out`, `writes`, `engine`) |
| has a prepass | `prepass` (class name), `scope` (`global` or `tile`, required, only with `prepass`), usually a texture with `source: prepass` |
| has a texture | `textures` with `name`, `source` (`prepass`, `baked`, `external`). `dim` (default `2d`) and `format` (default `rgba16f`) are optional |
| is selectable | `selectable: true`, `plugin`, `creative_role`, `bake`, `variants` (may be `[]`), `exclusive` for mutual exclusion |
| has a list | `kind: list` with `items` (`max`, `noun`, `noun_plural`, `fields`). Only `art: baked`, only in a selectable module, only with `ui: own` |
| has inputs that are not controls | `inputs` with `name`, `size`, `default`, `set_by` (`caller` or `engine`) |
| reads other things | `reads` (hook, read name of the core, module `id` or `<module>.<texture>`). The module that is read must run earlier |
| changes the viewfinder | `viewfinder`, `without_hq`, `viewfinder_set` |
| checks itself against the engine | `parity` (item 9), required except for `core` and `lab_only` |
| has a UI | `ui` (`standard` is the default), `title`, `label`, `help` (item 10) |

A global prepass, a texture from the prepass and an own card are accepted (Plan 5b, task 9, details in 7.6 and 7.10). Selectable modules, lists, baked textures, baked values and the per-strip prepass are not accepted on any trial module. Only generator tests cover them, with no date set (§8.3).

A minimal example (non-selectable, one live control, standard card). The generator accepts it, together with the files from 7.4, 7.5, 7.7 and 7.8:

```yaml
id: demo
version: 1
stage: print
hooks:
  print.color: 400
uniforms: 1
params:
  amount:
    kind: number
    art: live
    default: 0.0
    range: [0.0, 1.0]
    level: basic
    label: {de: Stärke, en: Amount}
    help: {de: "Mischt Rot und Blau.", en: "Mixes red and blue."}
title: {de: Demo, en: Demo}
viewfinder: same
parity:
  cases:
    - name: demo
      settings: {demo.amount: 0.5}
```

### 7.4 `stage.glsl`

One function `<id>_<stage>_<hook>` per hook with the signature from the table in §2 (the dot in the hook name becomes an underscore). All top-level names (functions, constants, `#define`s) begin with `<id>_` or `<ID>_`, because all modules form one translation unit. The uniforms are in `f.mod_<id>[i]`. `[0].x` is the on switch of the dispatcher (on at > 0.5).

The module names in `reads` everything that it reads from the core or from other modules (§3.2, reads check). The viewfinder approximation is called `<id>_<hook>_viewfinder`. It has the same signature and requires `viewfinder: approx`. For the minimal example:

```glsl
vec3 demo_print_color(vec3 c, vec2 px) {
    return mix(c, c.bgr, f.mod_demo[0].y);
}
```

Pure baking modules have no `stage.glsl`. The dispatcher skips a switched-off module. The function computes only in the on case.

**Reading module textures:** Every hook gets `px`, the pixel center in the whole output image. A hook reads its texture at the right place with `px`, in the photo, in the viewfinder and in strips. Global textures are in the grid of the output image. Read full size with `texelFetch(<id>_<name>, ivec2(px), 0)`. Read reduced textures as with the halation with `textureLod(…, px / factor / size, 0.0)`. Per-strip textures are read at `px - f.tile.xy`. Only the prepass shader computes the mapping from the output image to the scene image (push constants `row0`/`row1`, rotated in the viewfinder). A hook needs no `p` for this.

**Values across stages:** A hook sees only its arguments (§2). A later hook may need a value that only an earlier one sees (such as the light `L.xyz` after the `scene.*` hooks, which only `scene.layers` gets). In this case the module additionally hooks into the earlier hook (e.g. `scene.layers`, `reads: [scene.lens_light]`). It remembers the value in a variable `<id>_…` at the top level of `stage.glsl` and passes the value on unchanged there. The later hook reads the variable. This works because `film.frag` computes first `chain_scene` and then `chain_film` per image point (also `neutral_color` at strength ≠ 1 runs afterwards in the same call). Example (trial `probe_soften`: `Y` of the scene light at the image point against the reduced texture `small`):

```glsl
float probe_soften_y = 1.0;  // Y at the image point, set in scene.layers, read in print.color

LensLight probe_soften_scene_layers(LensLight L, vec2 p, vec2 px, int layers) {
    probe_soften_y = L.xyz.y;
    return L;
}

vec3 probe_soften_print_color(vec3 c, vec2 px) {
    float ys = textureLod(probe_soften_small, px / f.mod_probe_soften[0].z / f.mod_probe_soften[1].xy, 0.0).r;
    return c * mix(1.0, ys / max(probe_soften_y, 1e-4), f.mod_probe_soften[0].y);
}
```

For this, the `module.yaml` needs `hooks: {scene.layers: 900, print.color: 900}` and `reads: [scene.lens_light, scene_optics.light]`. A `stage.glsl` never calls `chain_*`. That computes the whole chain a second time per pixel and does not know `p` in the viewfinder. The lab counterpart is in 7.7. A module counts in the module order from its earliest hook. With an additional early hook it therefore moves forward and shifts texture bindings (§8).

### 7.5 `engine.cpp`

The generator checks the functions in the text. A missing `pack_<id>` appears only at linking.

| Function | When | Signature |
|---|---|---|
| `pack_<id>` | with `uniforms` > 0 | `void pack_<id>(const FilmSettings&, const ModuleFrame&, float (*v)[4])`, fills the `vec4`s of the module. `v[0][0]` is on (0 or 1) |
| `bake_from_pack_<id>` | with `bake.engine: true` (required for `bake` without `selectable`) | `bool …(const BakeContext&, const json::Value& values, ModuleBakeOut&, std::string& error)`, §8.1 |
| `bake_<id>_<name>` | per texture with `source: baked` | `bool …(const PreviewTables&, ModuleTextureData&)`. `false` leaves the placeholder bound |
| `make_prepass_<id>` | with `prepass` | `std::unique_ptr<Prepass> …(const vk::Context&, FilmPass&)`, §5 |

The types are in `engine/src/film/module.h` and `engine/src/film/module_bake.h`. Live controls reach `pack_<id>` through the field in `FilmSettings`. Without `legacy` it is called `<id>_<control>`, with `legacy` the `p_field`. For the minimal example:

```cpp
#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_demo(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    v[0][0] = s.demo_amount != 0.0f ? 1.0f : 0.0f;
    v[0][1] = s.demo_amount;
    v[0][2] = 0.0f;
    v[0][3] = 0.0f;
}

}  // namespace nlg::preview
```

Baked textures and baked values for new modules are not accepted on any trial module. Only generator tests cover them, with no date set (§8.3).

### 7.6 `prepass/`

Only with `prepass:`. The rules for the folder are in §5.1, the interface in §5 (`engine/src/film/prepass.h`).

- **Files:** allowed are `.h`, `.cpp`, `.frag`, `.comp`, `.glsl`. Every name begins with the `id` (`<id>.h`, `<id>_src.frag`), because all shaders share one namespace (`shader_<name>_<ext>`, generated header file `<name>_<ext>.h`). `engine.cpp` includes the header file of the class (`#include "prepass/<id>.h"`). With `TileBlurPrepass`, `prepass/` has no `.h`: `engine.cpp` includes the header file of `TileBlurPrepass` (`#include "film/tile_blur_prepass.h"`) and declares `const TileBlurConfig& tile_blur_config_<id>();`.
- **Class:** derived from `Prepass`, name as in `prepass:`, declared in `prepass/*.h`. It reports its image to the module texture with `FilmPass::set_module_texture`. The generator assigns the binding.
- **`scope`:** `global` for an intermediate image of the whole image (halation), `tile` for one per strip with margin. Keep `scope()` of the class and `scope:` of the `module.yaml` equal by hand. The generator checks only that no global prepass reads the texture of a per-strip prepass. A deviating scope without this dependency appears neither in `--check` nor in the lab. Only the device test `prepass_registry_has_all` reports it ("<module>: scope() differs from module.yaml").
- **Margin:** `tile_margin_px` is an upper bound, computed only from tables, pack and `um_per_px`, never from live controls.
- **Chains in the shader:** A prepass shader includes `film_common.glsl` and calls the chains `chain_*` (§2), never a dispatcher. `adjacency_src.frag` thus computes `chain_negative_develop(chain_logh(chain_scene(…)))`. Only a prepass shader calls chains, a `stage.glsl` never (7.4). If the prepass shader calls a chain, `reads` names all module textures that hooks in this chain read: `chain_scene` needs `scene_optics.light`, `chain_logh` additionally `halation.halo`, `chain_negative_develop` additionally `sabattier_film.mackie`. The reads check does not recognize the call. It orders only by what `reads` names. The model is `reads` of `adjacency`.

  **Limit:** The existing prepasses call chains in which hooks of other modules also run:
  - `halation_src` (`chain_scene`, `chain_exposure`)
  - `adjacency_src` (`chain_scene`, `chain_logh`, `chain_negative_develop`)
  - `sabattier_film_src` (`chain_scene`, `chain_logh`)
  - `sabattier_paper_src` (`chain_scene`, `chain_film(…, true)`). For an output that is not paper, `hook_print_color` also runs in it.

  A new module may hook a hook with read access to its own prepass texture into one of these chains. Then the other prepass reads this texture without naming it in `reads`. The order then follows only from the module order. Such hooks are safe only with a global prepass (global prepasses run before all strips). Otherwise the calling prepass must add `reads`. This is manual work outside the module folder (§8.3).
- **Blurring per strip:** For this there is `TileBlurPrepass` (`engine/src/film/tile_blur_prepass.h`). The module sets `prepass: TileBlurPrepass` and `scope: tile`. It writes the source shader `<id>_src.frag` and, in `prepass/<id>.cpp`, the `TileBlurConfig` that `tile_blur_config_<id>()` returns. `make_prepass_<id>` passes it on (model `modules/adjacency`). The helper `tile_blur_margin()` computes the margin `margin_px` of the configuration from the radius in pixels. Differences between modules come as a field in the configuration, never as a query of the `id`.
- **Order:** If a prepass reads the texture of another (`reads: [<module>.<texture>]`), the other runs first. The generator aborts on cycles. `pack_<id>` runs in the viewfinder before `prepare` (§5, item 6). The prepass shader must survive a factor 0 (`max(n, 1)`).
- **Minimal skeleton for a simple global prepass** (one pass, without bands. The trial `probe_soften` ran like this on the device): Required are `enabled()`, `prepare()` (create target, `set_module_texture` with the `ModuleTextureGeometry`), `record()` (one pass into the target) and `destroy_targets()` (release texture, free target, also in the destructor). Optional is everything the halation has for its expensive computation. This includes bands (`split_active`, only for long jobs), `invalidate()` with `stale_`, skipping of viewfinder images (`skip_`) and a second blur pass. The model for the structure is `modules/halation/prepass/halation.cpp`. Only a measurement in the viewfinder shows whether a pass with several `chain_scene` calls per pixel is fast enough there.
- **`enabled()`** depends only on own controls. The field is called `<id>_<control>`: `bool enabled(const FilmSettings& s) const override { return s.<id>_amount > 0.0f; }`.

A global prepass is accepted (Plan 5b, task 9). The per-strip prepass is not accepted on any trial module. Only generator tests cover it, with no date set (§8.3). `enabled()` must return `false` at the defaults of the module (off). It may depend only on own controls or baked values. Otherwise `prepass_registry_has_all` fails (`off == 1`). For a module that is off at the defaults, no device test needs an adjustment.

### 7.7 `lab.py`

The lab computes the same as the shader (§6).

- **Hook functions:** `<stage>_<hook>(value, ctx, u)`, e.g. `print_color(c, ctx, u)`. The form of `value` and `ctx` per hook is in the table in §6. `u` contains the controls of the module without prefix and the image data (`FRAME_KEYS`). If the module is off, the function returns the value unchanged.
- **Tools:** Computation helpers come from `nlglab.modkit` (effect-neutral only: blurring, tables, color spaces, randomness, `pixel_grid`, `require`, `frame_prepass`). Effects that several modules share are in `nlglab.effects.sabattier`, `nlglab.effects.silver` or `nlglab.effects.plate`. Only imports from `ALLOWED_LAB_IMPORTS` are allowed (§6). Other modules are taboo. Their data comes through `reads`.
- **Helper files:** What only this module needs is next to `lab.py`. The module imports it relatively.
- **`scene_op` and `SCENE_OPS`:** A module whose effect `scene_optics` applies to light sources explicitly sets `SCENE_OP = scene_op` with `scene_op(xyz, values, um, f_number)`. The generator turns this into the table `SCENE_OPS` (model `modules/starburst`).
- **Baked values:** `bake` requires `bake_from_pack(ctx, values, out)`, regardless of `engine`. For modules with `plugin:`, `bake_exact(plugin, ctx, m, out)` applies to the exact lab pipeline. `export_film(plugin, ctx)` writes film data (grain).
- **Per-image prepasses:** Everything that depends on the image belongs in `modkit.frame_prepass(u, key, make)`. Otherwise the second run of the strength computes from the gray surface (§6).
- **Values of an earlier stage:** A late hook may need something that only an earlier one sees (e.g. `L["xyz"]` in `scene.layers`). In this case the module additionally hooks into the earlier hook. There it computes `modkit.frame_prepass(u, "<id>", make)` and returns the value unchanged. The later hook calls `frame_prepass(u, "<id>", …)` with the same key and gets the result, also in the gray reference of the strength. `u["scene"]` is the scene before the hooks and exists only in `scene.*` (§6). Counterpart in the engine: 7.4.
- **Parity helper:** `parity_info(case, manifest)` supplies module-dependent additional data of a case.
- **Plugin:** With `plugin:`, the `lab.py` requires `PLUGIN = <class>` with `schema = plugin_schema("<id>")`. A new lab plugin also needs a place in `nlglab.plugins.ORDER` (`lab/nlglab/plugins/__init__.py`). That is manual work in a central file, and no test enforces it (§8.3).

For the minimal example:

```python
def print_color(c, ctx, u):
    a = float(u["amount"])
    if a == 0.0:
        return c
    return (1.0 - a) * c + a * c[..., ::-1]
```

### 7.8 Tests and README

- **`test_<id>.py`** is required (`load_modules` checks the file). Usual are `test_off_is_identity` (off = identity, also via `apply_hook`) and a test of the effect. The model is `modules/vignette/test_vignette.py`. The test calls the reference via the generated registry (`from nlglab.gen import modules as reg`, `reg.apply_hook(...)`).
- **`README.md`** is required and needs the section "## Source and License". It names the source of the method (author and year as far as known) and the sentence "Method implemented independently, no code or text taken over". Without a source it says "Own implementation based on general expertise". If there is a folder `prepass/` without `prepass:`, the README must explain what it is for.

### 7.9 Parity

`parity:` in the `module.yaml` replaces hand lists in `cli.py` and `run_tests.sh` (§4). Required is at least one entry in `cases`, `sets` or `tests`.

| Field | Purpose |
|---|---|
| `cases` | Parity cases engine ↔ lab: `name`, `settings` (live controls under `<module>.<control>`), `frame`, `input`, `when` (`manifest` or `output_kind`), `compare` (`exact` or `stats`. With `compare: stats` a field `stats: {stat, base, tolerance[, ac_tolerance]}`) |
| `sets` | Bake sets for selectable modules: `pack-bake` under `pack_ref/<name>`. Values without whitespace and without `*?[]` |
| `off` | Controls of the module that the cases of other modules switch off (necessary for randomness, e.g. grain) |
| `tests` | Device tests of the module as `TEST(<name>)` in `engine/tests/*.cpp` |
| `second_exposure` | Bool, only with `selectable`: All cases get a second exposure (today only `multi_exposure`) |

This generates `PARITY_CASES`, `PARITY_OFF` and `PARITY_SETS` in `lab/nlglab/gen/modules.py` as well as `engine/tests/gen/module_parity_sets.h` and `module_parity_sets.tsv`. `engine/run_tests.sh` reads the file with the bake sets. The case must show an effect, i.e. visibly differ from the "off" case. The limits are ΔE2000 mean ≤ 0.5 and p95 ≤ 1.0 (§9). For deterministic cases, no device test checks this. `film_shader_matches_lab_preview` measures only ΔE against the lab reference. Only the statistical comparison reports "no effect". The test `test_<id>.py` (7.8) therefore proves the effect and, with `ui: standard`, the device test `film_standard_modules_change_image`. Every parity case also runs in the lab renderer (`tests/test_preview.py`, `test_parity_vectors_for_engine`). An error there (such as an image datum that the hook does not get, §6) appears in the short suite from 7.11.

### 7.10 UI

- **`ui: standard`** (default): The generator creates card and texts from the `module.yaml`. Required are `title` (de, en), `label` for every shown control, `range` and a default (not `null`) for every shown number, `choice_labels` for every choice of an `enum` and `objects` with `label` for every path prefix. `help` is optional, but then in both languages. Non-selectable modules show the card in "Bausteine" (blocks), selectable ones in "Effekte" (effects) (§3.4). The app always shows a selectable own card. The selection happens inside the card (test `ownCardsShowInTheirTab`, see `ui: own`). The standard card does not show color, `vec3` and lists.
- **`ui: own`:** a hand-written card. It can be in the own folder `ui/`: exactly one file `<Pascal(id)>Card.kt`, plus further `.kt` files with the same name beginning. Every file is in the package `app.nlg.modules.<id>`. `core/lookui` builds it as well, and the generated dispatcher `ModuleOwnCards.kt` calls `<Pascal(id)>Card`. The signature of the card, its tags (`modcard_<id>`, `modcard_<id>_<control>`) and the template (`ModuleCards.kt`, `ValueSlider`) are in §3.4. The generator checks package and function names, not the parameter list. An error there appears only in the Kotlin build (`:core:lookui:compileDebugKotlin`). **Texts:** With `ui/`, `title` and the `label` of the controls that the standard card would show are required in de and en. Everything else is optional (then in both languages). The card fetches them through `ModuleStrings` (§3.4). The app test `app.nlg.ModuleCardTest` covers own cards without manual work. `onlyStandardAndOwnCardNodes` allows only nodes of standard cards and of modules from `ModuleOwnCards.ids`. `ownCardsShowInTheirTab` requires `modcard_<id>` exactly once in its own tab ("Bausteine" or "Effekte") and not at all in the other. An own card in `ui/` is accepted (Plan 5b, task 9).
- **Pro switched off in the build (R57):** Both ways show their card only in Pro mode. The build switches Pro off (`UiMode.SWITCH_VISIBLE = false`). A user does not see new cards until then. The visual check needs `UiMode.SWITCH_VISIBLE = true` in a throwaway worktree.
- The existing cards stay in the core (§3.4, R69/R22).

### 7.11 Generating and checking

All commands run in the repo root directory (in a worktree: its root).

```bash
lab/.venv/bin/python lab/tools/gen_modules.py
lab/.venv/bin/python lab/tools/gen_modules.py --check
(cd lab && PYTHONPATH=$PWD .venv/bin/python -m pytest -q --import-mode=importlib ../modules/<id> tests/test_gen_modules.py tests/test_docs_modules.py)
(cd lab && PYTHONPATH=$PWD .venv/bin/python -m pytest -q --import-mode=importlib tests/test_preview.py -k parity_vectors)
```

The last line belongs to the short suite: The parity test of the lab renderer renders every parity case, also that of the new module.

- **Generator:** reports "<n> modules read and checked, 19 files written." `--check` reports "<n> modules, 19 generated files up to date.", exit code 0. Today there are 37 modules. A new module makes 38. An error appears as "Errors in the modules: <message>" on stderr with exit code 1 (item 14). No file is created then.
- **Lab tests:** the own module, the generator tests and the doc tests. Before the commit, run the whole suite: `(cd lab && PYTHONPATH=$PWD .venv/bin/python -m pytest -q --import-mode=importlib tests ../modules)`. `test_faster_than_exact` depends on time. If it fails under parallel load, repeat it alone.
- **Kotlin** (for every module with `ui: standard`, with live controls or with `ui/`, so almost always. Only a pure baking module without card and controls does not need it). For a module with `ui/`, add `:app:assembleDebug`:

  ```bash
  JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" sh ./gradlew :core:engine:testDebugUnitTest :core:presets:testDebugUnitTest :core:media:testDebugUnitTest :core:lookui:testDebugUnitTest :feature:viewfinder:testDebugUnitTest :feature:darkroom:testDebugUnitTest -q
  ```
- **Checking shaders without a device:** The compiler `glslc` from the NDK finds shader errors before a device runs. It does not check whether `pack_<id>` is present at linking:

  ```bash
  ~/Library/Android/sdk/ndk/<version>/shader-tools/darwin-x86_64/glslc -O --target-env=vulkan1.1 \
    -I engine/shaders -I engine/shaders/gen -I modules/<id>/prepass engine/shaders/film.frag -o /dev/null
  ```

  Likewise for every own `.frag` under `modules/<id>/prepass/`.
- **Device tests** only filtered, never the full suite, never `connectedAndroidTest`. The film pass (parity, strips) is under `film_`, which includes the own `parity.tests`. For a module with a prepass use `prepass_registry`, for image equality `golden_pipeline`:

  ```bash
  ANDROID_SERIAL=emulator-5554 NLG_PY=<path>/lab/.venv/bin/python bash engine/run_tests.sh film_ prepass_registry
  ```

  `bash engine/run_tests.sh` runs in the repo root directory. The emulator starts with `-crash-report-mode never` (AGENTS.md):

  ```bash
  ~/Library/Android/sdk/emulator/emulator -avd Medium_Phone_API_37.0 -no-snapshot-save -no-audio -gpu host -crash-report-mode never
  ```

  In a worktree, `lab/keys` is missing. For the run, link the key folder of the main checkout and remove the link again afterwards (otherwise the symlink appears as `?? lab/keys` in `git status`):

  ```bash
  ln -s <path to the key folder> lab/keys
  rm lab/keys
  ```

  App tests run through `am instrument`. Whoever started them from a throwaway worktree then reinstalls `:app:installDebug :app:installDebugAndroidTest` in the main worktree. Otherwise app and test APK of the trial stay on the emulator. For `app.nlg.ModuleCardTest`:

  ```bash
  JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" sh ./gradlew :app:installDebug :app:installDebugAndroidTest
  adb -s emulator-5554 shell am instrument -w -e class app.nlg.ModuleCardTest de.mb.nlg.dev.test/androidx.test.runner.AndroidJUnitRunner
  adb -s emulator-5554 shell am force-stop de.mb.nlg.dev
  ```
- **Fingerprint of the lab outputs** (`lab/tools/lab_output_digest.py`): only for changes to existing modules. Write a reference beforehand (`--write <file>`), afterwards `--compare <file>`. Without deviation the change is invisible to the device tests. A new module does not need it, unless it changes outputs of existing modules.
- **Image equality:** Golden images stay the same as long as the new module is off at its default (§9).

### 7.12 Done when …

`git status` shows only files under `modules/<id>/` and the generated files, i.e. exactly those that `generated_paths()` in `lab/tools/gen_modules.py` returns (currently 19). All checks from 7.11 are green. The generated files belong in the same commit as the module.

```generated-paths
engine/src/film/film_settings_fields.h
engine/include/nlg/gen/film_settings_fields.inc
engine/src/film/gen/film_settings_params.inc
engine/src/film/gen/module_ids.h
engine/src/film/gen/module_uniforms.h
engine/src/film/gen/module_registry.cpp
engine/shaders/gen/module_uniforms.glsl
engine/shaders/gen/module_decls.glsl
engine/shaders/gen/module_hooks.glsl
lab/nlglab/gen/modules.py
core/presets/src/main/kotlin/app/nlg/core/presets/gen/ModuleCatalog.kt
core/engine/src/main/kotlin/app/nlg/core/engine/gen/FilmSettingFields.kt
core/engine/src/main/kotlin/app/nlg/core/engine/gen/ModuleInputs.kt
core/lookui/src/main/res/values/module_strings.xml
core/lookui/src/main/res/values-de/module_strings.xml
core/lookui/src/main/kotlin/app/nlg/core/lookui/gen/ModuleStrings.kt
core/lookui/src/main/kotlin/app/nlg/core/lookui/gen/ModuleOwnCards.kt
engine/tests/gen/module_parity_sets.h
engine/tests/gen/module_parity_sets.tsv
```

Not every file changes with every module. A module without `inputs` does not change `ModuleInputs.kt`, one without a card in `ui/` does not change `ModuleOwnCards.kt`. If you have to change another file by hand, that is a finding (item 13). The limits in §8.3 are the exception (`nlglab.plugins.ORDER` for a new lab plugin, `creative.json` for variants of a selectable module). This also applies to the numbers on the texture budget in §5.2, §7.1 and §8. They describe the state without a new module. A new module does not update them.

### 7.13 For AI agents

Work in this order. Each step names the command and the expected result.

1. **Starting point:** `git status --short`. Expected: no foreign changes in the working tree. Otherwise do not touch anything that is not part of the task. In a worktree, `lab/.venv` is a symlink to the main checkout. That is intended.
2. **Copy the template** (7.2) to `modules/<id>/` and change all names to the new `id`.
3. **Write the files** in the order `module.yaml`, `stage.glsl`, `engine.cpp`, `prepass/`, `lab.py`, `test_<id>.py`, `README.md`, `ui/` (7.3 to 7.10).
4. **Generate:** `lab/.venv/bin/python lab/tools/gen_modules.py` (in the repo root directory). Expected: "<n> modules read and checked, 19 files written." (<n> is the number of modules). On an error, read item 14 and change the file in the module folder.
5. **Check:** `lab/.venv/bin/python lab/tools/gen_modules.py --check`. Expected: "<n> modules, 19 generated files up to date."
6. **Lab tests:** the command from 7.11. Expected: all green.
7. **Kotlin** (if touched): Gradle command from 7.11. Expected: without errors.
8. **Device tests** filtered (7.11). Expected: green. Afterwards close the app: `adb -s emulator-5554 shell am force-stop de.mb.nlg.dev` (on the Pixel the command from AGENTS.md).
9. **Check the result:** Remove a symlink `lab/keys` from step 8 beforehand (`rm lab/keys`), otherwise it appears as `?? lab/keys`. Then `git status --short`. Expected: only `modules/<id>/**` and files from 7.12.

**Stop rules:**

- If a file outside the module folder and outside the generated files must change by hand, that is a finding and not the way. Stop and report what is missing and why.
- Never change generated files by hand. The generator alone creates them.
- A red test that does not belong to the module is a finding. Stop and report, do not work around it.
- Do not guess at a message of the generator that is missing in item 14. Stop and report the wording.
- Never `connectedAndroidTest`: It uninstalls the app together with the photos. Device tests only filtered, never the full suite.
- Close the app after every device work (AGENTS.md). Start it only through `am start -n de.mb.nlg.dev/app.nlg.MainActivity`, no `monkey`.
- No third-party libraries. Use only public-domain works and licenses according to AGENTS.md (MIT, BSD, Apache, ISC and similar, CC0 and CC BY with attribution). Do not use CC licenses with NC or ND, manufacturer data sheets and data of unclear origin. Implement methods from papers only yourself, without text, figure or code, and name the source (docs/39).
- Do not reintroduce the functions with an open patent situation from AGENTS.md, not even in the lab.
- Do only what was asked: no fixes to other modules, no refactoring on the side.

### 7.14 Common generator messages

All begin on stderr with "Errors in the modules: " and usually name file and field. The format is "<path>: Field '<field>': <text>". The texts come from `lab/nlglab/modules_schema.py` and `lab/tools/gen_modules.py` (collected via `grep -n "ModuleError(" lab/nlglab/modules_schema.py lab/tools/gen_modules.py`, plus `_fail` in `modules_schema.py`). `<…>` stands for the inserted value.

| Message | Cause | Remedy |
|---|---|---|
| `Field 'id': '<id>' must equal the folder name '<dir>'.` | `id` differs from the folder | make one match the other |
| `Field 'id': '<id>' is a keyword or reserved name in C++, GLSL or Kotlin …` | `id` is reserved or contains `__` | choose another name, rename the folder |
| `Field '<field>': unknown key. Possible: …` | typo or the field does not exist | check the spelling against §3.1 |
| `required file <path> is missing (module <id>).` | `lab.py`, `test_<id>.py` or `README.md` is missing | create the file |
| `section "## Source and License" is missing (required, module <id>).` | README without the section | create the section (7.8) |
| `Field 'hooks.<hook>': unknown hook '<hook>' in module <id>. Possible: …` | hook name wrong | take the name from the table in §2 |
| `Field 'hooks.<hook>': order <n> is already taken in the hook by module <id>.` | `order` duplicate in the same hook | choose a free `order` |
| `file <path>/stage.glsl is missing (module <id> has hooks).` | hooks without `stage.glsl` | create `stage.glsl` |
| `<path>/stage.glsl: function <fn> for hook <hook> is missing (module <id>).` | function name differs from `<id>_<stage>_<hook>` | set the name according to 7.4 |
| `Field 'uniforms': module <id> has hooks and needs at least 1 vec4 (x = on).` | `uniforms: 0` with hooks | `uniforms` ≥ 1 |
| `Field 'uniforms': file <path>/engine.cpp with pack_<id> is missing.` | no `engine.cpp` | create the file with `pack_<id>` |
| `'<name>' at the top level must start with <id>_ or <ID>_ …` | name in `stage.glsl` without prefix | set the prefix `<id>_` |
| `'<pattern>' needs reads: [<name>] in module.yaml (module <id>).` | `stage.glsl` uses something from the core | enter the read name in `reads` |
| `f.<name> belongs to module <x> and needs reads: [<x>] (module <id>).` | uniform of another module read | add `reads: [<x>]`, the other module must run earlier |
| `Field 'reads': module <id> reads module <x>, which only runs afterwards (reading from the future, Spec §5.6).` | `order` or hook of the module being read is later | change `order` or do not read |
| `Field 'params.<control>.default': <v> is outside <min> … <max>.` | default outside `range` | change default or range |
| `Field 'params.<control>.pack': required for art: baked (pack: {path: <path in the plugin>}).` | baked value without a location in the pack | enter `pack.path` |
| `Field 'plugin': required for selectable: true (module <id>).` | selectable without a plugin | add `plugin` (likewise `creative_role`, `bake`, `variants`) |
| `Field 'scope': required for prepass (module <id>). Possible: global, tile` | prepass without scope | set `scope` (7.6) |
| `Field 'prepass': file <path>/engine.cpp with make_prepass_<id> is missing.` | factory missing | create `make_prepass_<id>` in `engine.cpp` |
| `<engine.cpp>: function make_prepass_<id> for the prepass is missing (module <id>).` | `engine.cpp` does not have the factory | create `make_prepass_<id>` |
| `<engine.cpp>: class <K> from field 'prepass' does not occur (module <id>).` | `engine.cpp` does not name the class | include the class and create it in the factory |
| `Field 'prepass': class <K> is not declared in <dir>/*.h (class <K>) and is not in SHARED_PREPASS_CLASSES (module <id>).` | class missing in `prepass/*.h` | declare the class or use `TileBlurPrepass` |
| `<file>: file name must start with the module id (<id><ext> or <id>_<name><ext>); all shaders share one namespace` | file in `prepass/` without prefix | rename (7.6) |
| `Field 'reads': prepass <id> (global) reads <module>.<texture> of a per-strip prepass.` | global prepass reads a per-strip texture | set own `scope: tile` or do not read the texture |
| `texture budget exceeded: <n> textures (10 in the core plus <k> in modules), 19 allowed.` | too many module textures | merge or drop textures |
| `Field 'textures': no free texture slot left for <id>.<name> (only bindings … are free).` | all module slots taken | see §8, texture limit |
| `function bake_<id>_<name> for the baked texture <name> is missing (module <id>).` | `source: baked` without a bake function | create it in `engine.cpp` |
| `function bake_from_pack_<id> is missing (field 'bake.engine' is true, module <id>).` | `bake.engine: true` without the function | create it in `engine.cpp` |
| `Field 'bake.engine': required true for site: <s> without selectable (module <id>): …` | non-selectable module with `bake`, but `engine: false` | set `engine: true` and write the function |
| `<path>/lab.py: function <fn> for hook <hook> is missing (module <id>).` | reference in the lab missing or misnamed | create `<stage>_<hook>` in `lab.py` |
| `<path>/lab.py: function bake_from_pack is missing (field 'bake', module <id>).` | `bake` without a lab function | create `bake_from_pack(ctx, values, out)` |
| `<file>:<line>: import '<text>' not allowed (module <id>): <reason>.` | import from a forbidden place | use a computation helper from `nlglab.modkit` or a helper file in the folder (7.7) |
| `Field 'parity': required: at least one entry in cases, sets or tests (Spec §5.8, module <id>).` | `parity` missing | enter a case, set or test (7.9) |
| `Field 'parity.tests': TEST(<name>) is in no file engine/tests/*.cpp (module <id>).` | the device test does not exist | write `TEST(<name>)` or delete the entry |
| `Field 'ui': folder <path> (ui/) needs ui: own, got ui: <x> (module <id>).` | `ui/` with `standard` | `ui: own` or remove `ui/` |
| `<path>/ui/<name>Card.kt is missing: ui/ needs exactly the card <name>Card.kt (module <id>).` | card is named differently | create `<Pascal(id)>Card.kt` |
| `<file>: expected package app.nlg.modules.<id> (module <id>).` | wrong package in a file of `ui/` | change the package line |
| `Field '<field>': ui: standard needs texts in de, en, <language> is missing (module <id>).` | `title`, `label` or `help` in only one language | give both languages |
| `Stale generated files (run gen_modules.py without --check):` | only with `--check`: files do not match `modules/` | run the generator without `--check`, check in the files |

## 8. Limits

Final state after Plan 5b. §8.3 lists with the reason what deliberately remains open.

- **Module `core`** (`modules/core/module.yaml`, until Plan 4a `_legacy`, `stage: core`, no hooks): carries the core controls `core.ev`, `core.push`, `core.contrast`, `core.brightness_ev`, `core.filtration_cc_0` … `_2`, `core.printer_points_0` … `_2`, `core.shadows` and `core.strength` as well as, as the only core baked value, `core.reciprocity_amount` (`art: baked`, `pack: {plugin: reciprocity, path: amount}`). If a control moves into a module, its entry moves there together with its `legacy` data. The test `test_core_holds_core_params_only` pins down that `core` has exactly these controls.
- **Control table:** `NLG_FILM_SETTINGS_FIELDS` (56 entries at the start of Plan 4b, every new live control adds one) comes from the modules (§4). There is neither `legacy.index` nor a rule "new controls only at the end". The layout of `nlg_film_settings` and the JNI array follow the order of the table. The file and recipe names are `<module>.<control>` (docs/09 §2) and do not depend on the place in the table. The Kotlin side checks the order when loading the library (`FilmSettingFields.verifyNative`).
- **Core plugins stay core (R47):** The plugins of the film model (`CORE_PLUGINS`, 11 of them) stay core with their own schema. Spec §5.1 ("The core is not a module") takes precedence over §2 ("one parameter system"). The recipe fields `core.filters` (filter IDs from `creative.json`), `core.film_aging` (aging) and `core.cross_process` stay core, because on the device they change the core tables A and D (§8.3). The lab modules of the same names (`filter`, `film_aging`, `cross_process`, all `lab_only`) get no second recipe names. Since Plan 5a, task 7, the other lab plugins are modules with `lab_only` (§3.5). Core plugins remain only the 11 from `CORE_PLUGINS`.
- **Texture limit 19:** The film shader uses at most 19 textures (`TEXTURE_BUDGET`), of which 10 in the core (`CORE_TEXTURES`: `scene_tex`, the bindings 1 … 5, 8 … 10 and the depth map at 18, §5.3). The repository has 9 module textures, so 19 of 19. The nine module textures fill all nine module slots (`MODULE_TEXTURE_SLOTS`: set 1, bindings 6, 7, 11, 12, 13, 14, 15, 16 and 17). Binding 18 used to be a module slot. It is now the core depth map. There is no free module slot any more. A new module texture needs a larger budget or merged textures. Otherwise the generator aborts with "texture budget exceeded". 12 and 17 used to carry the adjacency effects and the Mackie lines. 13, 14 and 15 used to carry the table A with graduated filter, the light leak and the dodging. The generator assigns them in module order. The following assignment is a snapshot:

| Binding | Module texture | Binding | Module texture |
|---|---|---|---|
| 6 | `scene_optics.light` | 13 | `halation.halo` |
| 7 | `graduated.a_lut` (3D) | 14 | `sabattier_film.mackie` |
| 11 | `multi_exposure.sum` | 15 | `adjacency.blurred` |
| 12 | `light_leak.leak` | 16 | `dodge.ev` (r16f) |
| 17 | `sabattier_paper.mackie` | 18 | core: `depth_map` |

The Mackie lines need two textures instead of one, because film and paper are separate modules. A binding is therefore not a fixed name of a module. It can shift with every new module. A module counts from its earliest hook. A module with a texture and a hook before `exposure.logh` moves ahead of the others (in the trial `probe_soften`, `halation.halo` moved from 13 to 14, and the order of the prepasses changed). Lab tests therefore do not expect binding and order to be fixed. `test_halation_module_in_repo`, `test_scene_optics_module_in_repo` and `test_prepass_scope_emitted` read them from the generator. In `kTextureNames` (`film_pass.cpp`), exactly these bindings are `nullptr` (binding 18 is named "depth"). A `static_assert` and the generator check this (a module slot on an occupied core binding aborts). The depth map gets a 1×1 placeholder with the value −1 until `set_scene_depth` binds a map. Only a module texture beyond the nine slots makes the generator abort with "texture budget exceeded" or "no free texture slot left".
- **Baked textures (`source: baked`):** `FilmPass::create` calls `bake_<id>_<name>(tables, data)` from `engine.cpp` and uploads the result (`bound = true`). If the function returns `false` (table missing), the placeholder stays bound. Users: `graduated` (table `a_lut_grad`), `light_leak` (table `leak`) and `dodge` (table `print_ev`). More room comes only from merging textures (Spec §5.5, Plan 2). Vulkan guarantees 16. Because of MoltenVK there is only one sampler (`film_smp`).
- **Externally supplied textures (`source: external`):** A caller outside `FilmExtras` computes the texture and binds it with `FilmPass::set_module_texture` (`VK_NULL_HANDLE` releases it: placeholder, `bound = false`). First user: `multi_exposure`. `MultiExposure` (`modules/multi_exposure/prepass/multi_exposure.h`, before Plan 5b in `film/optics.h`) lives across film changes and can go one step back. For this reason it is not a prepass. It binds texture and count with `bind_multi_exposure(film, view, count, rebind)`. `rebind` no longer has a default. `view = VK_NULL_HANDLE` with `rebind` releases the texture. `MultiExposure::prepare` does this directly before it destroys its target. It binds the texture only if film, target or view changed since this instance last bound (flag in `MultiExposure`). In this way the viewfinder does not rewrite a set that a running image still uses.
- **Inputs and intermediate state:** `FilmPass::set_module_inputs(module, input, v, n)` sets the named input `input` in `ModuleFrame::inputs` (per module `kModuleInputCount` = 16 values, name, position and size are in `module_input_table`). It returns `false` and writes a log entry if the module or the input is unknown, or if `n` is not the size of the input (also with `v` = null). `FilmPass::set_module_inputs` is internal and also sets inputs with `set_by: engine`. `ModuleInputStore::set` (viewfinder, development space, C API, JNI) rejects these with "set_module_inputs: <module>.<input>: set by the engine itself". The generator rejects input names `size` and `*_size`. For this reason the image size of the multiple exposure is called `image_px`. `ModuleFrame::caches` holds an intermediate state per module (`key`, `data`, the lateral chromatic aberration stores distributions and viewfinder samples there with the lens type as `key`). `create()` clears both and sets the defaults of the `inputs` (`module_input_table`). There, `NaN` (EV) and the identity (matrix) mean "not set". `pack_multi_exposure` derives from them whether the weighting is set (both EV finite) and the position is on (not identity, invertible). The inputs exist by name in `FilmPass`, `Viewfinder`, `DarkroomSession` and the C API (`nlg_viewfinder_set_module_inputs`, `nlg_darkroom_set_module_inputs`) and in Kotlin through `ModuleInputs`. Callers need not know any flags. The facades `FilmPass::set_multi_balance`/`set_multi_transform`, `DarkroomSession::set_multi` and `nlg_darkroom_set_multi` no longer exist. The `ModuleInputStore` (`film_pass.h`) remembers the set inputs across a film change.
- **Prepasses since Plan 2a, task 7:** `scene_optics` (class `SceneOptics`: light sources, bloom and viewfinder bokeh, hook `scene.source`) is the first prepass, the halation the second. The halation reads `scene_optics.light` (`reads`), because `halation_src` exposes the scene light after the light sources. `prepass_table` therefore orders the prepasses topologically by `reads`. The viewfinder bokeh is not a module of its own but part of `SceneOptics`. `FilmExtras::set_view_bokeh` is the only special case. Since Plan 2b, task 3, the Mackie lines (`sabattier_film`, `sabattier_paper`) and the adjacency effects (`adjacency`) also compute as prepasses (class `Adjacency`, since Plan 5b, task 4 `TileBlurPrepass`, scope per strip). Their `reads` on module textures give `scene_optics → halation → sabattier_film → adjacency → sabattier_paper`. The Mackie lines of the film go into the adjacency effects. The adjacency effects go into the Mackie lines of the paper. The former special case in `FilmExtras::record_tile` is gone. `FilmExtras::tile_margin` is the sum of the `tile_margin_px` plus 2 pixels reserve. The adjacency effects report their margin even at control 0. `record_global` records all global prepasses before all strips. If a prepass with `scope()` Global reads the texture of a prepass with per-strip scope, that is an error. `FilmExtras` checks this on creation (`check_prepass_scopes` with the generated table `prepass_reads`, log, `assert`, `prepare` returns `false`, device test `prepass_registry_global_before_tile`).
- **Hooks:** The generator creates all 13 hooks from §2. Shader and lab call all of them at their place (§2, §6). Today all 13 are occupied: `scene.source`, `scene.light`, `scene.layers`, `exposure.light`, `exposure.model`, `exposure.sum`, `exposure.logh`, `negative.develop`, `negative.density`, `print.ev`, `print.paper`, `print.color` and `aging.color`.
- **Effect of the fields:** `level`, `label` and `help` are effective since Plan 4b (standard card, texts from `module_strings.xml`, `level` for the "Experte" (expert) switch, §3.4). `selectable` is effective since Plan 3 when baking (selection, §8.2). `art` is effective since Plan 3: Only controls with `art: live` go into `PARAMS`, `DEFAULTS`, `CORE_SETTINGS` (lab) and `set_module_param` (engine). `viewfinder` acts through the viewfinder approximation in the dispatcher (§2), `without_hq` through `preview::without_hq`. `viewfinder_set` is effective since Plan 2b, task 7 through `preview::viewfinder_settings` in the viewfinder (lambda `shown_of` in `Viewfinder::frame`, the grain is off there through `viewfinder_set: {strength: 0}` in `modules/grain/module.yaml`). The selection without a variant is effective since Plan 4b (§8.2).
- **UI and recipes:** The cards of the existing modules are unchanged (`ui: own`, `ParamLabels.kt`, resources, pack keys and schema stay). New modules get a standard card (§3.4). Baked values of new, non-selectable modules do not appear on it. They are in `film.json`, and a new pack needs the signing key that contributors do not have. A module with lists (`kind: list`) needs `items` in the `module.yaml` (§3.1) and `ui: own`. Engine, lab and Kotlin check the lists from this schema. Recipes, own and shared presets are format 3 with names `<module>.<control>` (docs/09 §2). `RecipeV1` reads older files once. Internally, `Adjustments.values`/`moduleValues` with `<plugin>.<path>` keys and `Adjustments.modules` with variant IDs remain. The code creates the names at the file boundary (`LookFile`, `RecipeSettings`).
- **New modules and frozen references:** Frozen references (the parity cases and bake sets from the copy of the plan state, the plugin registry and schemas, the registry lists) apply only to the modules from the start of the plan. The tests compare them exactly. For new modules the tests check only the form. The tests are supersets (for example `>= 25` variants). The frozen parity cases therefore do not break with a new module.
- **History of Plans 4 and 5 (final state):**
  - Plan 4a (done): recipe format `nlg.recipe/3` with the names `<module>.<control>`. Catalog and ranges come from the `module.yaml`. Kotlin table and struct fields come from the generator. Named inputs replace the facades. `moduleValues` have all kinds (R46). Core plugins stay core (R47).
  - Plan 4b (done): standard card of the UI including texts (`ui`, `title`, `choice_labels`, `objects`), selection without a variant, `without_hq`/`viewfinder_set` without `legacy`, `set_by: engine` for inputs. `level`, `label` and `help` take effect. Color controls, lists and live controls of selectable modules on the standard card and the conversion of the old cards are still open (§8.3).
  - Plan 5a: Task 4 removed the lab aliases (`ALIASES`, `render(…, grain=0)`). Only names remain, with `RETIRED_NAMES` for error messages. They affected no file. The remaining lab plugins become modules.
  - Plan 5: The prepass shaders read module uniforms directly. Since Plan 5b they are in the module folders (`multi_exposure_src`, `halation_src`, `scene_optics_src`, `adjacency_src`, `sabattier_film_src`, `sabattier_paper_src`). The same applies to the lab helpers `scene_op` and `diffraction_op` (since Plan 5a, task 3 in `modules/scene_optics/lab.py`). The manifest keys `graduated`, `lightLeak`, `multiExposure`, `sabattier` and `dodgeBurn` no longer exist: Loading aborts with "stale manifest, rebake". `sceneOptics` remains as an input of `scene_optics`. Front filters, aging and cross processing from `creative.json` stay core, because they change the core tables A and D.
  - Viewfinder approximation of the lateral chromatic aberration: still in `exposure_layers` in the core, together with `LensLight.ca_w`/`layer` as a core protocol between `scene.layers` and the exposure. This deliberately stays in the core (reason in §8.3).
  - Sabattier: `film_out(…, paper_density_only)` remains as a core chain. It returns the paper density before `print.paper` and knows no module. Plan 5b, task 4 dropped the choice of the kind through `f.mod_sabattier_paper[0].x` (`mackie_src.frag` is split into `sabattier_film_src.frag` and `sabattier_paper_src.frag`).
  - `no_grain` in `engine/src/develop/develop.cpp` (`DarkroomSession::prepare_render` and the development per job) no longer sets `s.grain`, but calls `set_module_param(s, "grain.strength", 0)` (test `darkroom_no_grain_by_name`).
  - Lab: the sandwich is the module `sandwich` since Plan 5a, task 7 (`lab_only`, `lab_hook: negative.second`, §3.5). The renderer calls it through `apply_lab_hook`.
  - Since Plan 5a, task 6, the generator creates the parity hand lists from the modules (`parity:`). Since Plan 5b, task 2, the final-state tests with fixed module lists (`test_budget_after_plan2`, `prepass_registry_has_all`) check only subsets or subsequences. A new module does not break them, except the count `active_stages`, which presupposes that a new prepass is off at the defaults (§7.6).
  - Grain parity for the film "Standard" (neutral output) applies since Plan 5a, task 8 (R40). The parity case `grain` applies in all output kinds. Since Plan 5b, task 5 (R67, R74), the lab rounds neither `log_h` after `exposure.sum` nor the density after `negative.second` to fp16. It thus computes in full precision like the engine. The halation also no longer rounds since R75. Only the sandwich deliberately keeps rounding, because it is `lab_only` and has no counterpart in the engine. `PreviewRenderer._round_density` and the grain-free storage are gone. `test_grain_neutral_mean_per_patch` checks the mean offset per color patch absolutely with at most 0.2 standard deviations. The engine itself is at about 0.13 (the nonlinear output shifts the mean, the lab measures 0.132). The earlier rounding shifted it by up to 1.3. Since the fix wave, the lab preview of the black-and-white grain computes with the factor 1/√3, like `pack_grain` in the engine.
  - `cam_corr` (camera calibration, `film_common.glsl`) stays in the core: It adjusts the input of the camera to the scene before any stage computes. Thus it belongs to the input, not to a film stage.
  - Deliberately remains as a special case: The viewfinder bokeh is not a module (`FilmExtras::set_view_bokeh` with `module_id() == "scene_optics"`). The texture of the multiple exposure comes from the caller (`Viewfinder` and `OffscreenRenderer` hold `MultiExposure` from `modules/multi_exposure/prepass/`, `source: external`). The include from the core is one of the two allowed exceptions (`CORE_MODULE_INCLUDES` in `lab/tests/test_gen_modules.py`).
- **`off_when` is deliberately not implemented:** Spec §5.2 provided a field `off_when`. It is missing because on and off of a module run through the value in `pack_<id>`.
- **`px` is float64 in the lab:** `pixel_grid` returns `px` (pixel center) in double precision. The engine computes in float32. In the lab this costs memory for large images. It is noted as a follow-up item (carry-over from Plan 1).

### 8.1 Bake sequence of the modules (Plan 3)

Modules with `bake:` bake in `Pack::bake` (lab: `bake_from_pack` in `pack_bake.py`) via a dispatcher. Code: `engine/src/film/module_bake.h/.cpp`, lab: `lab/nlglab/module_bake.py`.

- **`BakeContext`:** `Pack::bake` gives the modules these data:
  - `film`, `output`, `pair` and `kind`
  - width, height and µm per pixel
  - the exposure quantities (`h_white`, `h_mid_box`, aperture, time)
  - the layer weights
  - the helpers for table A (`bake_a`, `layer_light`)
  - the base and output arrays
  - what the bake produced so far (`so_far`, read-only)
- **Bake sites** (order according to the code):
  - `exposure`: in `Pack::bake` (`engine/src/film/pack.cpp`) after `h_white`/`h_mid_box` and the construction of the `BakeContext`, before the reciprocity. Lab: `bake_from_pack` in `lab/nlglab/pack_bake.py` after the block `exposure` of the manifest, likewise before `reciprocity`.
  - `film`: after the development data (`push_table`, in the lab after `m["develop"]` with `pushTable`), before the aging.
  - `output`: in the engine after the branch of the output kind (neutral, scan, projection, print, paper), before storing `b_lut`. In the lab after `arrays["b_lut"]`, before `amountMax`. The dodging `dodge` is also a module at this place.
  - There is no `apply_output` in the lab anymore. The three sites are all in `bake_from_pack` (`pack_bake.py`).
- **`ModuleBakeOut`:** The module writes only what `bake.out` and `bake.writes` declare. `set` stores values in `PreviewTables::modules[kModule_<id>].values`, `put_table` writes a table as fp16, `scene_ops` appends the light sources in recipe order. An unknown name or a wrong length is an error with module and name.
- **Manifest:** The optional block `"modules"` (`{"<id>": {"selected": …, "values": {…}}}`) is in `PreviewTables::modules`. `tables.cpp` reads it generically through `module_bake_table` (`read_modules_block`). An unknown module, an unknown name or a wrong length aborts. `tables.cpp` rejects old manifest keys (`graduated`, `lightLeak`, `multiExposure`, `sabattier`, `dodgeBurn` and, since Plan 5b, `halation`, `adjacency`, `grain`) with "Manifest: <key>: stale manifest, rebake".
- **`resolve_selection`:** It resolves `options.modules` in recipe order (entry in `creative.json`, `moduleValues` with the prefix `plugin`, the module is determined through `plugin`). Every block is a module with `bake`. There are no old branches in `Pack::bake` anymore. Block values (R46) can carry any kind: number, bool, text (`enum`), list (brush strokes) and point paths (`light-leak.attenuation.green`). The value must match the kind of the value in the variant (number ↔ number, bool ↔ bool or number, text ↔ text, list ↔ list). A key without a dot or without a leaf at the path is an error in engine and lab. Engine and lab resolve the same way (tests `pack_module_values_all_kinds_match_lab`, `pack_bake_dodge_strokes_from_recipe_matches_lab`, `test_module_values_rejects_bad_keys_and_types`). Rules:
  - At `film` and `output`, the **first variant** of a module wins (like `find_mod`). At `exposure`, every entry counts, the last one overwrites the baked values.
  - With `exclusive`, the **later bake site** wins, with the same site the later entry (Sabattier on film and paper yields only the paper).
- **`bake_modules`:** At the site it first calls all non-selectable modules with `bake` (table order, values `null` in the engine, `{}` in the lab, as in §3.3). Then it calls the chosen modules of the selection in recipe order. It sets `selected` and calls `bake_from_pack_<id>` (if `engine: true`). A non-selectable module without data resets `ModuleBakeOut::clear` (lab: `BakeOut.clear`). Film data in the module channel (Plan 5b, task 1): Halation, adjacency effects and grain have `bake: {site: film, engine: true}` and read their section from `film.json` through `BakeContext::film` (lab `ctx.film`). Their results are in `PreviewTables::modules` and in the manifest block `modules`, no longer in own fields of `PreviewTables`.

### 8.2 Selectable modules (Plan 3)

Ten modules are selectable (`SELECTABLE` in `lab/nlglab/gen/modules.py`, a dict module ID → `bool` over all modules except `core`, bake site from `BAKE_SITE`): `graduated`, `light_leak`, `multi_exposure`, `glow`, `diffusion` and `veil` at `exposure`, `sabattier_film` at `film`, `sabattier_paper`, `toning` and `dodge` at `output`. `toning`, `glow`, `diffusion` and `veil` are pure baking modules: without `stage.glsl`, without uniforms and textures. They act only through their baked values: `glow`, `diffusion` and `veil` through light sources in `scene_ops`, `toning` through the paper.

- **Variants:** They are in `creative.json` (block `modules`, 25 entries with `id`, `ref`, `name`, `plugin`, `module`, `role`, `values`, `dataStatus`). The engine finds the module through `plugin` → `module_bake_table` and checks `module` against it. On a mismatch it reports "Block X: module Y does not match plugin Z".
- **`exclusive`:** The group `sabattier` holds `sabattier_film` and `sabattier_paper`. The rule from §8.1 applies (later bake site wins).
- **Recipe order:** At `film` and `output`, the first variant of a module wins. At `exposure`, every entry counts: `glow`, `diffusion` and `veil` append their light sources to `scene_ops`, with `graduated`, `light_leak` and `multi_exposure` the last entry takes effect. Lab and engine use the same rule (`resolve_selection`).
- **Selection without a variant (Plan 4b):** An entry in `Adjustments.modules` is a variant ID or a module ID (the two never overlap, §3.2). For a module ID, the engine inserts the default values of the module (`ModuleBakeInfo::defaults`, in the lab `MODULE_DEFAULTS`). For a non-selectable module, the message is "Module <id> is not selectable". Format 3 writes the module into `modules` without an entry in `variants` (`LookFile`). The adjustment JSON to the engine keeps its form (list of strings). Variants of a new module exist only with a new pack. Without them the module remains selectable anyway.
- **Off by default:** A block takes effect only when the recipe (`modules` and `variants`, format 3) names it.
- **`schema.json` format 2:** The field `formatVersion` is 2. Plugins that belong to a module carry `module` instead of `params` and refer to the block `modules` (per module `plugin` and `params`, all controls with `pack`, in the order of the `module.yaml`). A selectable module in the chain of a film or an output is an error on export (`export_schema` in `lab/nlglab/pack_adjust.py`).

### 8.3 Open items

| Item | State | Reason |
|---|---|---|
| Viewfinder measurement R16 | Done on 2026-12-01, passed. On the Pixel, the final state 96f066cc has fps 16.08 (initial state 76f8ee40: 15.58) and GPU film 5.62 ms (5.65 ms). All differences are within 5%. | Shader variants for viewfinder and photo (Spec §5.7) are not needed. The numbers are in `docs/superpowers/plans/2026-11-29-baseline.md`. |
| Old cards stay in the core (R69, R22) | Modules with `ui: own` without `ui/` keep their card in `core/lookui`. The path through `ui/` applies only to new modules. This deviates from Spec §5.9 (noted there with a date). | The old cards often bundle several modules (e.g. `LookCard`). A move is a project of its own with UI acceptance. The decision lies with the user. |
| Pro switched off in the build (R57) | Standard cards and cards from `ui/` are invisible to users (`UiMode.SWITCH_VISIBLE = false`). | Product decision of the user. The visual check works only with `SWITCH_VISIBLE = true` in a throwaway worktree. |
| Origin of the data of `irradiation` (R66) | `modules/irradiation/module.yaml` calls the core widths "fitted to the MTF of the data sheet". | AGENTS.md forbids manufacturer data sheets. Clarify the origin before a release as open source. The README of the module lists it as open. |
| Remainder at `lamp_halation` (R76) | After the lab dropped the fp16 rounding (Plan 5b, task 5), the parity value of the case for the film `standard` is at ΔE2000 mean 0.045 (before: 0.019). A smaller remainder stays for `teal100` and `warm400`. | Far below the limit 0.5. Nobody measured the cause. A possible cause is the fp16 scene input of the engine at bright lamp pixels. |
| Configuration cache with `ui/` | `core/lookui/build.gradle.kts` computes the source folders `modules/*/ui` while configuring through `listFiles()`. | If the Gradle configuration cache is switched on, check whether it detects a newly created `ui/` folder (§3.4). |
| Sandwich deliberately rounds to fp16 | The lab module `sandwich` keeps rounding. | It is `lab_only` and has no counterpart in the engine. Plan 5b, task 5 dropped the other roundings of the lab. |
| Color controls on the standard card (R52) | There is no control for `kind: vec3` and `color`. The recipe preserves the value. | Only when needed. |
| A global prepass, a texture from the prepass and an own card in `ui/` | Accepted (Plan 5b, task 9) on the trial module `probe_soften`, not checked in. The measured values are in `docs/superpowers/plans/2026-11-29-baseline.md`. | The trial confirmed and supplemented the guide (7.4, 7.6, 7.10, 7.11). |
| Selectable modules, lists, baked textures, baked values, per-strip prepass | Described in §7, not accepted on any trial module. Only generator tests cover them. No date set. | The acceptance in task 9 was limited to a global prepass, a texture from the prepass and an own card (§7). |
| Variants of a new selectable module | Need an entry in `core/presets/src/main/assets/packs/creative.json`. The tests `test_variants_match_creative_presets` and `test_catalog_pack_keys_match_schema` require it. A new pack is not generated. | A new pack needs the signing key that contributors do not have. Without variants the module remains selectable through its module ID (§8.2). |
| Place in `nlglab.plugins.ORDER` | A new lab plugin needs an entry in `lab/nlglab/plugins/__init__.py`. That is manual work in a central file. No test enforces it. | The physical order of the plugins is central in `ORDER` and is not a field of the `module.yaml`. |
| Hooks in chains of foreign prepasses (§7.6) | A hook with read access to its own prepass texture, which `halation_src`, `adjacency_src`, `sabattier_film_src` or `sabattier_paper_src` call through `chain_*`, is read there without an entry in their `reads`. Safe only with a global prepass. | Deriving this dependency in the generator is a project of its own. Until then, add `reads` of the calling prepass by hand. |
| Viewfinder approximation of the lateral chromatic aberration in the core | It is in `exposure_layers` together with `LensLight.ca_w` and `layer`. | `LensLight.ca_w` and `layer` are the core protocol between `scene.layers` and the exposure. The approximation depends on `NLG_VIEWFINDER` in `exposure_layers`. |
| Core recipe fields `core.filters`, `core.film_aging`, `core.cross_process` | Stay core (R47, §8). | They change the core tables A and D on the device. |

## 9. Checking

```bash
lab/.venv/bin/python lab/tools/gen_modules.py --check     # before every commit that touches modules/ or the generator
(cd lab && PYTHONPATH=$PWD .venv/bin/python -m pytest -q --import-mode=importlib tests ../modules)   # lab suite
```

Expected from the generator: "<n> modules, 19 generated files up to date." (today 37 modules). The steps for a new module including commands are in §7.11.

`../modules` is necessary so that the module tests (`modules/<id>/test_*.py`) run too. `--import-mode=importlib` is necessary because `test_*.py` files of the same name in `lab/tests` and in the module folders would otherwise overlay each other.

Device tests only filtered, never the full suite and never `connectedAndroidTest`:

```bash
ANDROID_SERIAL=<device> bash engine/run_tests.sh film_             # film pass: parity, strips, pass layout
ANDROID_SERIAL=<device> bash engine/run_tests.sh golden_pipeline   # golden images
ANDROID_SERIAL=<device> bash engine/run_tests.sh lens_vignette     # vignette (filter is a part of the name)
```

- **Golden images:** the test `golden_pipeline` (`engine/tests/test_golden.cpp`) computes 18 cases per film (`kSets` in `engine/tests/test_sets.h`: `warm400`, `cinemanight400`, `teal100`, `bwneutral400_baryt`, `standard`): `defaults`, `vignette`, `halation`, `all_on`, `tiled`, `lens_fx`, `fringe_edges`, `crossover`, `aging`, `dust`, `print`, `grain`, `strength_half`, `strength_boost`, `viewfinder_ca`, `bloom_tint`, `everything` and `everything_tiled`.
  - In addition, per creative set (`kCreativeSets`, 22 sets from `pack_ref/<name>`, loop over `module_parity_sets.tsv` in `run_tests.sh`) the cases `creative` and `creative_tiled`.
  - In addition, per recipe case from `kRecipeCases` (`engine/tests/test_sets.h`) a case of the group `recipe2` (recipe with adjustments as in the app, baked with `Pack::bake`): 40 cases.
  - In addition, per old file from `core/media/src/test/resources/look_v1/` (recipes, presets and shared presets before format 3) a case `look_files` from the resolved inputs in the snapshot (`expected/`): 23 cases.
  - Together 5 · 18 + 22 · 2 + 40 + 23 = 197 cases. The snapshots and images of the old files stay the same after every change to the format.
  - The lines "to …_creative (lab baking)" in the result are information only (C++ against lab baking), not a golden check. The tests `pack_bake_*_matches_lab` check the bake parity.
  - Comparison with the recorded images: ΔE2000 mean ≤ 0.1, p95 ≤ 0.3. The `*_tiled` cases additionally check the strips against their whole image.
  - The images are local in `lab/out/golden`, are not checked in and belong to the respective device. Record anew with `NLG_GOLDEN_RECORD=1 bash engine/run_tests.sh golden_pipeline`. `run_tests.sh` replaces `lab/out/golden` only after a successful recording. `NLG_GOLDEN_RECORD=new` records only missing images (new cases), compares the existing ones as usual and deletes nothing.
- **Parity engine ↔ lab:** ΔE2000 mean ≤ 0.5, p95 ≤ 1.0 against the parity cases from `preview-export --parity` (among others `vignette`, `misregister`, `fringe`, `fringe_edges`, `lateral_ca`, `bloom`, `halation`, `lamp_halation`, `adjacency`, `crossover`, `highlights`, `split_toning`, `split_toning_full`, `matte`, `aging`). Controls of the modules are in `parity.json` as `<module>.<control>` (e.g. `halation.strength`, `adjacency.strength`) and go through `set_module_param` in the engine. The switch-offs from `parity.off` (today halation, adjacency effects, grain) are in `uniforms` in the cases of other modules. `check_parity` sets only these.

  Modules with randomness (sine hash `hash12`, which rounds differently on the GPU) are checked statistically. Their case carries in `parity.json` `"compare": "stats"`, `stat`, `base` (case without the module, `standard`) and `tolerance` (`parity.cases[].stats` in the `module.yaml` of the module). `check_parity_stats` in `engine/tests/test_film_pass.cpp` does this check.
  - `paper_texture` and `paper_texture_coarse` (900 µm, `stat: factor`): factor Σ output / Σ output(base) per pixel. The mean per side is at most 0.1 standard deviations from 1. The standard deviation relative to the engine is at most `tolerance` (2 %, coarse 5 %). The autocorrelation at the offsets `lags` (`STAT_LAGS` in `modules/paper_texture/lab.py`) is absolutely at most `ac_tolerance` (0.05). In this way the check notices wrong size and mirrored direction of the structure.
  - `grain` (`stat: noise`) compares d = output − output(base) per channel: standard deviation, channel correlation and autocorrelation at `STAT_LAGS`, in all output kinds, also the neutral one. The check recognizes the grain size only through the standard deviation, not through the autocorrelation. At 79 µm per pixel, clumps and clouds are smaller than a pixel, and the size acts there like the strength (counter-check `test_size_counter_check_with_matched_strength`).
  - `dust` (`stat: coverage`): share of pixels with max |Δ| > 0.01 within ±20 %. In engine and lab, at least 50 of these pixels have the color of the dust (`color`: 0.95 light, 0.02 dark for the slide, ±0.002).
- **Reference photos:** the device test `reference_photos` (`engine/tests/test_reference_photos.cpp`) computes the reference shots Ast and Kirche (church) with the films of the pack and the block selection. It compares them with recorded images. Environment variables for `engine/run_tests.sh`: `NLG_REFPHOTOS` (private folder `lab/private/realworld`, uploads the DNGs), `NLG_REFPHOTOS_RECORD=1` (records, storage `lab/out/refphotos`) and `NLG_REFPHOTOS_MODULES` (file with the block selection of another state, otherwise `lab/out/refphotos_modules.txt`). Without the private DNGs, the test fails with a message. Contributors therefore run the device tests with a filter and leave it out. Because of the emulator memory (`/data` 10 GB), `golden_pipeline` and `reference_photos` run separately.
- **Viewfinder without HQ:** `viewfinder_without_hq_skips_extras_and_ca` (`without_hq` switches off halation and lateral chromatic aberration through `without_hq: {strength: 0}` in their `module.yaml`). It does not carry the name part `film_`, own filter.
- **Prepass registry:** `prepass_registry_has_scene_optics_and_halation` and `prepass_registry_has_all`, likewise own filter. The second checks the order in `prepass_table`, that every module with a texture from a prepass is in the registry (`module_texture_table`), `module_id()` and `scope()` of every factory and the count `active_stages`. With halation, adjacency effects and bloom at 0, only the Mackie lines remain, 1 stage. Per set `on == off + halation + adjacency + 1` applies. Strip margin: `film_tile_margin_independent_of_strength`.
- After every device work, close the app: on the Pixel with the command from AGENTS.md, on the emulator with `adb -s emulator-5554 shell am force-stop de.mb.nlg.dev`. Start the emulator with `-crash-report-mode never` (AGENTS.md).
- **Final-state tests of the lab** (`lab/tests/test_gen_modules.py`):
  - `test_core_uniform_block_is_core_only`: the block `Film` in `film_common.glsl` contains only core fields. The include of the module uniforms is last.
  - `test_core_holds_core_params_only`: `core` holds exactly the twelve core controls `ev` … `strength`, without overlap with the modules.
  - `test_budget_after_plan2`: the nine module textures from the start of the plan are included. Core plus modules are at most 19. `kFilmTextureCount` is equal to core plus modules. The free core bindings are equal to `MODULE_TEXTURE_SLOTS`. No module slot is free (§8): core 10 plus modules 9 is 19 of 19.
- **Tests for Plan 4a (recipe format 3, names, inputs):**
  - Engine (device, filtered): `golden_pipeline` with `look_files`, `film_setting_index_qualified` (table ↔ qualified names), `film_module_inputs_by_name` and `film_module_inputs_defaults_after_create` (inputs by name, defaults), `darkroom_no_grain_by_name`, `darkroom_multi_exposure_inputs_by_name`, `develop_multi_transform_by_name`, `pack_schema_rejects_selectable_module`, `pack_module_values_all_kinds_match_lab` and `pack_bake_dodge_strokes_from_recipe_matches_lab` (block values of all kinds).
  - Lab: `test_variants_match_creative_presets`, `test_variants_only_on_selectable`, `test_exclusive_not_at_exposure`, `test_core_reads_not_hook_names`, `test_reserved_p_field_rejected`, `test_inputs_named_slots_contiguous`, `test_settings_fields_follow_modules`, `test_struct_fields_generated`, `test_module_values_rejects_bad_keys_and_types`.
  - Kotlin (Gradle unit tests): `FilmSettingFieldsTest`, `RecipeV1Test.coversAllOldNames`, `LookFileTest.coreFieldsRoundTrip`, `PluginSchemaTest.moduleEntryPluginMustMatch`, `RecipeCompatTest`, `PresetShareTest`. App device tests (`am instrument`): `NlgEngineTest`, `DoubleRollLongTest`.
- **Tests for Plan 4b (UI, selection without a variant, viewfinder values):**
  - Engine (device, filtered): `pack_module_selection_without_variant`, `film_module_inputs_engine_only_rejected`, `viewfinder_settings_follow_module_yaml`, `film_standard_modules_change_image`.
  - Lab: `test_resolve_selection_messages`, `test_input_set_by_engine`, `test_input_name_not_size`, `test_without_hq_without_legacy`, `test_list_param_needs_items`, `test_objects_restore_plugin_schema_doc_and_level`, `test_standard_ui_objects_need_labels`, `test_standard_ui_numbers_need_default`.
  - Kotlin (Gradle unit tests): `ModuleCatalogTest`, `ModuleCardModelTest`, `SettingsInfoTest.unknownOldSettingsShown`, `RecipeSettingsExtraTest.engineCodecKeepsKnobsWithoutProperty`, `UserPresetsTest.knobsWithoutPropertyRoundTrip` (both skipped without a module without `legacy`). App device tests (`am instrument`): `app.nlg.ModuleCardTest`, plus unchanged `UiModeTest`, `PresetFactoryTest`, `Stage3UiTest`, `DarkroomGalleryTest`.
- **Tests for Plan 5b (prepasses, lists, cards, guide):**
  - Lab: `test_prepass_code_lives_in_modules`, `test_generated_paths_match_render_all` (`generated_paths()` equals the keys of `render_all`), `test_list_schema_emitted`, `test_own_cards_kotlin_lists_ui_dirs`, `test_ui_card_name_and_package`, `test_reserved_module_id_is_rejected`, `test_modkit_takes_no_module_values` and `test_scene_ops_from_registry` (`lab/tests/test_modkit.py`).
  - Docs (`lab/tests/test_docs_modules.py`): `test_docs_point_to_module_chapter` (docs/02, 13, 33 and 45 name `46-modules.md`), `test_module_guide_paths_exist` (every path in backticks in §7 and in `modules/README.md` exists), `test_module_guide_lists_generated_files` (the list in §7.12 equals `generated_paths()`), `test_module_guide_has_no_stale_plan_refs` (no carry-overs to Plan 5 or 5b in docs/46).
  - Kotlin (Gradle unit tests): `ModuleOwnCardsTest` (the modules with `ui/` equal `ModuleOwnCards.ids`).
