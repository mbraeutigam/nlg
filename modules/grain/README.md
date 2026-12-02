# Module "grain"

Cell grain (docs/11 §3.1): the density of a pixel arises from the developed grains of its cell, counted from the
grain process (parent points, clumps, clouds; two sub-layers coarse/fine per color layer). There is no grain image that is
blended in. Randomness: counter-based hash (lowbias32) from cell, layer, sub-layer, purpose and image number.
The module hangs last on the hook `negative.density` (order 300, after color crossover `crossover` and adjacency effects
`adjacency`). Mirror image of `cells.py` (helper file of the module). Source: docs/11 §3.1; method implemented independently, without
third-party code, text or figure.

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `grain.strength` | 1 | Factor on the grain strength of the film; 0 = off | `grain` (index 3) |

- The characteristics are baked (baked values of the module, see "Baking"). The strength acts on
  the grain mass (mass × strength²), not as a blend. Black and white computes with 1/√3 of the strength (three color layers
  average to ≈ 1/√3), in the engine (`pack_grain`) and, since the grain parity, also in the lab (`MONO_FACTOR`).
- `stage.glsl`: `grain_negative_density` and the grain functions `grain_hash` … `grain_layer_density` (formerly `g_hash`
  … `grain_layer` in `film_common.glsl`, literally with prefix). Uniforms `mod_grain[8]`: `[0] = (an, strength, monochrome,
  grain size)`, `[1] = (image number, 0, 0, 0)`, `[2 … 4]` per layer (D-max coarse/fine, mass coarse/fine), `[5]` split
  coarse/fine, `[6]` scale (µm per pixel, clump, cloud, grains per clump), `[7]` shared share of the
  color layers (docs/11 §3.5).
- `engine.cpp`: `bake_from_pack_grain` (see "Baking") and `pack_grain` (formerly a block in `FilmPass::update`;
  values from `tables.modules[kModule_grain]`). Image number only with `animate`, otherwise 0.
- Rounding (R40, R67, R74): since Plan 5b, task 5 the lab computes the film chain like the engine at full precision,
  without fp16 rounding of `log_h` and density (also the halation since R75). Only the sandwich deliberately still rounds to
  fp16, because it is `lab_only` and has no counterpart in the engine. The test `test_grain_neutral_mean_per_patch`
  checks the mean offset per color patch absolutely: at most 0.2 standard deviations. The engine itself is at about 0.13 and
  the lab at 0.132, because the nonlinear output shifts the mean; a limit of 0.1 would not even be met by the
  engine.
- Viewfinder: no grain (`viewfinder: off`, `viewfinder_set: {strength: 0}`); at frame rate it only flickers, the photo
  gets it when developing. Until Plan 2b, task 7 `shown_of` (`viewfinder.cpp`) additionally sets `v.grain = 0`.
- `lab.py`: reference via `cells.render`, called via `nlglab.gen.modules.apply_hook`; image number from the
  FRAME_KEY `frame` (only with `animate`). `bake_exact` is the exact path of `preview.bake` (characteristics of the cell grain
  through the same `BakeOut` as `bake_from_pack`, Dmax axis), `export_film` supplies the same characteristics for the
  section `grain` in `film.json` (`pack.export_film`, entered in `FILM_EXPORTS`).
- Parity statistical, not pixel by pixel (the randomness rounds differently on the GPU at the Poisson limit): parity case
  `grain` (`grain.strength 1`, `"compare": "stats"`, `stat: noise`, base `standard`) in all sets with grain, also for the
  neutral output (film "Standard", since Plan 5a, task 8; `when: {manifest: grain}` in `grain/module.yaml`).
  `noise_stats` (`lab.py`) and `check_parity_stats` (engine) compare d = output − output(`standard`) per channel:
  standard deviation relative at most 4 %, mean at most 0.1 standard deviations, correlation of the channels and autocorrelation at
  `STAT_LAGS` (1, 0), (0, 1), (2, 2) absolute at most 0.05. Between random images of different image numbers
  the standard deviation varies by at most 0.9 %, the correlations by at most 0.018. Counter-checks in `test_grain.py` (lab): half strength
  and shared share 0 instead of 0.7 fail. The check detects the grain size only through the standard deviation, not through
  the autocorrelation: at 79 µm per pixel (color chart) clumps (13 µm) and dye clouds (3.9 µm) are smaller than
  a pixel, the size acts there like the strength via the grain mass. With matched standard deviation, autocorrelation
  and channel correlation are the same on both sides (`test_size_counter_check_with_matched_strength`). In addition the device test
  `film_shader_grain_layer_share_reduces_colour_grain`. Golden cases `grain`,
  `everything` (fixed grain pattern, `frame = 0`).

## Parameters in the pack

`plugin: grain`: The lab plugin `nlg.op.grain` (class `Grain` in `lab.py`: grain process, calibration, exact path)
gets its schema from `module.yaml` (`plugin_schema("grain")`), `schema.json` (format 2) points to it with
`"module": "grain"`. Pack and recipe keys remain `grain.<path>` (Plan 4 switches to `<module>.<control>`).

| Parameter | Path in the plugin | Kind | Effect on the device |
|---|---|---|---|
| `strength` | `strength` | live (relative) | `live:grain:rel`, factor on the preset value |
| `size_factor` | `sizeFactor` | baked | `bake`: grain size in film.json |
| `rms_granularity`, `process`, `monochrome`, `shared_pattern`, `layer_factor_*`, `coarse_*`, `clump_um`, `clump_size`, `cloud_um` | as in the plugin | lab | lab only; the pack carries the characteristics computed from them |
| `animate_preview` | `animatePreview` | baked | `bake`: in film.json as `grain.animate` |

The baked values land in `film.json` first (Pack::adjust_film or `pack_adjust.adjust_film`); the special case
`animatePreview` → `animate` and the adjustment of the layers for adopted grain stay there in the
core code. Baking (below) reads the characteristics from `film.json`.

## Baking

- Site `film` (`bake: {site: film, engine: true}`), not selectable: `bake_modules` calls the module on every bake,
  without a block and with empty values (Plan 5b, task 1). Function `bake_from_pack_grain` (`engine.cpp`, with
  `read_grain`, until Plan 5b in `film/tables.cpp`) and `bake_from_pack` (`lab.py`); until Plan 5b the block `grain` in
  `Pack::bake` or `pack_bake.bake_from_pack`. The axis of B (`allDensityMax` · 1.02) is still set by the core.
- The source is the section `grain` in `film.json` after the adjustments (`BakeContext::film` or `ctx.film`). If it is missing
  or has no layers, the module is not selected (`ModuleBakeOut::clear` or `BakeOut.clear`); `selected`
  here means "data present".
- Baked values (`bake.out`, order = storage): `strength`, `animate`, `monochrome`, `layer_dmax` (6), `layer_mass`
  (6), `n`, `clump_um`, `cloud_um`, `size_factor`, `split` (3), `reversal`, `shared`, `layer_share`. Switches as 1/0.
  No table.
- Layers: always three with two sub-layers each (coarse, fine), index layer · 2 + sub-layer. If the film has
  fewer (black and white: one), the last one repeats; `pack_grain` did exactly the same before
  (`test_fewer_layers_repeat_last`).
- Manifest: `modules.grain = {selected, values}`. A manifest with the key `grain` at the top level (before
  Plan 5b) is rejected by the engine ("stale manifest, rebake").

## Source and License

Project documentation docs/11 §3.1 (cell grain from the grain process). The counter-based hash `lowbias32` comes from Chris Wellons from the project "hash-prospector" (Unlicense, hence public domain). Only the constants and the computation steps of the hash are taken over, written out again in `cells.py` and in the shader (the source is also in the header comment of `stage.glsl`, as with `engine/src/util/dither.h`); the rest of the grain process is our own work. Apart from these constants and steps no code is taken over, and no text. The code of the module is the project's own code and is under the license of the repository.
