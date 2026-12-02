# Module "dodge"

Dodge and burn (docs/13 §6.2): edge falloff and brush strokes as EV on the exposure of the print (print copy,
black-and-white paper) or on the reconstructed exposure of the scan (`e − EV · log10 2`). The module hangs on the hook `print.ev`
(order 100) and adds the value of the texture to the start value 0 of the core: `ev' = ev + print_ev(px)`. `0 + x` is exact,
the image stays the same as before the move. Source: docs/13 §6.2; method implemented independently, without third-party
code, text or figure.

Selectable (`selectable: true`, `plugin: dodge-burn`, `creative_role: darkroom`): the recipe switches dodging on via
`adjust.modules` (entry from `creative.json`), numeric values are changed by `adjust.moduleValues` (`dodge-burn.edgeEv` …).
`edges` and `strokes` cannot be set via recipes (moduleValues are numbers). On/off comes from the selection
(`PreviewTables::modules[kModule_dodge].selected`), the EV map from the table `print_ev`.

## Parameters in the pack

All parameters are `art: baked` (new baking), order and texts as in the lab plugin `nlg.op.dodge-burn`:

| Name | Path in the pack | Kind | Default | Range |
|---|---|---|---|---|
| `edge_ev` | `edgeEv` | number (EV) | 0 | −3 … 3 |
| `edge_width_mm` | `edgeWidthMm` | number (mm) | 6 | 0.5 … 20 |
| `edges` | `edges` | choice `all`, `top`, `bottom`, `left`, `right`, `top-bottom`, `left-right` | `all` | |
| `strokes` | `strokes` | list, expert | empty | |

A brush stroke in `strokes`: `points` [[x, y], …] in mm (image center = 0, y up), `radiusMm` (default 3),
`edgeMm` (2), `ev` (0.5) and `exposure` (both/soft/hard for split grade; in the viewfinder all act on both exposures).
Only `points` is required; the other fields are optional and take the defaults named. At most 16 strokes with
1 to 64 points. These limits and the validation of the strokes are `items` in the `module.yaml`; engine, lab and
Kotlin validate from this schema with the same messages.

## Baking

- Site `output` (`bake: {site: output, engine: true}`), after the other modules of the output. Function
  `bake_from_pack_dodge` (`engine.cpp`) and `bake_from_pack` (`lab.py`); until Plan 3 the block
  for `dodge-burn` at the end of `Pack::bake` or `pack_creative.apply_dodge`.
- Table `print_ev` (`bake.writes`), (1, h/4, w/4) in EV: `edgeEv · edge falloff` (`creative::edge_falloff` or
  `masks.edge_falloff`, only with `edgeEv ≠ 0`) plus Σ `ev · stroke` (`creative::stroke` or `masks.stroke`).
- No baked values (`bake.out` empty). With two dodge blocks in the recipe the first one acts
  (as formerly in `Pack::bake`).
- Exact path of the lab (`preview.bake`): `DodgeBurn.ev_map` from the plugin (in `lab.py`), written by `bake_exact`
  (called from `preview.bake`) through the same `BakeOut`; the layout of the table `print_ev` in `manifest.json` is supplied by
  `TABLE_LAYOUTS`. `ctx.extras["print_ev"]` from `DodgeBurn.prepare` remains for the output plugins (print copy, paper, scan,
  projection, standard). `test_pack_bake_modules_match_lab_bake` (`lab/tests/test_pack.py`) compares both paths.

## Variants

Entries in `creative.json` (role `darkroom`): `rand-nachbelichten` (all edges +0.7 EV, 6 mm), `himmel-nachbelichten`
(top edge +1 EV, 9 mm) and `pinsel` (without edge falloff, for brush strokes).

## Parts

- Texture `dodge_ev` (`source: baked`, r16f, 2D; binding assigned by the generator, currently 16, formerly core binding 15
  "print_ev"). `bake_dodge_ev` loads the table `print_ev` (1, h/4, w/4): width `shape[2]`, height `shape[1]`. Without a
  table the placeholder stays bound.
- `stage.glsl`: `dodge_print_ev(ev, px)`; the texture at ¼ resolution is stretched over `quarter_coord` onto the output image
  (`reads: [frame.geo]`). Uniforms `mod_dodge[0] = (an, 0, width, height of the texture)`.
- `engine.cpp`: `bake_from_pack_dodge`, `bake_dodge_ev` and `pack_dodge` (an = selected ∧ table present ∧ texture
  bound; formerly the block `u.dodge` in `FilmPass::update`).
- Viewfinder like the photo (`viewfinder: same`). The hook also applies to `paper_density_only` (input of the Mackie lines of the
  paper), as before.
- `lab.py`: plugin `DodgeBurn` (`PLUGIN`, schema from `module.yaml` via `plugin_schema`), `bake_from_pack` and
  `print_ev(ev, ctx, u)` returning (N, 1); table from `u["arrays"]["print_ev"]`, stretched onto the image with
  `ndimage.zoom` (corners on corners, like `quarter_coord`), identity without `selected` in `u["manifest"]["modules"]["dodge"]`.
  Until Plan 2b the computation lived in `PreviewRenderer._film_and_output`.
- Tests: `test_dodge.py` (lab: hook, off without selection, only declared tables, edge falloff and stroke from the
  values), `pack_bake_dodge_strokes_and_edges` (engine: stroke and edges directly at baking, equality with
  `Pack::bake`), parity cases of the creative sets with dodging (`*_rand`, `*_himmel`;
  `film_shader_creative_modules_match_lab`), `golden_pipeline` (cases `creative`, `creative_tiled`, `recipe2`),
  `pack_bake_darkroom_matches_lab`, `pack_module_selection_multi_and_dodge` and
  `film_selectable_modules_off_by_default`.

## Source and License

Project documentation docs/13 §6.2 (dodge and burn). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the license of the repository.
