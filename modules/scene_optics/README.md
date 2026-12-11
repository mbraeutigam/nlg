# Module "scene_optics"

Light sources, bloom and viewfinder bokeh: the module blurs the scene light before table A exposes it.
Source: docs/13 §3.1 and §7; method implemented independently, without third-party code, text or figures. Per block
`L' = (1 − a) · L + a · Σ wₖ · G(σₖ) ⊛ L`, several blocks in sequence. The light-source blocks (glow, diffusion,
fog, stars, pinhole camera) come with the film (pack or manifest `sceneOptics`); since Plan 3 glow, diffusion and
veil are baked by the pure bake modules `glow`, `diffusion` and `veil` (bake.writes `scene_ops`, this module owns the
list), stars and pinhole camera exist only in the lab. The bloom comes from the controls and always runs as the last
block. The module hooks into `scene.source` (order 100, hook kind source): when it is on, its result replaces the
scene light `scene_xyz(p)` in `lens_light`; otherwise the film reads the scene itself.

Bloom (`bloom_op`, `bloom_tint` in `prepass/scene_optics.cpp`): diffusion with five Gaussian kernels, radii
40 µm · 3ⁱ, weights ∝ r^(2 − 2.1), strength `a = min(1, (0.45 + 0.35 · k) · bloom)`. "Highlights only" (`k`) scatters
only the light above Y = 1 (mask `m = (1 − k) + k · max(Y − 1, 0) / Y`, the rest keeps `L − a · m · L`). The scattered
light is mixed toward the scene white by the neutral share (same brightness) and tinted in linear sRGB (Y = 1).

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `scene_optics.bloom` | 0 | Strength of the bloom; 1 = 100 %, 0 = off | `bloom` (index 44) |
| `scene_optics.bloom_highlights` | 0.75 | Share "highlights only" (0 = whole light) | `bloomHighlights` (index 46) |
| `scene_optics.bloom_tint` | 0 | Strength of the tint | `bloomTint` (index 53) |
| `scene_optics.bloom_tint_hue` | 30 | Hue of the tint (°) | `bloomTintHue` (index 54) |
| `scene_optics.bloom_neutral` | 0 | Share toward the scene white | `bloomNeutral` (index 55) |

- Prepass `SceneOptics` (`prepass/scene_optics.{h,cpp}`, until Plan 5b engine/src/film/optics.cpp; interface
  `Prepass`, scope global): scene_optics_src
  (scene light at output size) → bokeh (viewfinder only) → per block copy and blurs (adj_blur,
  scene_optics_scale). For photos with bloom only (one block, all kernels downscaled, no bokeh, no camera image), the
  downscale and sum passes read the scene light directly through `scene_optics_scale_scene.frag` and
  `scene_optics_sum_scene.frag`, so the full-size copy s0 is not created (docs/49 MOD-02). It binds the result as the module texture `scene_optics_light` (rgba16f, binding assigned by the
  generator, currently 6), but only as long as it draws something; otherwise it unbinds the texture without releasing
  its targets. It binds only on change; only `destroy_targets` releases the targets (after unbinding). The viewfinder
  calls `update()` once more after `prepare()`, so off → on takes effect in the same frame.
- Viewfinder bokeh is not a module of its own (spec, non-goal) and remains part of the prepass `SceneOptics`. It works
  only in the viewfinder, there is no bokeh in the photo. `FilmExtras::set_view_bokeh` finds the prepass via
  `module_id() == "scene_optics"`; this is the only special case. For that `film_extras.cpp` includes
  `scene_optics/prepass/scene_optics.h` from the core, one of the two permitted exceptions (`CORE_MODULE_INCLUDES`
  in `lab/tests/test_gen_modules.py`).
- `stage.glsl`: `scene_optics_scene_source` reads the texture with `texelFetch` at the pixel center and divides by the
  prescale. Uniforms `mod_scene_optics[0] = (on = texture bound, prescale, 0, 0)`.
- `engine.cpp`: `pack_scene_optics`, `optics_prescale` (formerly `FilmPass::optics_scale`: camera image with brightening
  2^EV, otherwise 1; keeps dark values in the viewfinder out of the subnormal range of fp16; the bloom threshold moves
  along) and `make_prepass_scene_optics`.
- Viewfinder (`viewfinder: same`): same computation as in the photo, plus bokeh. Without HQ preview
  `SceneOptics::set_hq(false)` switches off the light-source blocks and `without_hq` the bloom (`{bloom: 0}`).
- `lab.py`: `scene_source` computes the light sources of the film via `scene_op` and `diffraction_op` from `lab.py` (as
  before) and the bloom anew, step by step like the engine (corner-to-corner resampling, Gaussian like
  `scipy.ndimage.gaussian_filter`, mask, neutral share, tint). The white of the neutral bloom is D65, as in the engine
  for tables from the lab and in the viewfinder. Bokeh and the prescale do not exist in the lab. As in the shader the
  hook applies only to the main exposure: since the move the lab exposes further partial exposures (multiple
  exposure, in the lab also the second negative of the sandwich) without light sources and bloom, like
  multi_exposure_src in the engine. Before that the lab applied the light sources there as well.
- Tests: `test_scene_optics.py` (lab), parity case `bloom` (`preview-export --parity`), device tests
  `prepass_registry_has_scene_optics_and_halation`, `viewfinder_without_hq_skips_extras_and_ca`, `lens_bloom*` and
  `golden_pipeline` (cases `bloom_tint`, `all_on`, `creative` of the sets `warm400_aura`, `warm400_flou`,
  `cinemanight400_patina`).
- Method: own implementation (Gaussian blur at several sizes), no third-party sources.

## Limits

- White of the neutral bloom: the lab always takes D65 (`D65_WHITE` in `lab.py`). In the photo the engine takes
  `t.scene_white_xyz` (`SceneOptics::prepare`, `prepass/scene_optics.cpp`): when baking from the pack this is the white
  of the scene color temperature (`illuminant_from_cct`, engine/src/film/pack.cpp), only for tables from the lab it
  stays D65. In the viewfinder (`camera_input`) the engine also takes D65. With `bloom_neutral` > 0 the photo from the
  pack therefore deviates from the lab as soon as the scene is not at D65.

## Files

- `lab.py` does not call the light-source operations of `starburst` and `pinhole` directly but via `SCENE_OPS` from
  `nlglab.gen.modules` (module ID → `SCENE_OP` of the module). The import sits in the function body because the
  registry loads all modules on import.
- Other imports from `nlglab`: `modkit` (`multi_scale`, `scene_blur`).

## Source and License

Project documentation docs/13 §3.1 and §7 (Gaussian blur at several sizes). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license.
