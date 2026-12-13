# Module "multi_exposure"

Multiple exposure (docs/13 §4.1) and double exposure with weighting and position (docs/26). The sum H of the further
partial exposures is computed by the caller, not by the module: `MultiExposure` (`prepass/multi_exposure.h`) exposes
each further image with `multi_exposure_src` and adds it into a texture of output size. In the viewfinder this is the
ghost image of the previous capture, in development it is the further captures. The module adds the sum in the hook
`exposure.sum` (order 100, before the light leak) to the main exposure:
`H = (H₁ + weight · Σ Hₖ) · 2^ev_last · (1 + n)^(−intermittency)`.
Source: docs/13 §4.1, docs/26; method implemented independently, without third-party code, text or figures.

Selectable (`selectable: true`, `plugin: multi-exposure`, `creative_role: capture`): the recipe switches the multiple
exposure on via `adjust.modules` (entry from `creative.json`), values are changed via `adjust.moduleValues`
(`multi-exposure.intermittency` …). On/off comes from the selection
(`PreviewTables::modules[kModule_multi_exposure].selected`), evEach, intermittency and time from the baked values.

## Parameters in the pack

All parameters are `art: baked` (rebake), order and texts as in the lab plugin `nlg.op.multi-exposure`:

| Name | Path in the pack | Type | Default | Range |
|---|---|---|---|---|
| `ev_each` | `evEach` | number (EV) | −1 | −6 … 3 |
| `shutter_s` | `shutterS` | number (s), `optional` | empty (like the first) | 10⁻⁵ … 3600 |
| `intermittency` | `intermittency` | number, expert | 0 | 0 … 0.3 |

## Baking

- Site `exposure` (`bake: {site: exposure, engine: true}`), function `bake_from_pack_multi_exposure` (`engine.cpp`)
  and `bake_from_pack` (`lab.py`); until Plan 3 the branch "multi-exposure" in `Pack::bake` and in
  `pack_creative` (bake site `exposure`) respectively.
- Baked values (`bake.out`): `ev_each`, `intermittency`, `shutter_s` (1 float each, `kBaked_multi_exposure_*`). An
  empty `shutterS` (null) becomes 0, and 0 means "like the first exposure" (time of the reciprocity, otherwise
  1/125 s).
- No table (`bake.writes` empty). With two multiple exposures in the recipe the last one replaces all baked values of
  the earlier one.
- Exact path of the lab (`preview.bake`): values from the plugin `MultiExposure` (in `lab.py`), written by `bake_exact`
  (called from `preview.bake`) via the same `BakeOut`. `test_pack_bake_modules_match_lab_bake`
  (`lab/tests/test_pack.py`) compares both paths.

## Variants

Entries in `creative.json` (role `capture`): `doppel` (two exposures, −1 EV each) and `dreifach` (three exposures,
−1.585 EV each), both without intermittency and with the time of the first exposure.

## Parts

- Texture `multi_exposure_sum` (`source: external`, rgba16f, 2D; binding assigned by the generator, currently 11,
  formerly core binding 18 "multi"). No prepass: `MultiExposure` lives across film changes (the viewfinder passes the
  ghost image on to the new film), records only on request and can step back once. With a new output size `prepare` scales the sum into the
  new target, so the count stays (only if that is not possible, the sum starts over). `release()` clears the sum and
  frees the target (viewfinder: about 21 MB that are only needed for a ghost image). It stays with the caller
  (`Viewfinder`, `OffscreenRenderer`) and binds via `bind_multi_exposure(film, view, count, rebind)`
  (`engine.cpp`, declared in `prepass/multi_exposure.h`): `set_module_texture` for the texture, `set_module_inputs` for
  the input `count`. `MultiExposure::bind` writes the texture into the set only if the film, the target (generation
  from `prepare`) or the view have changed since this instance last bound, because the viewfinder calls this every
  frame and a running frame may still use the set. The marker belongs to the instance, not to the handle: a new
  `MultiExposure` on the same `FilmPass` always binds the first time, even if its view has the same handle as a
  destroyed one. `view = VK_NULL_HANDLE` sets the count to 0; with `rebind` it also releases the texture
  (placeholder), as in `MultiExposure::prepare` right before destroying the target. Without `rebind` the binding
  stays, like the former `set_multi(nullptr, 0)`.
- `prepass/`: code for the callers, not a prepass of the registry (hence no field `prepass` and no `scope`):
  `multi_exposure.{h,cpp}` (class `MultiExposure`, declaration of `bind_multi_exposure`) and the shader
  `multi_exposure_src.frag` (until Plan 5b `engine/src/film/optics.{h,cpp}` and `engine/shaders/expo_src.frag`).
  `Viewfinder` (`viewfinder.h`) and `OffscreenRenderer` (`film_pass.cpp`) include
  `multi_exposure/prepass/multi_exposure.h` from the core; this is one of the two allowed exceptions
  (`CORE_MODULE_INCLUDES` in `lab/tests/test_gen_modules.py`).
  `record_fold` draws a frame of a burst into the same target with `sequence_fold.frag` (module `sequence`, docs/50 #41 to
  #45). The target then holds a scene image and no sum, and `count` stays 0.
- Cross-fading in the viewfinder: on a film change the old film keeps the ghost-image view in the set but gets count 0
  (`bind_multi_exposure(old film, VK_NULL_HANDLE, 0, false)`) and therefore no longer shows the ghost image, as
  before. From then on the ghost image belongs to the new film (`MultiExposure::set_film`).
- Named inputs (`inputs` in `module.yaml`, Plan 4a): the generator assigns the slots in `ModuleInputs`
  (`kInput_multi_exposure_<name>`, `kInputSize_…` in `film/gen/module_ids.h`) and the defaults
  (`module_input_table`) that `FilmPass::create` sets. They are set by name:
  `FilmPass::set_module_inputs("multi_exposure", "ev_last", v, 1)`, externally `nlg_viewfinder_set_module_inputs`,
  `nlg_darkroom_set_module_inputs` and in Kotlin `setModuleInputs(ModuleInputs.MULTI_EXPOSURE, …)`.
  - `count` number n of the further exposures (default 0, set by `bind_multi_exposure`; `set_by: engine`)
  - `ev_last`, `ev_others` EV of the last and of the earlier partial exposures (default NaN = `ev_each` from the
    baked values; the weighting applies only if both are finite)
  - `matrix` (4 values, default identity) row by row about the image center, `shift` (2) offset in fractions of the
    long side, `image_px` (2) size of the output image in px (set by the viewfinder and development themselves;
    `set_by: engine`)
  - What the facades derived for weighting and position (until Plan 4) is now computed by `pack_multi_exposure`:
    weighting set = both EV finite, position on = not identity (matrix and offset), |det| > 1e-6, width > 0.
  - Viewfinder and development space remember the set inputs (`ModuleInputStore`) and set them again after a film or
    look change.
- `stage.glsl`: `multi_exposure_exposure_sum(log_h, px)` reads the texture pixel-exactly (`texelFetch`) at the
  back-computed position `q = M⁻¹ (px − center − offset) + center`; outside the texture the earlier exposure stays
  unexposed. Uniforms `mod_multi_exposure[0] = (on, 2^ev_last · (1 + n)^(−p), log10 t of the further ones, texture
  bound ∧ n > 0)`, `[1] = (weight of the earlier ones relative to the last, position on, 0, 0)`,
  `[2] = inverse matrix`, `[3] = (offset px, center px)`.
- `engine.cpp`: `bake_from_pack_multi_exposure`, `pack_multi_exposure` (on = selected; values from
  `tables.modules[kModule_multi_exposure]`, derivations from the inputs) and `bind_multi_exposure`.
- `prepass/multi_exposure_src.frag` reads the time of the further exposures from `mod_multi_exposure[0].z` (uniform
  of the module itself).
- Viewfinder (`viewfinder: same`): same computation as in the photo.
- `lab.py`: plugin `MultiExposure` (`PLUGIN`, schema from `module.yaml` via `plugin_schema`), `bake_from_pack` and
  `exposure_sum(log_h, ctx, u)`. The hook sums the further exposures from `u["extra_scenes"]` (scenes from
  `render(exposures=…)`) and converts each via `u["expose"]` of the renderer to linear H and weights it with
  `2^ev_each · (1 + n)^(−p)` from `u["manifest"]["modules"]["multi_exposure"]` (without `selected` identity).
  Weighting and position exist only in the engine. Until Plan 2b the computation lived in `PreviewRenderer.render`.
- Tests: `test_multi_exposure.py` (lab: hook, off without selection, baked values, only declared values), parity cases
  of the sets `warm400_doppel` and `cinemanight400_dreifach` (`film_shader_creative_modules_match_lab`),
  `golden_pipeline` (cases `creative`, `creative_tiled`, `recipe2`), `pack_bake_multi_exposure_matches_lab`,
  `pack_module_selection_multi_and_dodge`, `pack_module_ev_extremes_finite`, `film_multi_balance_default_is_ev_each`,
  `film_double_exposure_shift_and_weight`, `film_selectable_modules_off_by_default` and
  `darkroom_add_exposures_replaces`.

## Source and License

Project documentation docs/13 §4.1 and docs/26 (multiple exposure). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the repository's license.
