# Module "diffusion"

Diffusion filter in front of the lens (docs/13 §3.1): the tail follows a power law r^−k and is approximated as a sum of
Gaussian kernels (flou). The radii grow by a factor of 3 per level, the energy per scale is ∝ r^(2 − k). The
scatter angle belongs to the filter, so the radius grows with the focal length. Energy-preserving convolution
PSF = (1 − s) · δ + s · K on the scene light. Source: docs/13 §3.1; implemented independently, without third-party code,
text or figure.

Pure bake module (Plan 3, task 8): no `stage.glsl`, no hooks, no uniforms. The module appends an entry
`diffusion` to the list `scene_ops`, which the prepass `SceneOptics` (module `scene_optics`) computes on the scene light.
Selectable (`selectable: true`, `plugin: diffusion`, `creative_role: filter`) via `adjust.modules`; numeric values
are changed by `adjust.moduleValues` (`diffusion.strength` …). `selected` is for information only.

## Parameters in the pack

All parameters are `art: baked`, order and texts as in the lab plugin `nlg.op.diffusion`:

| Name | Path in the pack | Kind | Default | Range |
|---|---|---|---|---|
| `strength` | `strength` | number (share) | 0.12 | 0 … 0.6 |
| `radius_um` | `radiusUm` | number (µm) | 40 | 5 … 1000 |
| `tail` | `tail` | number | 2.5 | 2.05 … 4 |
| `levels` | `levels` | number, expert | 5 | 2 … 7 |
| `focal_length_mm` | `focalLengthMm` | number (mm), expert | 50 | 8 … 600 |

## Baking

- Site `exposure` (`bake: {site: exposure, out: {}, writes: [scene_ops], engine: true}`). Function
  `bake_from_pack_diffusion` (`engine.cpp`) and `bake_from_pack` (`lab.py`). Until Plan 3 this was in the branch
  `plugin == "diffusion"` of the loop "creative blocks" of `Pack::bake` or in
  `pack_creative` (bake site `exposure`).
- Radii `radiusUm · focalLengthMm/50 · 3^i` for i < `levels`, weights ∝ r^(2 − tail) with sum 1.
- The engine limits values from third-party recipes: levels to 1 … `kMaxModuleLevels`, radii to
  1 … `kMaxModuleRadiusUm` µm (`module_bake.h`). Invalid weights (sum not finite or ≤ 0) are an error
  ("diffusion: invalid weights"). The lab does not limit, as before.
- No baked values. Each block in the recipe yields one entry, in recipe order together with glow and veil
  (`pack_scene_ops_in_recipe_order`).
- Exact path of the lab (`preview.bake`): `Diffusion.kernel` from the plugin, written by `bake_exact` (in `lab.py`) through the same `BakeOut`.
- Viewfinder: no separate shader branch; the baked tables apply equally to viewfinder and photo.

## Variants

Entries in `creative.json` (role `filter`): `flou1-8`, `flou1-4`, `flou1-2`, `flou1` (strength 0.06 … 0.35, 40 µm,
tail 2.4) and `flou-noir1-4` (strength 0.1, 30 µm, tail 3).

## Parts

- `engine.cpp`: `bake_from_pack_diffusion`.
- `lab.py`: plugin `Diffusion` (`PLUGIN`, schema from `module.yaml`) and `bake_from_pack`. Until Plan 3 the plugin
  lived in `plugins/optics_scene.py`. `multi_scale` comes from `nlglab.modkit`.
- Tests: `test_diffusion.py` (lab: weights with sum 1, radii per level, pack path equal to `Diffusion.kernel`, only
  declared outputs), `pack_adjust_values_clamped_to_schema` (limiting and error),
  `pack_scene_ops_in_recipe_order`, `pack_bake_scene_optics_matches_lab` (set `warm400_flou`), `golden_pipeline`
  (among others `adj_diffusion_veil_values`, `adj_optics_strong`).

## Source and License

Project documentation docs/13 §3.1 (power-law tail as a sum of Gaussian kernels). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the license of the repository.
