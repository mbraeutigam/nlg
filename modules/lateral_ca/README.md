# Module "lateral_ca"

Lateral chromatic aberration of the lens (docs/33 §3.1): every wavelength is imaged with its own magnification. Each
film layer sees the scene image smeared across the wavelengths, weighted by light source × sensitivity of the layer,
and exposes its own image. Source: docs/33 §3.1; method implemented independently, without third-party code, text
or figures. Hook `scene.layers`, order 100: the module fills the layer light `L.layer[]` and `L.ca_w` of the core
(`LensLight`), after the light sources and the modules in the hook `scene.light` (register offset, color fringing).
Without the module every layer equals `L.xyz`; `exposure_layers` and `neutral_color` read the layers as before. With
the module switched on, the lab photo always computes per layer (with clamping ≥ 0); the shader takes the path of the
single exposure when `L.ca_w == 0` (image center). That was already the case before the move.

Offset of an image point against the d line: `s · D(λ) · ((1 − m) · h · g(h) + m · R)` with image height h (corner = 1),
`g(h) = (1 − q) + q · h²`, share m of a decentered element and corner radius R. D(λ) is the dispersion shape of the
lens type in x = 1/λ² (singlet, achromat, apochromat). From it a distribution over D arises per layer. The photo
samples it with up to 48 samples at most 1 px apart, each at the centroid of its share. A cap limits shifted light that
is much brighter or darker than the image point. Below 0.25 px total offset the image point is computed as without,
from 0.5 px fully, in between smoothly (`L.ca_w`).

The result lies on the light after the lens with `keep_light` (difference to the unshifted scene, never below the ratio form; `film_common.glsl`):
`L.layer[l] = keep_light(L.xyz, scene + L.ca_w · (layer image − scene), scene)`. This way the softness of light sources is preserved. The module
is deliberately coupled to the light after the light sources: `reads: [scene.xyz, scene.light]` (`scene.light` is the
read name for `L.xyz`; without it the generator aborts).
The defect remains until the technical fix; the module changes nothing about it.

Single emulsion: a black-and-white material has one emulsion instead of three film layers, so there is one image and no
color fringe. The share of the emulsion moves the normalized distribution of each layer to that of the emulsion, the shares
of the red, green and blue layer by its weights. At share 1 only one image is computed; it replaces `L.xyz` and all layers,
and `L.ca_w = 0` lets the core expose it once, in the photo and in the viewfinder. Share 0 changes nothing.

| Emulsion | Share | Weights on red, green, blue |
|---|---|---|
| Wet plate (`collodion`) | `amount` | `PLATE_W_BLUE` … `PLATE_W_ORTHO` by `ortho` |
| Paper of the photo booth (`sequence`, kind 4) | 1 | `PLATE_W_ORTHO` |
| Black-and-white infrared film (`infrared`) | `amount` · `kind` | `INFRARED_BASE` 0.6, 0.3, 0.1: mostly red light |

With several of them on, the largest share wins. At the same share it is the first in the table (the order of the hook
`exposure.light`), because its light reaches the others already neutral. False color infrared (`kind` 0) has three layers
and keeps its fringes. Lab: `plate(u)` in the `lab.py` of these modules, frame entry `plate`; engine: `ca_plate_of`.

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `lateral_ca.strength` | 0 | Magnification of red against green in the corner in ‰ (blue opposite); 0 = off | `lateralCa` (index 15) |
| `lateral_ca.center` | 0 | Share of a decentered element (0 … 1), constant offset across the whole image | `lateralCaCenter` (index 39) |
| `lateral_ca.color_inner` | 0.75 | no effect | `lateralCaColorInner` (index 40) |
| `lateral_ca.color_outer` | 0.66 | no effect | `lateralCaColorOuter` (index 41) |
| `lateral_ca.type` | 0 | Lens type: 0 singlet, 1 achromat, 2 apochromat | `lateralCaType` (index 42) |
| `lateral_ca.profile` | 1 | Profile: 0 ∝ image height (1st order) … 1 ∝ image height³ (3rd order) | `lateralCaProfile` (index 43) |

`color_inner` and `color_outer` (formerly color strength inner/outer) have had no effect since 2026-11-12. They stay as
`live` controls so that the control table and old recipes remain unchanged.

- `stage.glsl`: `lateral_ca_scene_layers` (photo) and `lateral_ca_scene_layers_viewfinder` (viewfinder), plus the
  helper functions `lateral_ca_*` and the constants `LATERAL_CA_*` (formerly `ca_*` and `CA_*` in `film_common.glsl`,
  moved verbatim). Uniforms `mod_lateral_ca[102]`:
  - `[0] = (on = strength ≠ 0: 1, with a full single emulsion 2, s = strength · 1e-3, q = clamp(profile, 0, 1), m = clamp(decentered element, 0, 1))`
  - `[1 … 27]` distribution (`LATERAL_CA_CDF`), `[28 … 54]` first moment (`LATERAL_CA_MOM`), per layer l from index
    36 · l
  - `[55]` lo, `[56]` hi (`LATERAL_CA_LO`, `LATERAL_CA_HI`): xyz per layer, w over all layers including the d line
  - `[57 … 101]` viewfinder samples (`LATERAL_CA_TAP`), per layer 2 + 4 + 8 + 16 of them as (D, weight)
- `engine.cpp`: `pack_lateral_ca` with `ca_raw`, `ca_scale`, `CaKernels`, `ca_kernels` (formerly in `film_pass.cpp`).
  Distributions and samples depend only on the layer weights of the tables, the lens type and the single emulsion. They live in
  the intermediate state `ModuleFrame::caches[kModule_lateral_ca]` (key = lens type, share and weights of the emulsion behind
  the data) and are recomputed only when it
  changes, not in every viewfinder frame. `FilmPass::create` clears the intermediate state (new tables).
- Viewfinder (`viewfinder: approx`): fixed samples precomputed on the CPU from the same distribution in four levels
  (2, 4, 8, 16), the level per image point chosen by the span; always all three layers. In the viewfinder
  (`NLG_VIEWFINDER`) `exposure_layers` computes `expose()` only once and applies the layer ratio to it. Without HQ
  preview the lateral chromatic aberration is off (`without_hq: {strength: 0}`, formerly `s.lateral_ca = 0` in
  `without_hq`).
- `lab.py`: `scene_layers` puts `layer_scenes` from `ca.py` (helper file of the module) onto the light after the lens
  like the shader. The layer light is a dict in the lab with `xyz`, `ca_w` and `layer`. `ca_w` is 1 as soon as the
  module computes; the soft onset is already contained in `layer`. Source: docs/33 §3.1, dispersion shapes after
  Conrady (1929) and Kingslake (1978); method implemented independently, without third-party code, text or figures,
  no glass or lens data. The lab does not mirror the viewfinder levels; the device test
  `lens_lateral_ca_viewfinder_matches_photo` checks them against the photo.
- Tests: `test_lateral_ca.py` (lab, including the physics of the approximation),
  `test_gen_modules.py::test_lateral_ca_declares_light_coupling`, parity cases `lateral_ca*`
  (`preview-export --parity`), device tests `lens_lateral_ca*`, `lens_collodion_no_color_fringes`, `lens_single_emulsion_no_color_fringes` and `viewfinder_without_hq_skips_extras_and_ca`,
  golden cases `all_on`, `tiled`, `strength_half`, `viewfinder_ca` and `everything`.

## Source and License

Project documentation docs/33 §3.1. The dispersion shapes follow Cauchy (1836, docs/33 §3.1), Conrady (1929) and Kingslake (1978); only formulas are taken over (docs/39), no text or figure passages and no glass or lens data. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license.
