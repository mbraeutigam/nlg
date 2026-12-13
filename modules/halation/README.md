# Module "halation"

Halation around bright areas (docs/08 §4): light that passes through the film and scatters back at the rear exposes the
layers a second time, mainly the red layer. The module hooks into `exposure.logh` (order 100) and adds the halation
to the exposure H = 10^log_h per layer:

    H' = H + a · strength · share_i · halo

The halo is the red-layer exposure, downscaled by f (1, 2 or 4 depending on the radius) and blurred with
0.6 · G(σ/2) + 0.4 · G(σ), σ = radius / µm per pixel. Strength a, radius and the shares per layer are baked values of
the film (pack: `halation.amount`, `halation.radiusUm`, `halation.strength`).

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `halation.strength` | 1 | Factor on the halation of the film; 0 = off | `halation` (index 11) |

- Prepass `Halation` in the folder `prepass/` (Plan 5b, task 2; formerly `engine/src/film`, `engine/shaders`):
  - `prepass/halation.h` and `prepass/halation.cpp`: the class (interface `Prepass` in engine/src/film/prepass.h,
    scope `scope: global`). It computes halation_src → halation_blur horizontally → vertically.
  - `prepass/halation_src.frag` and `prepass/halation_blur.frag`: the two shaders. The name begins with the module ID
    because all shaders share one namespace (`shader_halation_src_frag`).
  - The prepass binds the result as the module texture `halation_halo` (binding assigned by the generator, currently
    13) and reports the downscale factor and sizes (`FilmPass::set_module_texture`). When computing in strips it
    runs once for the whole image; the strips read with the global pixel center.
- halation_src exposes the scene light after the light sources via `chain_scene` → `lens_light` (hook `scene.source`,
  modules/scene_optics). Hence `reads: [scene_optics.light]`: the prepass of the light sources runs first
  (`prepass_table` topologically sorted by `reads`).
- `stage.glsl`: `halation_exposure_logh`; uniforms `mod_halation[0] = (on, a · strength, f, 0)`,
  `[1] = (share per layer r, g, b, 0)`, `[2] = (small image w, h, output image w, h)`, on = strength > 0 and the
  prepass has bound its texture.
- `engine.cpp`: `bake_from_pack_halation` (see "Baking"), `pack_halation` (baked values from
  `tables.modules[kModule_halation]`, sizes from `ModuleFrame::textures`) and `make_prepass_halation`.
- Viewfinder (`viewfinder: approx`): half the edge length, 2 × 2 exposures per small pixel, recomputed only every
  second frame. Without HQ preview `without_hq` sets the strength to 0.
- `lab.py`: reference for the lab preview (`PreviewRenderer`), called via `nlglab.gen.modules.apply_hook`;
  halo from frame N or N−1 (`prepass_source`, state in `state`). The prepass computes unrounded in float32 like
  `halation_exposure_logh` in the engine; the earlier fp16 rounding of `log_h` was dropped in Plan 5b, task 5 (R75).
- Exact path of the lab (`preview.bake`): `bake_exact` in `lab.py` writes the halation parameters (amount, radius,
  share per layer) through the same `BakeOut` as `bake_from_pack` (see "Baking").
- Tests: `test_halation.py` (lab), parity cases `halation` and `lamp_halation` (`preview-export --parity`),
  device tests `prepass_registry_has_scene_optics_and_halation` and `golden_pipeline` (cases `halation`, `all_on`,
  `tiled`).
- Method: own implementation (Gaussian blur of the red channel), no third-party sources.

## Film without anti-halation layer

Black-and-white infrared film (`modules/infrared`, kind 1) has no anti-halation layer that works in the infrared. The
weight w = `infrared.amount` · `infrared.kind` · `infrared.glow` moves the values of the film towards those of a bare base:

    share_i = a · strength · share_i + (0.25 − a · strength · share_i) · w
    radius  = radius + (230 µm − radius) · w

- **Share 0.25.** The light behind the emulsion is diffuse. A base with n = 1.5 reflects all of it beyond the critical
  angle at the back, a part 1 − 1/n² = 0.56 of a Lambertian distribution. A bit less than half of the light gets through
  the emulsion, hence 0.56 · 0.45 ≈ 0.25. This is the value of the project for the red layer of films without anti-halation
  layer (presets `cinemanight*-halo`). Infrared passes all layers alike, so every layer gets the same share.
- **Radius 230 µm.** Total reflection returns the light at 2 · thickness · tan 42° ≈ 230 µm for a base of 125 µm
  (docs/02).
- `halation_base_glow` (`prepass/halation.h`) computes w in the engine, for the uniforms and for the prepass. The lab gets
  it as the frame entry `base_glow` (`PreviewRenderer._settings`). With w = 0 nothing changes (bit-identical).

## Parameters in the pack

`plugin: halation`: the lab plugin `nlg.op.halation` (class `Halation` in `lab.py`, exact path) gets its schema
from `module.yaml` (`plugin_schema("halation")`), `schema.json` (format 2) refers to it with `"module": "halation"`.
Pack and recipe keys stay `halation.<path>` (Plan 4 switches to `<module>.<control>`).

| Parameter | Path in the plugin | Type | Effect on the device |
|---|---|---|---|
| `strength` | `amount` | live (relative) | `live:halation:rel`, factor on the preset value |
| `radius_um` | `radiusUm` | baked | `bake`: Pack::adjust_film writes film.json `halation.radiusUm` |
| `strength_red`, `_green`, `_blue` | `strength.red` … | baked | `bake`: share per layer in film.json |
| `anti_halation` | `antiHalation` | lab | lab only (also for the light leak) |
| `estimate` | `estimate` | lab | lab only |

The baked values first land in `film.json` (Pack::adjust_film or `pack_adjust.adjust_film`), ranges for clamping
come from `schema.json`; the baking (below) reads them from there.

## Baking

- Site `film` (`bake: {site: film, engine: true}`), not selectable: `bake_modules` calls the module on every bake,
  without a block and with empty values (Plan 5b, task 1). Function `bake_from_pack_halation` (`engine.cpp`) and
  `bake_from_pack` (`lab.py`); until Plan 5b the block `halation` in `Pack::bake` and `pack_bake.bake_from_pack`.
- The source is the section `halation` in `film.json` after the adjustments (`BakeContext::film` or `ctx.film`). If it
  is missing (film without halation), the module is not selected (`ModuleBakeOut::clear` or `BakeOut.clear`);
  `selected` here means "data present".
- Baked values (`bake.out`): `amount` (strength a of the film), `radius_um` (radius in µm), `strength` (3, share per
  layer). No table (`bake.writes` empty).
- Manifest: `modules.halation = {selected, values}`. A manifest with the key `halation` at the top level
  (before Plan 5b) is rejected by the engine ("stale manifest, rebake").

## Source and License

Project documentation docs/08 §4 (halation as Gaussian blur of the red channel). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license.
