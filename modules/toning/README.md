# Module "toning"

Toning of the black-and-white print (docs/13 §6.3): the silver is converted into a compound with its own spectrum.
Selenium tones the dense areas first (purple-brown), sepia with partial bleaching only highlights and midtones
(yellow-brown), iron blue uniformly with intensification and a slightly blue paper white. The spectra are
approximations after the absorption curve from the literature, normalized to 1 at 550 nm. Source: docs/13 §6.3;
implemented independently, without third-party code, text or figures.

Pure bake module (Plan 3, task 8): no `stage.glsl`, no hooks, no uniforms. The module recomputes the core table
`paper_view` (silver density → color of the print) with the spectra of the toning. The film pass reads it as without
toning. Selectable (`selectable: true`, `plugin: toning`, `creative_role: darkroom`) via `adjust.modules`, only with
black-and-white paper. Numerical values are changed via `adjust.moduleValues` (`toning.strength`, `toning.bleach`). The
text value `toner` cannot be set via recipes (moduleValues are numbers), it comes from the variant. `selected` in
`PreviewTables::modules[kModule_toning]` serves for information only.

## Parameters in the pack

All parameters are `art: baked`, order and texts as in the lab plugin `nlg.op.toning`:

| Name | Path in the pack | Type | Default | Range |
|---|---|---|---|---|
| `toner` | `toner` | choice `selen`, `sepia`, `eisenblau` | `selen` | |
| `strength` | `strength` | number (fraction) | 0.5 | 0 … 1 |
| `bleach` | `bleach` | number (fraction) | 1 | 0.05 … 1 |

## Baking

- Site `output` (`bake: {site: output, out: {}, writes: [paper_view], engine: true}`). Function
  `bake_from_pack_toning` (`engine.cpp`) and `bake_from_pack` (`lab.py`). Until Plan 3 this lived in the branch
  `kind == "paper"` of `Pack::bake` (block for `toning`) or in `pack_creative` (bake site `output`).
- The core builds `paper_view` without toning; the module recomputes the table completely. Rows 1 and 2 of
  `paper_dyes` are replaced by the spectra of the toning (`creative::toner_spectrum` or `toner_spectra` in `lab.py`)
  and of iron blue. The silver density of each support point is split into (silver, toning, paper white)
  (`creative::toning_components` or `toning_components` in `lab.py`). From that follow the remission with
  surface reflection, XYZ via `view_weights` and RGB via `toRgb`, as in the core.
- No baked values. Without black-and-white paper an error: "Toning and Sabattier on paper need a black-and-white paper"
  (engine) or "toning needs a black-and-white paper." (lab). With two toning blocks in the recipe the first one takes
  effect (as formerly in `Pack::bake`).
- Exact path of the lab (`preview.bake`): `bake_exact` in `lab.py` calls the plugin `Toning` from the chain and writes
  `paper_view` through the module's `BakeOut`. `test_pack_bake_modules_match_lab_bake` (`lab/tests/test_pack.py`)
  compares both paths.
- Viewfinder: no shader branch of its own; the baked tables apply equally to viewfinder and photo.

## Variants

Entries in `creative.json` (role `darkroom`): `selen` (strength 0.5), `sepia` (strength 1), `sepia-teil` (strength 1,
bleach 0.25) and `eisenblau` (strength 0.7).

## Parts

- `engine.cpp`: `bake_from_pack_toning`.
- `lab.py`: plugin `Toning` with `SPECTRA` and `COVER` (`PLUGIN`, schema from `module.yaml` via `plugin_schema`) and
  `bake_from_pack`. Until Plan 3 the plugin lived in `plugins/toning.py`.
- Tests: `test_toning.py` (lab: only black-and-white paper, only `paper_view` replaced and recomputed by hand, only
  declared tables, `SPECTRA` against `toner_spectra` of the same `lab.py`: exact path against pack path),
  `pack_bake_toning_toner` (engine: effect of the text value via the variants, strength 0 as without toning),
  `pack_bake_toning_direct` (engine: constructed paper with own text values, recomputed by hand),
  `pack_module_selection_toning_and_lights` (first variant wins),
  `pack_bake_darkroom_matches_lab` (sets `bwneutral400_selen`, `_sepia_teil`, `_eisenblau`), `golden_pipeline` (cases
  `creative`, `creative_tiled`, `recipe2`), `test_k2_darkroom.py::test_toning_preview_matches_exact`.

## Files

- `module.yaml`, `engine.cpp`, `lab.py` (plugin, `toner_spectra`, `toning_components`, baking, exact path).
- `toner_spectra` and `toning_components` have lived in `lab.py` since Plan 5b, task 5 and no longer in
  `nlglab.pack_creative`.
- Imports from `nlglab`: `modules_schema`, `pack_basis` (`N_D`, without a late import from the core), `plugin_base`, `spectral`.

## Source and License

Project documentation docs/13 §6.3. The spectra are approximations after the absorption curve of the toners from the technical literature; own parameter shapes, qualitative after the literature. Own implementation based on general expertise. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license.
