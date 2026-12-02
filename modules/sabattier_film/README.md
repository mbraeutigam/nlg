# Module "sabattier_film"

Sabattier on film (docs/13 §6.4): second exposure at the time τ of development. The already developed first
image d₁τ = p · (D − fog) attenuates the light of the second exposure; the second image develops along the curves
of the film. The module hooks into `negative.develop` (order 100) and computes per layer

    H₂' = H₂ · 10^(−d₁τ) · (1 − d₁τ / span),   d₂ = q · (C(H₂') − fog),   D' = fog + min(d + d₂, span)

with Mackie lines d₂ ← d₂ · e^(−m · max(0, G ⊛ d₁τ − d₁τ)). p(τ), q(τ), H₂ per layer, m and the width come from
the module's baked values (`bake.out`: `p`, `q`, `h2`, `mackie`, `mackie_um`).
Source: docs/13 §6.4; method implemented independently, without third-party code, text or figures.

Selectable (`selectable: true`, `plugin: second-exposure`, `creative_role: darkroom`, `exclusive: sabattier`): the
recipe switches the film Sabattier on via `adjust.modules` (entry from `creative.json`), numerical values are changed
via `adjust.moduleValues` (`second-exposure.strengthEv` …). On/off comes from the selection
(`PreviewTables::modules[kModule_sabattier_film].selected`). Excludes modules/sabattier_paper: if both are
selected, the paper Sabattier (later bake site `output`) remains, in both orders.

## Parameters in the pack

All parameters are `art: baked` (rebake), order and texts as in the lab plugin `nlg.op.second-exposure`:

| Name | Path in the pack | Type | Default | Range |
|---|---|---|---|---|
| `tau` | `tau` | number (fraction of the development) | 0.4 | 0.1 … 0.9 |
| `strength_ev` | `strengthEv` | number (EV, relative to the gray card) | 2 | −4 … 8 |
| `mackie` | `mackie` | number (strength of the Mackie lines) | 3 | 0 … 10 |
| `mackie_um` | `mackieUm` | number (µm, expert) | 70 | 10 … 300 |
| `light_cct_k` | `lightCctK` | number (K, light of the second exposure) | 3200 | 2500 … 10000 |

## Baking

- Site `film` (`bake: {site: film, engine: true}`), after the development. Function `bake_from_pack_sabattier_film`
  (`engine.cpp`) and `bake_from_pack` (`lab.py`); until Plan 3 the block for `second-exposure` in `Pack::bake`
  or `pack_creative.apply_film`.
- Baked values (`bake.out`): `p` = p(τ), `q` = p(1 − τ) (development progress after Nietz, `creative::develop_partial`
  or `sabattier_partial` from `nlglab.effects.sabattier`), `h2` (3) = H_mid,box · 2^strengthEv · layer exposure under
  `lightCctK`, `mackie`, `mackie_um` (limited to the range 10 … 300 µm of `module.yaml` in the engine). No table (`bake.writes` empty).
- With two film Sabattier blocks in the recipe the first one takes effect (as formerly in `Pack::bake`).
- Exact path of the lab (`preview.bake`): `SecondExposure.p`, `.q`, `.h2` from the plugin (in `lab.py`), written by
  `bake_exact` (called from `preview.bake`) through the same `BakeOut`. If both Sabattier modules are in the chain,
  only the paper Sabattier stays selected there as well.
  `test_pack_bake_modules_match_lab_bake` (`lab/tests/test_pack.py`) compares both paths.

## Variants

Entry in `creative.json` (role `darkroom`): `sabattier-film` (τ 0.3, −1 EV, Mackie 3, 70 µm, 3200 K).

## Parts

- Viewfinder: `viewfinder: same`, the viewfinder computes the film Sabattier like the final development (including the
  prepass).
- Prepass `TileBlurPrepass` (shared building block in engine/src/film/tile_blur_prepass.h, scope per strip,
  `scope: tile`) with the configuration from `prepass/sabattier_film.cpp`: `prepass/sabattier_film_src.frag` computes
  `sabattier_film_first(develop(chain_logh(…)))`, adj_blur blurs it with σ = mackie_um / µm per pixel
  (from 0.3 pixels). Active when selected ∧ `mackie` > 0. It binds the result as the module texture
  `sabattier_film_mackie` (rgba16f, binding assigned by the generator, currently 14). When it does not compute, it
  unbinds the texture (only on change), and m becomes 0.
- Margin per strip: ceil(4σ) as soon as the film Sabattier is selected and has Mackie lines (from the baked values
  only).
- `reads`: `negative.curves` (curves and fog), `frame.tile`, plus `scene_optics.light` and `halation.halo` (the
  prepass exposes via `chain_logh`). Conversely the adjacency effects (modules/adjacency) read
  `sabattier_film.mackie`: their density contains this Sabattier.
- `stage.glsl`: `sabattier_film_negative_develop` and `sabattier_film_first` (for sabattier_film_src); uniforms
  `mod_sabattier_film[0] = (on, p, q, m or 0 without texture)`, `[1] = (H₂ per layer, 0)`, `[2] = (D-max per layer, 0)`.
  The comment there still names the old field of the Sabattier stage; the shader stays unchanged in Plan 3.
- `engine.cpp`: `bake_from_pack_sabattier_film`, `pack_sabattier_film` (on = selected) and `make_prepass_sabattier_film`
  (creates `TileBlurPrepass` with `tile_blur_config_sabattier_film()` from `prepass/sabattier_film.cpp`).
- `lab.py`: plugin `SecondExposure` (`PLUGIN`, schema from `module.yaml` via `plugin_schema`), `bake_from_pack` and
  `negative_develop` (identity without `selected` in `u["manifest"]["modules"]["sabattier_film"]`; Mackie via
  `mackie` from `nlglab.effects.sabattier`). It fetches the Mackie source of the main image via `modkit.frame_prepass`
  (key = module id) and passes it as `around`; the gray reference of the strength (`core.strength`) reads the same
  source as `sabattier_film_src` of the engine.
- Tests: `test_sabattier_film.py` (lab: hook, off without selection, only declared baked values, H₂ follows strengthEv),
  parity and golden sets `warm400_sabattier`, `warm400_sabattier_mackie` (`creative`, `creative_tiled`, `recipe2`),
  `recipe2_adj_sabattier_both`, `recipe2_adj_sabattier_both_reversed`, `pack_bake_darkroom_matches_lab`,
  `pack_module_selection_sabattier`, `pack_module_ev_extremes_finite`, `film_shader_tiles_equal_whole`,
  `film_shader_region_equals_whole`.

## Files

- `module.yaml`, `stage.glsl` (hook `negative.develop` and the function `sabattier_film_first`), `engine.cpp` (baking,
  uniforms, factory `make_prepass_sabattier_film`), `lab.py` (plugin, lab reference, exact path).
- `prepass/sabattier_film.cpp`: configuration `TileBlurConfig` (texture `mackie`, σ, margin, no inputs to the module),
  provided via `tile_blur_config_sabattier_film()`.
- `prepass/sabattier_film_src.frag`: source shader, the film branch of the former `engine/shaders/mackie_src.frag`
  (without the choice via `f.mod_sabattier_paper[0].x`; the SPIR-V deliberately differs, the image is the same).
- The class `TileBlurPrepass` is a shared building block (`engine/src/film/tile_blur_prepass.{h,cpp}`).
- Imports in `lab.py` from `nlglab`: `effects.sabattier` (`mackie`, `mackie_source`, `sabattier_partial`,
  `sabattier_remaining`), `modkit` (`frame_prepass`, `lerp1d`), `modules_schema`, `pack_basis`
  (`illuminant_from_cct`), `plugin_base`, `spectral`.

## Source and License

Project documentation docs/13 §6.4 (Sabattier effect, Mackie lines as inhibition by development products). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license.
