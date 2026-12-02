# Module "graduated"

Graduated filter in front of the lens (docs/13 §3.3). The filter is baked into a second table A (`a_lut_grad`,
exposure with filter). In the hook `exposure.model` (order 100) the module mixes the exposure without and with the
filter linearly using the gradient mask: `H = (1 − m) · H(A) + m · H(A with filter)`, exact because exposure is linear
in light. Source: docs/13 §3.3; method implemented independently, without third-party code, text or figures.

Mask (`masks.gradient` in the lab, `graduated_mask` in the shader): in mm on the film, origin at the image center, y
pointing up. `u = −x · sin(angle) + y · cos(angle) − position`, `t = clamp(u / width + 0.5, 0, 1)`, soft via
smoothstep. Reversed (sunset gradient): `m · exp(−max(u, 0) / (6 · width))`. Angle 0 = dense side at the top.

Selectable (`selectable: true`, `plugin: graduated`, `creative_role: filter`): the recipe switches the gradient on via
`adjust.modules` (entry from `creative.json`), values are changed via `adjust.moduleValues` (`graduated.angleDeg` …).
On/off comes from the selection (`PreviewTables::modules[kModule_graduated].selected`), all other values from the
baked values.

## Parameters in the pack

All parameters are `art: baked` (rebake), order and texts as in the lab plugin `nlg.op.graduated`:

| Name | Path in the pack | Type | Default | Range |
|---|---|---|---|---|
| `stops` | `stops` | number (stops) | 2 | 0 … 4 |
| `hardness` | `hardness` | choice `weich`, `hart` | `weich` | |
| `angle_deg` | `angleDeg` | number (°) | 0 | −180 … 180 |
| `position` | `position` | number (fraction of half the image height) | 0 | −1 … 1 |
| `color` | `color` | choice `neutral`, `tabak`, `blau` | `neutral` | |
| `reverse` | `reverse` | switch | off | |
| `edge_blur_mm` | `edgeBlurMm` | number (mm), expert | 1.2 | 0 … 10 |
| `f_number_ref` | `fNumberRef` | number, expert | 8 | 1 … 32 |
| `focal_length_mm` | `focalLengthMm` | number (mm), expert | 24 | 8 … 600 |

## Baking

- Site `exposure` (`bake: {site: exposure, engine: true}`), function `bake_from_pack_graduated` (`engine.cpp`) and
  `bake_from_pack` (`lab.py`); until Plan 3 the "graduated" branch in `Pack::bake` and in
  `pack_creative` (bake site `exposure`).
- Table `a_lut_grad` (`bake.writes`): table A with the weights × transmission of the filter
  (`creative::tinted_density` or `tinted_density` in `lab.py` with the grid and V(λ) of the pack path,
  weighted by luminous sensitivity to `2^−stops`).
- Baked values (`bake.out`): `angle_deg` (degrees), `offset_mm` = position · image height / 2, `width_mm` = (soft 0.30
  or hard 0.02) · image height + edge blur · focal length / f-number (f-number of the camera, otherwise `fNumberRef`),
  `soft` and `reverse` as 0/1. The function always sets all values: with two gradients in the recipe the last one
  replaces the earlier one completely (site `exposure`: every entry counts).
- Exact path of the lab (`preview.bake`): the plugin `Graduated` (in `lab.py`) folds the transmission into the
  exposure via `masked_mods`; `bake_exact` in `lab.py` (called from `preview.bake`) writes the table and the baked
  values through the same `BakeOut`; the layout of the table `a_lut_grad` in `manifest.json` comes from `TABLE_LAYOUTS`.
  `test_pack_bake_modules_match_lab_bake` (`lab/tests/test_pack.py`) compares both paths.

## Variants

Entries in `creative.json` (role `filter`): `verlauf2-weich` (2 stops, soft), `verlauf3-hart` (3 stops, hard),
`verlauf-tabak` (tobacco, soft) and `verlauf-umgekehrt` (reversed, hard).

## Parts

- Texture `graduated_a_lut` (`source: baked`, rgba16f, 3D; binding assigned by the generator, currently 7, formerly
  core binding 13 "a_lut_grad"). `bake_graduated_a_lut` loads the table `a_lut_grad` (3, n, n, n, 4) like `a_lut`:
  width `shape[3]`, height `shape[2]`, depth `shape[0] · shape[1]`. Without a table the placeholder stays bound.
- `stage.glsl`: `graduated_mask(px)` and `graduated_exposure_model(ln_h, lut, px)`; `lut` is the coordinate in the
  A-LUT, the same for both tables. Uniforms `mod_graduated[0] = (on, angle (rad), position (mm), width (mm))`,
  `[1] = (soft, reversed, 0, 0)`; `reads: [frame.geo]` for the output size and µm per pixel.
- `engine.cpp`: `bake_from_pack_graduated`, `bake_graduated_a_lut` and `pack_graduated` (on = selected ∧ table
  present ∧ texture bound).
- Viewfinder (`viewfinder: same`): same computation as in the photo. Like `expose_t`, the hook applies to every
  partial exposure (also `multi_exposure_src` of the multiple exposure).
- `lab.py`: plugin `Graduated` (`PLUGIN`, schema from `module.yaml` via `plugin_schema`), `bake_from_pack` and
  `exposure_model(ln_h, ctx, u)`; table from `u["arrays"]["a_lut_grad"]` (kept as `Lut3D` in `u["state"]`), values
  from `u["manifest"]["modules"]["graduated"]` (identity without `selected`). `ctx["lut"]` is the coordinate (N, 3) as
  in the shader; the lab derives the axes of the table (`uu`, `c1`, `c2`, grid `mi`) from it. Until Plan 2b the
  computation lived in `PreviewRenderer._expose_a`.
- Tests: `test_graduated.py` (lab: hook, off without selection, only declared tables, effect of baking),
  parity cases of the sets `warm400_verlauf`, `warm400_verlauf_tabak`, `warm400_verlauf_umgekehrt`
  (`film_shader_creative_modules_match_lab`), region (`film_shader_region_equals_whole`), `golden_pipeline`
  (cases `creative`, `creative_tiled`, `recipe2`), `pack_bake_graduated_matches_lab`,
  `pack_module_selection_generated_table` and `film_selectable_modules_off_by_default`.

## Files

- `module.yaml`, `stage.glsl`, `engine.cpp`, `lab.py` (plugin, mask, hooks, exact path).
- `tinted_density` has lived in `lab.py` since Plan 5b, task 5 (R72): the module is its only user, which is why there
  is no family package `nlglab.effects.filters`.
- Imports from `nlglab`: `masks`, `modkit` (`Lut3D`), `modules_schema`, `plugin_base`, `spectral`.

## Source and License

Project documentation docs/13 §3.3 (graduated filter). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license.
