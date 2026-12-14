# 48 – Effects Wave 2

State of 9.12.2026.

**Basis:**
- docs/47: the first wave of effect modules (13 modules, look card section "Spezialeffekte").
- docs/46: modules (structure, hooks, generator, §5.3 depth of the scene).
- docs/33: new blocks (the list of ideas).
- docs/34: Simple mode and the look card.
- docs/39: patent review (§23 coma).
- docs/12 §6: parity engine ↔ lab.

## 1. Result in brief

- 8 new effect modules in `modules/<id>/`: `ground_fog`, `distortion`, `coma`, `solarization`, `cyanotype`, `scanner`, `projector`, plus the new controls `dolly` and `protect` (added 9.12.2026) in the existing module `zoom_burst`.
- Same structure as in docs/47: `module.yaml`, `README.md`, `lab.py`, `engine.cpp`, `stage.glsl`, `test_<id>.py`. All controls default to "off", so a film looks as before until an effect is switched on.
- All modules have exact parity cases (`compare: exact`).
- The look card now has 20 checkboxes (§3). `newton` was removed earlier on 9.12.2026 (docs/47).
- All modules are own implementations. No third-party code is taken over (§6).
- Two modules read the depth map (`scene.depth`): `ground_fog` and `zoom_burst` (`dolly`). They follow docs/46 §5.3 (§2.2 here).

## 2. The modules

### 2.1 Table

Columns as in docs/47 §2. **Checkbox** is the value that `SpecialEffects.ALL` sets.

| Module id | German label | Hook / order | What it simulates | Checkbox value | Viewfinder | Parity |
|---|---|---|---|---|---|---|
| `ground_fog` | Bodennebel | `scene.light` 12 | Fog lying low over the ground: white, densest at the ground, thin above. Distant ground fades into a bright band, objects fade at their bottom. | `ground_fog.density` 0.6 | same | exact |
| `zoom_burst` (new controls `dolly`, `protect`) | Zoomeffekt | `scene.light` 30 | Unchanged module (docs/47). `dolly` makes it a camera moving forward: near objects streak more than far ones. `protect` keeps the center free of streaks. | `zoom_burst.amount` 0.15 (`dolly` and `protect` are not set by the card) | approx | exact |
| `coma` | Koma | `scene.light` 350 | Seidel coma: light points towards the edge become comets with a tail pointing outwards. | `coma.amount` 0.5 | approx (12 taps instead of 32) | exact |
| `distortion` | Verzeichnung | `scene.light` 450 | Radial lens distortion: barrel (negative) or pincushion (positive). Geometric remap, no blur. | `distortion.amount` −0.3 (barrel) | same | exact |
| `solarization` | Solarisation | `exposure.logh` 200 | True solarization: above a turnover exposure the density of the film falls again. | `solarization.amount` 1 | same | exact |
| `cyanotype` | Cyanotypie | `print.color` 450 | Iron blueprint: monochrome Prussian blue on paper white, soft curve, optional tea toning. | `cyanotype.amount` 1 | same | exact |
| `scanner` | Scanner | `aging.color` 620 | Film scanner with a line CCD: faint streaks along the scan direction and read noise in dark parts. | `scanner.amount` 1 | same | exact |
| `projector` | Diaprojektion | `aging.color` 680 | Slide on a screen: bright hotspot, warm lamp light, fine screen texture. | `projector.amount` 1 | same | exact |

Further controls (all with German and English labels in the `module.yaml`):

| Module | Further controls |
|---|---|
| `ground_fog` | `thickness` (0.5, range 0.1 … 3, scale height in units of the camera height), `horizon` (0.45, 0 = top, 1 = bottom of the upright frame), `brightness` (2 EV over middle grey, range −3 … 5, expert); input `orientation` (EXIF code 1, 3, 6, 8, default 1) |
| `zoom_burst` | `dolly` (0, range 0 … 1: 0 = zoom, 1 = far objects keep their scale; reads `scene.depth`, `depth_when: dolly`); `protect` (0, range 0 … 0.9, level basic, added 9.12.2026: 0 = off; label „Mitte schützen“ / Protect center); `center_x`, `center_y` as before |
| `coma` | `length` (0.03, range 0.01 … 0.06, comet length in the corner at amount 1 in half diagonals, expert) |
| `distortion` | `kind` (0, range 0 … 3, added 12.12.2026 in docs/50 wave 3: 0 lens, 1 fisheye, 2 circular fisheye, 3 swing-lens cylinder; for 1 … 3 `amount` sets the field angle, `modules/distortion/README.md`); `shift_v`, `shift_h` (0, range −1 … 1, added 13.12.2026 in docs/50 #7: converging lines made parallel); input `orientation` |
| `solarization` | `threshold` (turnover, 4 EV over middle grey of the film, range 1 … 10) |
| `cyanotype` | `contrast` (1, range 0.5 … 2), `tea` (0, range 0 … 1, tannin toning) |
| `scanner` | `streaks` (0.5), `shadow_noise` (0.5) |
| `projector` | `hotspot` (0.4), `warmth` (0.25, share of the 3200 K lamp color left after adaptation) |

### 2.2 Depth and orientation

- **Depth:** `ground_fog` (`depth_when: density`) and `zoom_burst` (`depth_when: dolly`) read `scene.depth` (1 = near, 0 = far). The app estimates the depth while the control is not 0 (docs/46 §5.3). Without a map (missing file, no map yet, release build) the modules keep a fallback:
  - `ground_fog`: flat ground below the horizon (distance from a soft band at the horizon, no edge), backdrop above it.
  - `zoom_burst`: the streaks stay uniform (same as without `dolly`).
- **Orientation:** like `haze`, `ground_fog` has the input `orientation` (EXIF code of the photo). The film pass runs on the unrotated sensor image, so the module needs it to find "up". The app sets it in the development (`set_scene_orientation` in `engine/src/develop/develop.cpp`) and in the viewfinder (`ViewfinderController.pushOrientation`, from `DeviceOrientation.exif`). Both set it for every module with this input.
- **`motion_blur` and `zoom_burst` rule:** the changes of earlier modules are kept with `keep_light(xyz, result, scene_xyz(p))` (difference, never below the ratio form).

## 3. Look card integration

Since 14.12.2026 the checkboxes are gone: the look card shows only active effects and adds others through a sheet (docs/51 §4, §9.3). The values below still apply.

Source: `core/lookui/.../SpecialEffects.kt`. Behavior as in docs/47 §3. The list has 48 rows now, with `alt_print`, `gum_print`, `gravure`, `daguerreotype`, `hand_color`, `redscale`, `two_color`, `trichrome`, `halftone`, `screen_print`, `posterize`, `bas_relief`, `texture_screen`, `carrier_border`, `anthotype`, `opalotype`, `photocopy`, `spirit_copy`, `edge_smear`, `light_rays`, `mordancage`, `chromo_litho`, `dye_transfer`, `image_transfer`, `tone_line`, `sequence`, `lantern_slide` and `metal_toning` from docs/50 (the list is filtered to modules that exist in `ModuleCatalog`). Since 12.12.2026 the rows stand under four sub-headings (docs/50 §4, `EffectGroup`). Each row names the extra controls (`extras`) that appear below the strength slider while the checkbox is on.

| # | Row | Sub-heading | Extra controls when on |
|---|---|---|---|
| 1 | `haze` | Optik | `horizon` |
| 2 | `ground_fog` | Optik | `thickness`, `horizon` |
| 3 | `light_rays` (docs/50 #4) | Optik | `length`, `sun_x`, `sun_y` |
| 4 | `prism` | Optik | `offset`, `angle` |
| 5 | `edge_smear` (docs/50 #1) | Optik | `clear`, `length_mm`, `angle` |
| 6 | `lens_ghosts` | Optik | `coating` |
| 7 | `anamorphic` | Optik | `length` |
| 8 | `distortion` | Optik | `kind`, `shift_v`, `shift_h` (the row stays on with a shift alone) |
| 9 | `coma` | Optik | `length` |
| 10 | `motion_blur` | Optik | `angle`, `parallax` |
| 11 | `zoom_burst` | Optik | `protect`, `dolly` |
| 12 | `sequence` (docs/50 #41 to #45) | Optik | `kind`, `slit`, `reverse` |
| 13 | `collodion` | Film | `ortho`, `edge` |
| 14 | `daguerreotype` (docs/50 P7) | Film | `tarnish` |
| 15 | `infrared` | Film | `kind`, `foliage`, `glow` |
| 16 | `redscale` (docs/50 F1) | Film | `ev` |
| 17 | `solarization` | Film | `threshold` |
| 18 | `autochrome` | Film | `kind`, `grain_um` |
| 19 | `two_color` (docs/50 F3) | Film | `balance` |
| 20 | `trichrome` (docs/50 C1) | Film | `interval_s` |
| 21 | `reticulation` | Film | `cell_um` |
| 22 | `uneven_dev` | Film | `surge` |
| 23 | `lith` | Abzug & Druck | `contrast`, `warmth` |
| 24 | `metal_toning` (docs/50 #16 to #19) | Abzug & Druck | `kind` |
| 25 | `posterize` (docs/50 #9) | Abzug & Druck | `tones`, `soft` |
| 26 | `bas_relief` (docs/50 #11) | Abzug & Druck | `shift_mm`, `angle` |
| 27 | `tone_line` (docs/50 #10) | Abzug & Druck | `width_mm`, `threshold` |
| 28 | `mordancage` (docs/50 #14) | Abzug & Druck | `lift`, `shift_mm`, `veil_mm` |
| 29 | `alt_print` (docs/50 P1) | Abzug & Druck | `kind`, `contrast` |
| 30 | `anthotype` (docs/50 #25) | Abzug & Druck | `kind`, `sun` |
| 31 | `gum_print` (docs/50 P2) | Abzug & Druck | `kind`, `coats`, `pigment` |
| 32 | `gravure` (docs/50 P3) | Abzug & Druck | `kind`, `warmth`, `plate_mark` |
| 33 | `dye_transfer` (docs/50 #31) | Abzug & Druck | `contrast`, `saturation` |
| 34 | `chromo_litho` (docs/50 #30) | Abzug & Druck | `tones`, `saturation` |
| 35 | `cyanotype` | Abzug & Druck | `contrast`, `tea` |
| 36 | `opalotype` (docs/50 #33) | Abzug & Druck | `soft`, `spread_mm` |
| 37 | `hand_color` (docs/50 P6) | Abzug & Druck | `saturation` |
| 38 | `texture_screen` (docs/50 #12) | Abzug & Druck | `kind`, `pitch_mm` |
| 39 | `halftone` (docs/50 P4) | Abzug & Druck | `kind`, `lpi` |
| 40 | `screen_print` (docs/50 P5) | Abzug & Druck | `inks`, `hue_first`, `hue_second` |
| 41 | `photocopy` (docs/50 #38) | Abzug & Druck | `contrast`, `streaks` |
| 42 | `spirit_copy` (docs/50 #39) | Abzug & Druck | `run`, `fade` |
| 43 | `instant_chem` | Abzug & Druck | `cast` |
| 44 | `image_transfer` (docs/50 #40) | Abzug & Druck | `bleed`, `dropout` |
| 45 | `carrier_border` (docs/50 #13) | Abzug & Druck | `width_mm`, `rough` |
| 46 | `lantern_slide` (docs/50 #47) | Präsentation | `mask_mm`, `corner`, `tape_mm` |
| 47 | `scanner` | Präsentation | `streaks`, `shadow_noise` |
| 48 | `projector` | Präsentation | `hotspot`, `warmth` |

- **Two-sided control:** `distortion.amount` is the first control with a negative checkbox value (−0.3 = barrel). The slider covers −1 … 1. The row is on if the value is not 0 (`abs`), so barrel and pincushion both count as on.
- **Extra controls:** range, label and default come from the generated `ModuleCatalog` and `ModuleStrings`; "Zurück" (back) returns to the module default. `kind`, `coats`, `inks`, `tones` and `reverse` snap to whole numbers. A `kind` slider shows the name of the process as its value; the names are read from the help text of the control ("0 Platin (…), 1 Palladium (…); …"). Test tags `special_<module>_<control>`.
- **Burst:** `trichrome` (docs/50 C1) and `sequence` (docs/50 #41 to #45) change the capture: while one is on, the shutter takes several frames at `interval_s` (shown in s): three for `trichrome`, 4 to 7 for `sequence` (by `kind`, `BurstPlan.of`). With both on, `sequence` goes first. The strength slider of `sequence` is the interval itself. The interval acts only on the capture, not on the image of the viewfinder.
- **Black-and-white only:** `hand_color` and `metal_toning` (`monoOnly`) cannot be switched on while the film is a colour film and the output is not black-and-white paper. The row then shows the hint "Nur mit Schwarzweißfilm oder -papier". A switched-on row stays switchable off.
- **Not in the card:** all other controls in §2.1 (reachable in Pro). They keep their values.
- Dice, factory and the marker "geändert" work as in docs/47 §3.

## 4. Viewfinder behavior

- `same`: `ground_fog`, `distortion`, `solarization`, `cyanotype`, `scanner`, `projector`.
- `approx`: `coma` (12 taps instead of 32), `zoom_burst` (8 taps instead of 16, as before).
- `scanner` and `projector` use the crop fractions (`frame.geo`). In the rotated viewfinder they swap axes, so the streaks of the scanner follow the upright frame (as `uneven_dev`, docs/47 §5).
- `ground_fog` follows the hold of the phone through the input `orientation` (§2.2). With `ground_fog` or `dolly` on, the viewfinder estimates depth (debug build only).

## 5. Models in brief

- **`ground_fog`:** exponential height fog, extinction ρ(h) = β · exp(−h / H), H = thickness · camera height. Transmission T = exp(−τ), L = L0 · T + A · (1 − T) (Koschmieder). τ comes from a closed form along the view ray. The fog is white (droplets are large against the wavelength), unlike the blue `haze`. The ground at the bottom edge is at distance 1. Order 12, after `haze` (10).
- **`zoom_burst` protect (9.12.2026):** the strength share is p = smoothstep(protect, 1, r). r is the distance from the zoom center over the distance from the center to the farthest corner of the image crop (axes of equal length). So the share is 0 % up to r = protect, then rises smoothly to 100 % at the farthest corner. A larger setting moves the start of the ramp outwards. The gather scales k by p.
- **`zoom_burst` dolly:** the scale change of a point is proportional to its inverse depth. k at p is k · mix(1, z, dolly). The gather uses the k of the pixel itself, like `motion_blur.parallax`.
- **`coma`:** Seidel third order. A point at distance d from the center becomes a 60° comet of length 3k|d| with the tail outwards. The module is a linear point spread function on all of the scene light: no light source detection, no threshold. The comet is shifted so that its centroid stays at the image point. Scatter is computed as a gather with a Jacobian weight, light is conserved. 32 taps (12 in the viewfinder), per-pixel R2 hash dither.
- **`distortion`:** Brown–Conrady with one coefficient, r_d = r · (1 + k · r²), k = 0.25 · amount. The shader inverts the cubic with four Newton steps. A fill scale keeps the frame filled: barrel m = 1 + k, pincushion m = 1 + k · e² (e = short half side / half diagonal).
- **`solarization`:** the turnover is t = log10(0.18 · h_white) + threshold · log10 2. A smooth ramp (one stop wide) folds log10 H per layer: log_h' = log_h − 2 · amount · sp(d). Amount 0.5 gives a plateau, 1 a mirror. The folded exposure goes through the normal film curve, so it works for all output kinds. It runs after the halation (100), so the halo counts. The exposure correction is not part of t.
- **`cyanotype`:** Y of the output gives the density x = max(−log10 Y, 0). Curve s = 1 − exp(−k · x), k = contrast / 1.4. Color print = paper · (blue / paper)^s (Beer–Lambert per channel). Tea toning mixes paper and Dmax to cream and purple-brown. Colors are own choices (paper 0.94, 0.93, 0.89; Prussian blue 0.007, 0.038, 0.141 in linear sRGB).
- **`scanner`:** (a) streaks: a gain per sensor cell (hash) plus 1D value noise on 300 µm, constant along the long side, amplitude 0.04 · streaks · amount. (b) Shadow noise: read noise constant in transmittance, as a log-normal factor with σ = s / max(o, s), s = 0.005 · shadow_noise · amount. Integer hash lowbias32, no time dependence.
- **`projector`:** (a) hotspot k = 1 / (1 + h · ρ²)² (cos⁴ law, corner 1/(1 + h)²). (b) Lamp color: Planck 3200 K relative to D65 as gain per channel, share amount · warmth (von Kries), normalized to luminance 1. (c) Screen texture: value noise on 20 µm plus a turned octave, 6 % at most, mean 1.

## 6. Licenses, sources, patents

All modules are own implementations based on general expertise. Method implemented independently, no code or text taken over, no measured or manufacturer data. Constants that are analytic choices are marked as such in the READMEs. The code is under the repository's license (Apache-2.0).

| Module | Named source in the README |
|---|---|
| `ground_fog` | H. Koschmieder, "Theorie der horizontalen Sichtweite" (1924); exponential height fog and its closed-form optical depth: atmospheric physics (barometric scale height) and long-known computer graphics practice; Mie scattering of fog droplets: optics textbook knowledge. |
| `zoom_burst` (`dolly`) | Image scale = focal length / depth, so axial camera translation changes it in proportion to the inverse depth: basic projective geometry. |
| `coma` | L. Seidel, Astronomische Nachrichten 43 (1856); M. Born, E. Wolf, *Principles of Optics* (geometrical theory of aberrations). Only the physical model is used. Gather with Jacobian weight, sampling and code are own work. |
| `distortion` | D. C. Brown, "Decentering Distortion of Lenses" (1966) and "Close-Range Camera Calibration" (1971), after A. E. Conrady (1919). Only the formula of the radial term. Inversion and fill scale are own work. |
| `solarization` | F. Hurter, V. C. Driffield (1890), C. E. K. Mees, *The Theory of the Photographic Process* (1942): region of solarization of the characteristic curve. The smooth fold is an own model. |
| `cyanotype` | Sir John Herschel, Phil. Trans. R. Soc. 132 (1842); Beer–Lambert law. Curve and colors are an own model. |
| `scanner` | G. C. Holst, *CCD Arrays, Cameras, and Displays* (fixed pattern and read noise of line sensors); Box–Muller (1958); lowbias32 (Chris Wellons, Unlicense); primes 73856093 and 19349663 (M. Teschner et al., VMV 2003) and 0x9E3779B9, numbers only. |
| `projector` | Planck's law (1900) with the lab's own approximation of the standard spectral values (`nlglab.cie_approx`, Wyman, Sloan and Shirley 2013); von Kries (1902); cos⁴ law (E. Hecht, *Optics*); lowbias32 and the Teschner primes as above. |

**Patents:**

- **`coma` (docs/39 §23):** own search on 9.12.2026. No active patent was found whose claims cover a radially oriented, distance-growing comet-shaped point spread function on a single image. The closest teaching (US 6,900,841) has expired. The Sony patents (US 10,255,664, US 12,039,631) need a multi-view image or a ray-vector table. This is our own assessment, not legal advice. Later changes (viewpoints, aberration tables, light source detection, US 8,824,821) need a new check.
- **`ground_fog` and `zoom_burst` (`dolly`):** they use the depth map only as an input. The depth estimation exists only in the debug build (`EngineFeatures.BOKEH`); the release build has no model and the modules fall back (§2.2). The depth map in the JPEG (GDepth) is covered by docs/39 §22.
- **Other modules:** no patent topic (physics, process history and general image processing). The list "Features with an open patent situation" in AGENTS.md is not touched.

## 7. Known limits

- **`ground_fog`:** the fog is homogeneous across the frame (no drifting patches). The ground is flat and level. The depth map is relative, so the scale of the distances is a guess (nearest object = 1). Without a depth map and without a horizon in the scene the distance is wrong.
- **`zoom_burst` dolly:** needs the depth map; without it everything streaks the same. Taps (16 / 8) can show steps far from the center.
- **`distortion`:** the remap acts on the unchanged scene, so earlier changes are carried with the formula out = xyz + scene_xyz(q) − scene_xyz(p). This is exact for smooth earlier changes (haze, level, soft glows). **Sharp earlier changes** (motion blur, prism image, light sources and bloom of `scene_optics` in `scene.source`) and the later lateral chromatic aberration (`scene.layers`) stay at the undistorted place. With strong distortion a faint copy of sharp edges shows there. The clean fix is a coordinate hook before `scene.source` (core change, outside the module). Order 450 does not change this.
- **`coma`:** 32 taps (12 in the viewfinder). A single bright point has a grainy tail (about ±15 % in the photo, ±25 % in the viewfinder); film grain mostly hides it. No color dependence and no pupil clipping.
- **`solarization`:** the slope of the reversal is fixed, not measured. Real films need many stops of overexposure; the default turnover of 4 EV is much lower. A scene that clips at the sensor may stay below the turnover; lower `threshold` or raise the exposure correction.
- **`cyanotype`:** no paper or brush texture, no bleeding of the blue. Curve and colors are an own model.
- **`scanner`:** **softness is left out.** A uniform softness would need the neighbouring pixels, which the output hook does not see. No edge blur, no highlight blooming. The module treats the output as transmittance and puts the noise into the dark parts for every output kind (a real scanner shows it in the dense parts of the film, which are the highlights of a negative).
- **`projector`:** **keystone is left out.** It is a geometric warp that needs the scene at other positions (hook `scene.light`) and would undo earlier `scene.light` modules. The output hook cannot move pixels. The stray-light veil of docs/33 L6 is not part of this version.

### Fix 9.12.2026: black edges next to lamps

Modules that move the scene kept earlier light as `xyz + g − s` (g = moved scene, s = scene at the image point). Next to a bright lamp whose earlier light is softer than the scene (bloom from `scene_optics`, or light smeared by `zoom_burst` before `lateral_ca`) this went below zero and was clipped to black: a black or coloured hairline outline around lamps. The same mechanism caused the "relief" at edges next to lamps (reported 29.11.2026). The helper `keep_light(xyz, g, s)` (`film_common.glsl`, `nlglab.scene_sample`) returns the difference but never less than `g · clamp(xyz / s, 0, 1)` per component. It is used by `zoom_burst`, `motion_blur`, `distortion`, `coma`, `misregister` (red and blue only) and `lateral_ca` (layers). The test `lab/tests/test_keep_light.py` fails on the old code.

## 8. Tests

- **Lab tests** (`modules/<id>/test_<id>.py`). Every module has `test_off_is_identity`. Further tests:
  - `ground_fog`: closed form against the numerical integral, white layer with a soft top, steeper falloff than the haze above the horizon, thickness, objects fade at their bottom, depth map of the flat ground equals the fallback, orientation, airlight color.
  - `zoom_burst`: new `test_dolly_streaks_near_objects_more_than_far_ones` and `test_dolly_without_depth_map_is_uniform`; `protect` (9.12.2026): `test_protect_keeps_the_center_and_fades_to_the_corner` and `test_protect_weight_moves_the_start_of_the_ramp`.
  - `coma`: point in the center stays round, radial tail at four positions, comet grows with the distance, light conserved (points and uniform field), linear in the light, viewfinder with the same shape, earlier changes kept.
  - `distortion`: inverse solves the model, line through the center stays straight, line near the edge bends outwards or inwards with the sign, no sample outside the frame for several aspect ratios, barrel magnifies the center and keeps the corner, earlier changes kept, no blur.
  - `solarization`, `cyanotype`, `scanner`, `projector`: see the test files.
- **Parity cases** (engine ↔ lab, in the `parity:` entry of each `module.yaml`, all `compare: exact`):
  - `ground_fog` (frame 1.0 × 0.8), `ground_fog_portrait` (`orientation` 6, frame 0.9 × 1.0), `ground_fog_depth` (frame `depth` 0.9).
  - `zoom_burst_dolly` (amount 0.15, center 0.4 / 0.6, dolly 1.0, `depth` 0.9) next to the old `zoom_burst`; `zoom_burst_protect` (9.12.2026: amount 0.2, center 0.4 / 0.6, protect 0.3, frame 0.8 × 1.0).
  - `coma` (color chart, amount 1, length 0.06) and `coma_bright` (input `bright`).
  - `distortion_barrel` (−0.8) and `distortion_pincushion` (0.8).
  - `solarization` (input `bright`, threshold 4) and `solarization_lamp` (input `lamp`, amount 0.8, threshold 6).
  - `cyanotype` and `cyanotype_tea` (amount 0.8, contrast 1.5, tea 0.6).
  - `scanner` (all controls 1, frame 1.0 × 0.9) and `projector` (hotspot 0.6, warmth 0.5, frame 0.9 × 1.0).
- **Look card:** `SpecialEffectsTest` (`core/lookui`). It now allows negative checkbox values for two-sided controls (`distortion.amount` −0.3 = barrel): the value must be non-zero and in the range of the control.
- **Generator check** before every commit that touches `modules/` (AGENTS.md): `cd lab && .venv/bin/python tools/gen_modules.py --check`.
