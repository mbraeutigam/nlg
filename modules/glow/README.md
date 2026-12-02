# Module "glow"

Glow (docs/13 §3.1): undercorrected spherical aberration, sharp core plus halo. The halo shrinks when stopping
down: share η ∝ N⁻², radius w ∝ N⁻³, never above the value at the reference aperture. Energy-preserving convolution
PSF = (1 − η) · δ + η · K on the scene light with K = 0.6 · Gauss(w/2) + 0.4 · Gauss(w). Source: docs/13 §3.1;
implemented independently, without third-party code, text or figure.

Pure bake module (Plan 3, task 8): no `stage.glsl`, no hooks, no uniforms. The module appends an entry
`glow` to the list `scene_ops`, which the prepass `SceneOptics` (module `scene_optics`) computes over the mip pyramid on the
scene light. Selectable (`selectable: true`, `plugin: glow`, `creative_role: lens`) via `adjust.modules`;
numeric values are changed by `adjust.moduleValues` (`glow.amount`, `glow.radiusUm`, `glow.fNumberRef`). `selected` is for
information only.

## Parameters in the pack

All parameters are `art: baked`, order and texts as in the lab plugin `nlg.op.glow`:

| Name | Path in the pack | Kind | Default | Range |
|---|---|---|---|---|
| `amount` | `amount` | number (share) | 0.15 | 0 … 0.6 |
| `radius_um` | `radiusUm` | number (µm) | 400 | 20 … 3000 |
| `f_number_ref` | `fNumberRef` | number, expert | 2.8 | 1 … 22 |

## Baking

- Site `exposure` (`bake: {site: exposure, out: {}, writes: [scene_ops], engine: true}`). Function
  `bake_from_pack_glow` (`engine.cpp`) and `bake_from_pack` (`lab.py`). Until Plan 3 this was in the branch
  `plugin == "glow"` of the loop "creative blocks" of `Pack::bake` or in
  `pack_creative` (bake site `exposure`).
- q = min(1, reference aperture / aperture of the camera); without an aperture the reference aperture applies. Entry with share `amount · q²`
  and radius `radiusUm · q³`. The engine stores the kernels (r/2, r) with the weights (0.6, 0.4) and limits the
  radius to `kMaxModuleRadiusUm`. The lab stores only the radius, `scene_op` from `modules/scene_optics/lab.py` forms the kernels.
- No baked values. Each block in the recipe yields one entry, in recipe order together with diffusion and
  veil (`pack_scene_ops_in_recipe_order`). That is why the three light-source modules move together.
- Exact path of the lab (`preview.bake`): `Glow.effective` from the plugin, written through the same `BakeOut`.
- Viewfinder: no separate shader branch; the baked tables apply equally to viewfinder and photo.

## Variants

Entry in `creative.json` (role `lens`): `aura135` (share 0.22, 450 µm, reference aperture 2.8).

## Parts

- `engine.cpp`: `bake_from_pack_glow`.
- `lab.py`: plugin `Glow` (`PLUGIN`, schema from `module.yaml`) and `bake_from_pack`. Until Plan 3 the plugin lived in
  `plugins/optics_scene.py`. `scene_blur` comes from `nlglab.modkit`.
- Tests: `test_glow.py` (lab: stopping down shrinks the halo, only declared outputs, entries in order),
  `pack_scene_ops_in_recipe_order`, `pack_bake_scene_optics_matches_lab` (set `warm400_aura`),
  `pack_module_selection_toning_and_lights`, `golden_pipeline` (cases `creative`, `creative_tiled`, `recipe2`,
  among others `adj_glow_values`, `adj_optics_strong`), `lab/tests/test_k1.py`, `lab/tests/test_k2_optics.py`.

## Source and License

Project documentation docs/13 §3.1 (stray light as a mixture of Gaussian kernels). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the license of the repository.
