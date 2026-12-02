# Module "fringe"

Color fringing of the lens (docs/33 N1): the dark side next to bright areas (mode 0, "highlights", purple fringing) or
next to every hard edge (mode 1, intentional) is tinted. Hook `scene.light`, order 200, on the light after the
lens, after the registration offset (`modules/misregister`) and before the lateral chromatic aberration.

For each pixel the unshifted scene is sampled on two rings (half and full width) in 8 directions:

- Mode 0: weight `smoothstep(th, 2·th, Y)` of the sample, ring 2 with 0.6; afterwards times `1 − smoothstep(th, 2·th, Y_c)`,
  so that the bright area itself stays untinted. Threshold `th = 0.18 · 2^threshold_ev`.
- Mode 1: weight `smoothstep(1, 3, log2(Y / Y_c))`, i.e. everywhere the neighborhood is 2 to 8 times brighter.

The linear sRGB is multiplied by `mix(1, color, clamp(w · strength, 0, 1))`. The color is the hue as
linear sRGB with brightness 1. With a strength above 1 (up to 3) the color is already full at the edge; the fringe
becomes wider (width · max(strength, 1)).

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `fringe.strength` | 0 | Strength 0 … 3; 0 = off | `fringe` (index 18) |
| `fringe.width_um` | 20 | Width on the film (µm, 35 mm scale) | `fringeWidthUm` (index 19) |
| `fringe.threshold_ev` | 2.5 | Mode 0: highlights from this many EV above middle gray | `fringeThresholdEv` (index 20) |
| `fringe.mode` | 0 | 0 at highlights, 1 at all hard edges | `fringeMode` (index 21) |
| `fringe.hue` | 285 | Hue of the fringe in degrees (285 violet) | `fringeHue` (index 22) |

- `stage.glsl`: `fringe_scene_light`; uniforms `mod_fringe[0] = (an, strength, width / 36000, threshold)` with
  an = strength > 0, `mod_fringe[1] = (mode, 0, 0, 0)`, `mod_fringe[2] = (color, 0)`.
- `engine.cpp`: `pack_fringe` with the helper function `hue_y1` (formerly a lambda in `FilmPass::update`).
- Viewfinder: computes like the photo (`viewfinder: same`). Without the HQ preview the color fringing is off (`without_hq: {strength: 0}`),
  as formerly `s.fringe = 0` in `without_hq`.
- `lab.py`: reference for the lab preview. Source: docs/33 N1 and the formula from the former `lens_fx` in the shader; method implemented independently, without third-party code, text or figure. The
  unshifted scene is in `u["scene"]` and is sampled bilinearly like `textureLod`
  (`nlglab.scene_sample.scene_at`).
- Together with the registration offset: formerly `lens_fx` computed both branches in one XYZ ↔ sRGB conversion. Now
  each module converts there and back. The 4-digit matrices `XYZ_TO_SRGB_L` and `SRGB_TO_XYZ_L` are not exactly inverse. In the
  golden comparison mean and p95 stay far below the threshold (at most 0.007 and 0.035 in
  `standard_everything`); individual dark or saturated pixels, however, reach up to ΔE ≈ 0.8.
- Tests: `test_fringe.py` (lab), parity cases `fringe` and `fringe_edges` (`preview-export --parity`), device test
  `lens_fringe`, golden cases `lens_fx`, `fringe_edges` and `everything`.

## Source and License

Project documentation docs/33 N1; the formula comes from the former `lens_fx` of the shader in the project. Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the license of the repository.
