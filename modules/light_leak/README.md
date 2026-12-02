# Module "light_leak"

Light leak (docs/13 §5.4): light that falls onto the film through a leaky back, the start of the film or a bellows.
The pattern is baked into the table `leak` (3 layers, ¼ resolution, relative to h_white at EV 0). The module adds it
in the hook `exposure.sum` (order 200) to the exposure: `H' = H + leak · h_white`, independent of the exposure
compensation. It runs after the multiple exposure (modules/multi_exposure, order 100).
Source: docs/13 §5.4; method implemented independently, without third-party code, text or figures.

Selectable (`selectable: true`, `plugin: light-leak`, `creative_role: lab`): the recipe switches the light leak on via
`adjust.modules` (entry from `creative.json`), values are changed via `adjust.moduleValues` (`light-leak.seed` …).
On/off comes from the selection (`PreviewTables::modules[kModule_light_leak].selected`), the pattern from the table
`leak`.

## Parameters in the pack

All parameters are `art: baked` (rebake), order and texts as in the lab plugin `nlg.op.light-leak`:

| Name | Path in the pack | Type | Default | Range |
|---|---|---|---|---|
| `kind` | `kind` | choice `back`, `leader`, `front` | `back` | |
| `strength_ev` | `strengthEv` | number (EV) | 6 | 0 … 14 |
| `edge` | `edge` | choice `top`, `bottom`, `left`, `right` | `right` | |
| `size_mm` | `sizeMm` | number (mm) | 6 | 0.5 … 40 |
| `seed` | `seed` | number | 1 | 0 … 10⁶ |
| `light_cct_k` | `lightCctK` | number (K) | 5500 | 2500 … 10000 |
| `attenuation_green` | `attenuation.green` | number | 0.35 | 0 … 1 |
| `attenuation_blue` | `attenuation.blue` | number | 0.12 | 0 … 1 |

## Baking

- Site `exposure` (`bake: {site: exposure, engine: true}`), function `bake_from_pack_light_leak` (`engine.cpp`) and
  `bake_from_pack` (`lab.py`); until Plan 3 the branch "light-leak" in `Pack::bake` and in
  `pack_creative` (bake site `exposure`) respectively.
- Table `leak` (`bake.writes`), (3, h/4, w/4): peak `h_mid_box · 2^strengthEv` × pattern (`creative::light_leak`
  and `masks.light_leak` respectively, same randomness SplitMix64) × layer exposure under `lightCctK` / h_white, each
  value at most the fp16 maximum. For `back` (through the base) attenuated per anti-halation of the film
  (`halation.antiHalation` in `film.json`: none 1, `dye-layer` 0.25, `remjet` 0.02, otherwise 0.35; lab: `LEAK_BASE`
  in `lab.py` of the module) and for green and blue additionally with `attenuation`.
- No baked values (`bake.out` empty). With two light leaks in the recipe the last one replaces the table of the earlier
  one.
- Exact path of the lab (`preview.bake`): pattern and layer weights from the plugin `LightLeak` (in `lab.py`),
  written by `bake_exact` (in `lab.py`, called from `preview.bake`) via the same `BakeOut`; the layout of the table
  `leak` in `manifest.json` is provided by `TABLE_LAYOUTS`. `test_pack_bake_modules_match_lab_bake`
  (`lab/tests/test_pack.py`) compares both paths.

## Variants

Entries in `creative.json` (role `lab`): `rueckwand` (back, 7 EV), `filmanfang` (start of film, 10 EV) and
`balgen` (bellows/mount, 4 EV), each at the right edge.

## Parts

- Texture `light_leak_leak` (`source: baked`, rgba16f, 2D; binding assigned by the generator, currently 12, formerly
  core binding 14 "leak"). `bake_light_leak_leak` converts the table (3, h, w) to RGBA (alpha 0). Without a table the
  placeholder stays bound.
- `stage.glsl`: `light_leak_exposure_sum(log_h, px)` stretches the texture to the output image with `quarter_coord`
  (corners to corners, like `ndimage.zoom(order=1)` in the lab) and computes `log10(10^log_h + leak · h_white)`.
  Uniforms `mod_light_leak[0] = (on, h_white, width, height of the texture)`; `reads: [frame.geo]` for
  `quarter_coord`.
- `engine.cpp`: `bake_from_pack_light_leak`, `bake_light_leak_leak` and `pack_light_leak` (on = selected ∧ table
  present ∧ texture bound).
- Viewfinder (`viewfinder: same`): same computation as in the photo.
- `lab.py`: plugin `LightLeak` (`PLUGIN`, schema from `module.yaml` via `plugin_schema`), `bake_from_pack` and
  `exposure_sum(log_h, ctx, u)` with `u["arrays"]["leak"]`, `u["manifest"]["modules"]["light_leak"]` (without
  `selected` identity) and `u["manifest"]["exposure"]["hWhite"]`. Until Plan 2b `PreviewRenderer.render` added the
  light leak linearly before the logarithm; as a hook on log10 H the same formula as in the shader applies.
- Tests: `test_light_leak.py` (lab: hook, off without selection, only declared tables, attenuation per anti-halation),
  parity cases of the sets `warm400_rueckwand`, `cinemanight400_rueckwand`, `teal100_filmanfang`, `warm400_balgen`
  (`film_shader_creative_modules_match_lab`), region (`film_shader_region_equals_whole`), `golden_pipeline`
  (cases `creative`, `creative_tiled`, `recipe2`), `pack_bake_light_leak_matches_lab`,
  `pack_module_selection_generated_table` and `film_selectable_modules_off_by_default`.

## Files

- `module.yaml`, `stage.glsl`, `engine.cpp`, `lab.py` (plugin, hook, baking, exact path).
- Imports from `nlglab`: `masks`, `modkit` (`upsample`), `modules_schema`, `pack_basis` (`illuminant_from_cct`, without
  a late import from `pack_bake`), `plugin_base`, `spectral`.

## Source and License

Project documentation docs/13 §5.4 (light leak). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the repository's license.
