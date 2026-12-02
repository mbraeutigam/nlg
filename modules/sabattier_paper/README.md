# Module "sabattier_paper"

Sabattier on black-and-white paper (docs/13 §6.4): flash during the development of the print, through the already
developed silver. The module hooks into `print.paper` (order 100) and computes from the paper density D

    d₁τ = p · D,   exposure per emulsion = flash · 10^(−d₁τ) · (1 − d₁τ / D-max) with t00 and t5,
    d₂ = q · D-max · (1 − e^(−(E_hard + E_soft) / D-max)),   D' = min(D + d₂, D-max)

with Mackie lines d₂ ← d₂ · e^(−m · max(0, G ⊛ d₁τ − d₁τ)). p, q, flash, times, m and the width come from the
module's baked values (`bake.out`: `p`, `q`, `flash`, `t`, `mackie`, `mackie_um`), D-max (`paper_dmax`) and the
gammas of the emulsions from the core (`f.paper`).
Source: docs/13 §6.4; method implemented independently, without third-party code, text or figures.

Selectable (`selectable: true`, `plugin: second-exposure-paper`, `creative_role: darkroom`, `exclusive: sabattier`): the
recipe switches the paper Sabattier on via `adjust.modules` (entry from `creative.json`), numerical values are changed
via `adjust.moduleValues` (`second-exposure-paper.strengthEv` …). On/off comes from the selection
(`PreviewTables::modules[kModule_sabattier_paper].selected`). Excludes modules/sabattier_film: if both are
selected, this module remains (later bake site `output`), in both orders.

## Parameters in the pack

All parameters are `art: baked` (rebake), order and texts as in the lab plugin `nlg.op.second-exposure-paper`:

| Name | Path in the pack | Type | Default | Range |
|---|---|---|---|---|
| `tau` | `tau` | number (fraction of the development) | 0.4 | 0.1 … 0.9 |
| `strength_ev` | `strengthEv` | number (EV, relative to the gray card) | 2 | −4 … 8 |
| `mackie` | `mackie` | number (strength of the Mackie lines) | 3 | 0 … 10 |
| `mackie_um` | `mackieUm` | number (µm, expert) | 70 | 10 … 300 |

## Baking

- Site `output` (`bake: {site: output, engine: true}`), in the black-and-white paper. Function
  `bake_from_pack_sabattier_paper` (`engine.cpp`) and `bake_from_pack` (`lab.py`); until Plan 3 the block for
  `second-exposure-paper` in the branch `kind == "paper"` of `Pack::bake` or `pack_creative` (bake site `output`).
- Without a black-and-white paper an error with the previous message: engine "Toning and Sabattier on paper need a
  black-and-white paper", lab "sabattier_paper needs a black-and-white paper." (formerly with the name of the block,
  `sabattier-papier`).
- Baked values (`bake.out`): `p` = p(τ), `q` = p(1 − τ), `flash` (4) = exposure of the clear area (sum of the kernels
  `output_array("kernels")`) · f, f chosen so that the flash alone would give the gray-card density 0.745 (80
  bisections), then · 2^strengthEv; `t` (2) = paper times 00 and 5 (`BakeContext.so_far.paper_times`, in the lab
  `so_far["output"]["times"]`) · `autoScale` of the pair; `mackie`, `mackie_um` (limited to the range
  10 … 300 µm of `module.yaml` in the engine). No table (`bake.writes` empty).
- With two paper Sabattier blocks in the recipe the first one takes effect (as formerly in `Pack::bake`).
- Exact path of the lab (`preview.bake`): `SecondExposurePaper.p`, `.q`, `.flash`, `.t` from the plugin (in `lab.py`),
  written by `bake_exact` (called from `preview.bake`) through the same `BakeOut`.
  `test_pack_bake_modules_match_lab_bake` (`lab/tests/test_pack.py`) compares both paths.

## Variants

Entry in `creative.json` (role `darkroom`): `sabattier-papier` (τ 0.5, 0 EV, Mackie 3, 70 µm).

## Parts

- Viewfinder: `viewfinder: same`, the viewfinder computes the paper Sabattier like the final development (including the
  prepass).
- Prepass `TileBlurPrepass` (shared building block in engine/src/film/tile_blur_prepass.h, scope per strip,
  `scope: tile`) with the configuration from `prepass/sabattier_paper.cpp`: `prepass/sabattier_paper_src.frag` computes
  over the whole chain (`chain_film(…, true)`: paper density before `print.paper`, with adjacency effects, grain and
  dodge and burn) the first image `sabattier_paper_first(D)`; adj_blur blurs it. Active when selected ∧ `mackie` > 0.
  It binds the result as the module texture `sabattier_paper_mackie` (rgba16f, binding assigned by the generator,
  currently 17). When it does not compute, it unbinds the texture (only on change), and m becomes 0.
- Margin per strip: ceil(4σ) as soon as the paper Sabattier is selected and has Mackie lines (from the baked values
  only).
- `reads`: `print.paper` here is the read name of the core (`f.paper`, `f.paper2`, `paper_view`) and at the same time
  the module's own hook; the "not from the future" check allows the same hook. Also `frame.tile`, `negative.density`
  and `print.ev` (the prepass computes the chain up to the paper density) and the textures of all prepasses before it
  (`scene_optics.light`, `halation.halo`, `sabattier_film.mackie`, `adjacency.blurred`). This makes this prepass run
  after the adjacency effects. `test_sabattier_paper.py` checks that `f.paper` without `print.paper` in `reads` is
  rejected.
- `stage.glsl`: `sabattier_paper_print_paper` and `sabattier_paper_first` (for sabattier_paper_src); uniforms
  `mod_sabattier_paper[0] = (on, p, q, m or 0 without texture)`, `[1] = flash (4 exposures)`,
  `[2] = (t00, t5, paper D-max, 0)`. The comment there still names the old field of the Sabattier stage; the shader
  stays unchanged in Plan 3.
- `engine.cpp`: `bake_from_pack_sabattier_paper`, `pack_sabattier_paper` (on = selected) and
  `make_prepass_sabattier_paper` (creates `TileBlurPrepass` with `tile_blur_config_sabattier_paper()` from
  `prepass/sabattier_paper.cpp`).
- `lab.py`: plugin `SecondExposurePaper` (`PLUGIN`, schema from `module.yaml` via `plugin_schema`), `bake_from_pack`
  and `print_paper` (identity without `selected` in `u["manifest"]["modules"]["sabattier_paper"]`; Mackie via
  `mackie` from `nlglab.effects.sabattier`). It fetches the Mackie source of the main image via `modkit.frame_prepass`
  (key = module id) and passes it as `around`; the gray reference of the strength (`core.strength`) reads the same
  source as `sabattier_paper_src` of the engine.
- Tests: `test_sabattier_paper.py` (lab: hook, off without selection, only declared baked values, error without
  black-and-white paper, flash from the gray card), parity and golden sets `bwneutral400_sabattier_papier`,
  `bwneutral400_sabattier_papier_mackie` (`creative`, `creative_tiled`, `recipe2`), `recipe2_adj_sabattier_both`,
  `recipe2_adj_sabattier_both_reversed`, `pack_bake_darkroom_matches_lab`, `pack_module_selection_sabattier`,
  `film_shader_tiles_equal_whole`, `film_shader_region_equals_whole`.

## Files

- `module.yaml`, `stage.glsl` (hook `print.paper` and the function `sabattier_paper_first`), `engine.cpp` (baking,
  uniforms, factory `make_prepass_sabattier_paper`), `lab.py` (plugin, lab reference, exact path).
- `prepass/sabattier_paper.cpp`: configuration `TileBlurConfig` (texture `mackie`, σ, margin, no inputs to the module),
  provided via `tile_blur_config_sabattier_paper()`.
- `prepass/sabattier_paper_src.frag`: source shader, the paper branch of the former `engine/shaders/mackie_src.frag`
  (without the choice via `f.mod_sabattier_paper[0].x`; the SPIR-V deliberately differs, the image is the same).
- The class `TileBlurPrepass` is a shared building block (`engine/src/film/tile_blur_prepass.{h,cpp}`).
- `paper_density` (paper density from the pack) has lived in `lab.py` since Plan 5b, task 5 and no longer in
  `nlglab.pack_creative`.
- Imports in `lab.py` from `nlglab`: `effects.sabattier` (`mackie`, `mackie_source`, `sabattier_partial`,
  `sabattier_remaining`), `modkit` (`frame_prepass`), `modules_schema`, `plugin_base`.

## Source and License

Project documentation docs/13 §6.4 (Sabattier effect, Mackie lines as inhibition by development products). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license.
