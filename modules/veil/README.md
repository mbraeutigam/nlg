# Module "veil"

Veil (docs/13 §3.1): stray light in the lens, depending on the coating. A very wide kernel lifts the shadows and
lowers the contrast. Energy-conserving convolution PSF = (1 − g) · δ + g · Gaussian(r) on the scene light. Source:
docs/13 §3.1; implemented independently, without third-party code, text or figures.

Pure bake module (Plan 3, task 8): no `stage.glsl`, no hooks, no uniforms. The module appends an entry `veil` to the
list `scene_ops`, which the prepass `SceneOptics` (module `scene_optics`) computes on the scene light. Selectable
(`selectable: true`, `plugin: veil`, `creative_role: lens`) via `adjust.modules`; numeric values are changed via
`adjust.moduleValues` (`veil.amount`, `veil.radiusUm`). `selected` is for information only.

## Parameters in the pack

All parameters are `art: baked`, order and texts as in the lab plugin `nlg.op.veil`:

| Name | Path in the pack | Type | Default | Range |
|---|---|---|---|---|
| `amount` | `amount` | number (share) | 0.02 | 0 … 0.2 |
| `radius_um` | `radiusUm` | number (µm), expert | 6000 | 500 … 30000 |

## Baking

- Site `exposure` (`bake: {site: exposure, out: {}, writes: [scene_ops], engine: true}`). Function
  `bake_from_pack_veil` (`engine.cpp`) and `bake_from_pack` (`lab.py`). Until Plan 3 this lived in the branch
  `plugin == "veil"` of the loop "creative blocks" of `Pack::bake` and in
  `pack_creative` (bake site `exposure`) respectively.
- One kernel with weight 1; the engine limits the radius to `kMaxModuleRadiusUm` (10 000 µm, smaller than the upper
  end of the plugin range), the lab does not limit, as before.
- No baked values. Each block in the recipe yields one entry, in recipe order together with glow and diffusion
  (`pack_scene_ops_in_recipe_order`).
- Exact path of the lab (`preview.bake`): values from the plugin `Veil`, written by `bake_exact` (in `lab.py`) via the
  same `BakeOut`.
- Viewfinder: no own shader branch; the baked tables apply equally to viewfinder and photo.

## Variants

Entry in `creative.json` (role `lens`): `patina35` (share 0.035, 6000 µm).

## Parts

- `engine.cpp`: `bake_from_pack_veil`.
- `lab.py`: plugin `Veil` (`PLUGIN`, schema from `module.yaml`) and `bake_from_pack`. Until Plan 3 the plugin lived in
  `plugins/optics_scene.py`. `scene_blur` comes from `nlglab.modkit`.
- Tests: `test_veil.py` (lab: one kernel, effect in the renderer, only declared outputs),
  `pack_adjust_values_clamped_to_schema` (limit of the radius), `pack_scene_ops_in_recipe_order`,
  `pack_bake_scene_optics_matches_lab` (set `cinemanight400_patina`), `golden_pipeline` (among others
  `adj_diffusion_veil_values`, `adj_optics_strong`).

## Source and License

Project documentation docs/13 §3.1 (energy-conserving convolution with a Gaussian kernel). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the repository's license.
