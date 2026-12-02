# Module "adjacency"

Adjacency effects of development (docs/02 §2.4, docs/12 M4): next to a dense area the developer is exhausted, so at the
edge the dense side becomes denser and the thin side thinner. The module hangs on the hook `negative.density` (order 200)
and computes per layer

    D' = max(D + a · strength · (D − G_σ ⊛ D), 0),   σ = radiusUm / µm per pixel

The amount a and the radius per layer are baked values of the film (baked values `amount`, `radius_um` of the module,
see "Baking"). As in the lab only for σ ≥ 0.5 pixel (otherwise a = 0 for that layer).
Source: docs/02 §2.4; method implemented independently (Gaussian blur of the density), without third-party code, text or
figure.

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `adjacency.strength` | 1 | Factor on the adjacency effects of the film; 0 = off | `adjacency` (index 12) |

- Prepass `TileBlurPrepass` (shared block in engine/src/film/tile_blur_prepass.h, interface `Prepass`,
  scope per strip, `scope: tile`) with the configuration from `prepass/adjacency.cpp` (`TileBlurConfig`: texture,
  source shader, σ, margin, input a): `prepass/adjacency_src.frag` computes the density up to `negative.develop` (chain
  `chain_negative_develop`, i.e. including light sources, halation and film Sabattier with Mackie lines), adj_blur blurs it
  horizontally and vertically. It binds the result
  as the module texture `adjacency_blurred` (rgba16f, binding assigned by the generator, currently 15) and reports a per
  layer as the input `amount` (3 values, `FilmPass::set_module_inputs`).
- If the prepass does not compute (film without adjacency effects, control 0, all σ < 0.5 pixel), it releases the texture
  (a descriptor write only on change) and sets a = 0. Each instance keeps the "bound" flag itself.
- Margin per strip (`tile_margin_px`): ceil(max 4σ) over the layers as soon as the film has adjacency effects, also with
  control 0 (upper bound from the tables, contract in `prepass.h`).
- `reads`: `negative.develop` and `frame.tile`, plus the textures of the prepasses before it (`scene_optics.light`,
  `halation.halo`, `sabattier_film.mackie`). The Mackie lines of the paper (modules/sabattier_paper) conversely read
  `adjacency.blurred`; this determines the order of the prepasses.
- In the hook `negative.density` between color crossover (modules/crossover, order 100) and grain (modules/grain, order 300).
- `stage.glsl`: `adjacency_negative_density`; uniform `mod_adjacency[0] = (an, a_r · s, a_g · s, a_b · s)`, an =
  texture bound ∧ control > 0.
- `engine.cpp`: `bake_from_pack_adjacency` (see "Baking"), `pack_adjacency` and `make_prepass_adjacency` (creates
  `TileBlurPrepass` with `tile_blur_config_adjacency()` from `prepass/adjacency.cpp`). The prepass reads the
  baked values from `tables.modules[kModule_adjacency]`.
- Viewfinder (`viewfinder: same`); without the HQ preview `without_hq` sets the strength to 0.
- `lab.py`: reference for the lab preview, called via `nlglab.gen.modules.apply_hook`. The density after
  `negative.develop` (`dens_src`) is supplied by the core as an image value, only for the duration of `negative.density`;
  the module blurs it and reads it with `u.get("dens_src")`.
- Exact path of the lab (`preview.bake`): `bake_exact` in `lab.py` writes the amount (times preset scale) and the radius per
  layer through the same `BakeOut` as `bake_from_pack` (see "Baking").
- Tests: `test_adjacency.py` (lab), parity case `adjacency` (`preview-export --parity`, control `adjacency.strength`),
  device tests `golden_pipeline` (cases `all_on`, `tiled`, `everything`, `everything_tiled`),
  `film_tile_margin_independent_of_strength`, `prepass_registry_has_all`, `tile_blur_prepass_kinds_match_modules`.

## Parameters in the pack

`plugin: adjacency`: The lab plugin `nlg.op.adjacency` (class `Adjacency` in `lab.py`, exact path) gets its
schema from `module.yaml` (`plugin_schema("adjacency")`), `schema.json` (format 2) points to it with `"module": "adjacency"`.
Pack and recipe keys remain `adjacency.<path>` (Plan 4 switches to `<module>.<control>`).

| Parameter | Path in the plugin | Kind | Effect on the device |
|---|---|---|---|
| `amount_red`, `_green`, `_blue` | `amount.red` … | baked | `bake`: amount per layer in film.json, times preset scale `adjacency.scale` |
| `radius_um_red`, `_green`, `_blue` | `radiusUm.red` … | baked | `bake`: radius per layer in film.json |
| `strength` | `scale` | live (relative) | `live:adjacency:rel`, factor on the preset value |

The baked values land in `film.json` first (Pack::adjust_film or `pack_adjust.adjust_film`); the special case "amount
times preset scale" stays there in the core code. Baking (below) reads them from `film.json`.

## Baking

- Site `film` (`bake: {site: film, engine: true}`), not selectable: `bake_modules` calls the module on every bake,
  without a block and with empty values (Plan 5b, task 1). Function `bake_from_pack_adjacency` (`engine.cpp`)
  and `bake_from_pack` (`lab.py`); until Plan 5b the block `adjacency` in `Pack::bake` or `pack_bake.bake_from_pack`.
- The source is the section `adjacency` in `film.json` after the adjustments (`BakeContext::film` or `ctx.film`). The
  amount is already multiplied there by the preset scale (`adjacency.scale`, Pack::adjust_film). If the section is missing,
  the module is not selected (`ModuleBakeOut::clear` or `BakeOut.clear`); `selected` here means "data present".
- Baked values (`bake.out`): `amount` (3, amount a per layer), `radius_um` (3, radius per layer in µm). No table.
- Manifest: `modules.adjacency = {selected, values}`. A manifest with the key `adjacency` at the top level
  (before Plan 5b) is rejected by the engine ("stale manifest, rebake").

## Files

- `module.yaml`, `stage.glsl` (hook `negative.density`), `engine.cpp` (baking, uniforms, factory `make_prepass_adjacency`),
  `lab.py` (lab reference and exact path).
- `prepass/adjacency.cpp`: configuration `TileBlurConfig` (texture, σ, margin, amount a as input `amount`), provided
  via `tile_blur_config_adjacency()`.
- `prepass/adjacency_src.frag`: source shader, until Plan 5b `engine/shaders/dens_src.frag` (SPIR-V unchanged).
- The class `TileBlurPrepass` lives as a shared block in `engine/src/film/tile_blur_prepass.{h,cpp}` (formerly
  `adjacency.{h,cpp}`); `adj_blur.frag` stays central.

## Source and License

Project documentation docs/02 §2.4 and docs/12 M4 (adjacency effect as a Gaussian blur of the density). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the license of the repository.
