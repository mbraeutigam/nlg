# 47 – New Optical and Process Effects

State of 8.12.2026.

**Basis:**
- docs/46: modules (structure, hooks, generator, parity entries in `module.yaml`).
- docs/33: new blocks (lens defects, development faults, lab and scan effects).
- docs/34: Simple mode and the look card.
- docs/39 §4: patent situation of lens flares.
- docs/12 §6: parity engine ↔ lab.

## 1. Result in brief

- 14 new effect modules in `modules/<id>/`: `haze`, `motion_blur`, `zoom_burst`, `prism`, `lens_ghosts`, `anamorphic`, `collodion`, `infrared`, `lith`, `autochrome`, `reticulation`, `uneven_dev`, `newton`, `instant_chem`.
- Each module has a `module.yaml` (hook, order, controls with ranges and German/English labels), a `README.md` (physics, controls, source and license), a lab implementation (`lab.py`), the engine part (`engine.cpp`, `stage.glsl`) and a lab test (`test_<id>.py`).
- All controls default to "off" (amount, length, density, mottle or surge at 0), so a film looks as before until an effect is switched on. The one exception is a module whose first control is the switch itself (see §2, `instant_chem`: on if `amount > 0` or `cast ≠ 0`).
- All 14 modules have an exact parity case (`compare: exact`, the default). No module needs the statistical comparison.
- The look card (Simple mode) has a new collapsible section "Spezialeffekte" (special effects) with one checkbox per module. When a checkbox is on, a strength slider appears below it.
- All sections of the look card now start expanded.
- All modules are own implementations. No third-party code is taken over (§4).

## 2. The modules

Columns: **Hook / order** is the entry in `hooks:` of the `module.yaml`. **Checkbox** is the value that `SpecialEffects.ALL` sets when the checkbox is switched on (the first control is the one the slider changes; the other controls of the module keep their values). **Viewfinder** is `same` (same computation) or `approx` (approximation, e.g. fewer taps). **Parity** is `exact` for all modules.

| Module id | German label | Hook / order | What it simulates | Checkbox value (main control first) | Viewfinder | Parity |
|---|---|---|---|---|---|---|
| `haze` | Dunst | `scene.light` 10 | Aerial perspective: distant parts of the scene become paler, brighter and bluer (Koschmieder's law, wavelength dependent extinction). | `haze.density` 0.1 | same | exact |
| `motion_blur` | Verwackeln | `scene.light` 20 | Camera shake or panning: the scene is averaged along a straight path (box blur), optionally with a sharp rear-curtain flash image at the end. With the control `parallax` and a depth map near objects blur more than far ones (camera moved sideways). | `motion_blur.length` 0.02 | approx (8 taps instead of 16) | exact |
| `zoom_burst` | Zoomeffekt | `scene.light` 30 | Zooming during the exposure: radial streaks away from a zoom center. | `zoom_burst.amount` 0.15 | approx (8 taps instead of 16) | exact |
| `prism` | Prismenfilter | `scene.light` 40 | A faceted glass filter overlays a displaced copy of the scene with rainbow edges (Cauchy dispersion). | `prism.amount` 0.7 | same | exact |
| `lens_ghosts` | Blendenflecke | `scene.light` 300 | Double reflections inside the lens: five mirrored, scaled, defocused and tinted ghost images of the scene, tint from the coating. | `lens_ghosts.amount` 1, `lens_ghosts.coating` 0.5 | approx (3 taps per ghost instead of 8) | exact |
| `anamorphic` | Anamorph-Streifen | `scene.light` 400 | Very bright light is spread into a long thin, usually blue, horizontal line. | `anamorphic.amount` 0.5 | approx (12 taps instead of 24) | exact |
| `collodion` | Kollodium | `exposure.light` 200 | Wet plate: sensitive to blue only (optionally orthochromatic), plus an irregular dark plate border. | `collodion.amount` 1 | same | exact |
| `infrared` | Infrarot | `exposure.light` 300 | Color infrared reversal film: false colors from an estimated near-infrared signal. | `infrared.amount` 1 | same | exact |
| `lith` | Lith-Abzug | `print.color` 400 | Lith print: infectious development, hard shadows, soft warm highlights. | `lith.amount` 1 | same | exact |
| `autochrome` | Autochrom | `print.color` 500 | Autochrome Lumière: random mosaic of dyed starch grains in three colors with carbon black in the gaps, pastel colors. | `autochrome.amount` 1 | approx (viewfinder shows only the mosaic average) | exact |
| `reticulation` | Runzelkorn | `negative.density` 400 | A temperature shock wrinkles the gelatin: a coarse network with extra density on the cell borders. | `reticulation.amount` 0.5 | same | exact |
| `uneven_dev` | Ungleich entwickelt | `negative.density` 500 | Development faults: mottle (density blotches) and surge marks along the long film edges. | `uneven_dev.mottle` 0.5, `uneven_dev.surge` 0.5 | same | exact |
| `newton` | Newtonringe | `aging.color` 400 | Colored interference rings where the film touches glass, up to four contact patches. | `newton.amount` 0.5 | same | exact |
| `instant_chem` | Sofortbild-Chemie | `aging.color` 500 | Instant film chemistry: undeveloped patches at the far edge, roller marks and a cool cast. | `instant_chem.amount` 0.5 | same | exact |

Further controls (all with German and English labels in the `module.yaml`):

| Module | Further controls |
|---|---|
| `haze` | `horizon` (0.45), `blue` (exponent k, 1.5, range 0 … 4), `airlight` (EV over middle grey, 1.5, range −3 … 5) |
| `motion_blur` | `angle` (0°, 0 = right, 90 = down), `flash` (share of the sharp rear flash image), `parallax` (0, range 0 … 1: with a depth map the path is path · mix(1, z, parallax), near objects blur by the full length, far ones by (1 − parallax) of it; without a depth map the path stays uniform; reads `scene.depth`, `depth_when: parallax`) |
| `zoom_burst` | `center_x`, `center_y` (0.5) |
| `prism` | `offset` (0.08 of the long side), `angle`, `coverage` (0.5), `dispersion` (0.5) |
| `lens_ghosts` | `coating` (0 = modern coating, 1 = uncoated), `blur` (0.5) |
| `anamorphic` | `length` (0.4 of the image width), `hue` (220°), `saturation` (0.8) |
| `collodion` | `ortho` (0 = blue only, 1 = orthochromatic), `edge` (0.5, plate border; acts only with `amount > 0`) |
| `infrared` | `foliage` (1, extra estimated infrared of green foliage) |
| `lith` | `contrast` (infectious development, 1, range 0 … 2), `warmth` (0.7) |
| `autochrome` | `grain_um` (12 µm, range 5 … 300) |
| `reticulation` | `cell_um` (120 µm, range 30 … 400) |
| `uneven_dev` | `scale_mm` (blotch size, 4 mm, range 0.5 … 20) |
| `newton` | `count` (2, range 1 … 4), `size_mm` (6 mm, range 1 … 20), `seed` (0 … 99) |
| `instant_chem` | `cast` (−1 warm … +1 cool, 0 = none) |

Notes on single modules:

- **Order in the chain.** The three `scene.light` effects `haze` (10), `motion_blur` (20) and `zoom_burst` (30) run before the lens effects `prism` (40), `lens_ghosts` (300) and `anamorphic` (400). `motion_blur` and `zoom_burst` keep the changes of earlier modules unblurred: out = xyz + (result − scene_xyz(p)). The blur therefore acts on the unchanged scene.
- **`haze`** is part of the scene: it must not change with the film or the exposure correction, so it uses a fixed middle grey of 0.18 and not the read name `exposure.reference`.
- **`lens_ghosts`** and **`anamorphic`** are linear in the scene light. A ghost of bare glass carries 5 % of the light, a coated ghost about 0.01 … 0.4 %, and the streak takes 0.08 · amount of the light (amount 1 = 8 %). This is stronger than a real lens so that ghosts of lamps stay visible. There is no threshold and no light source detection, so only very bright light (lamps, sun) shows ghosts or a streak.
- **`collodion`** and **`infrared`** work on the light before the exposure. Both keep neutral gray unchanged (the weights sum to 1).
- **`autochrome`** and **`lith`** work on the output (linear sRGB) at `print.color`.
- **`reticulation`** and **`uneven_dev`** act on the developed density per layer (`negative.density`), after the grain.
- **`newton`** and **`instant_chem`** act on the output at `aging.color`. `newton` takes the contact patches from a fixed integer LCG in `pack_newton`, `lab.py` uses the same LCG.
- **`instant_chem`:** the module is on if `amount > 0` or `cast ≠ 0`. The checkbox of the look card sets only `amount`.

## 3. Look card integration

Source: `core/lookui/.../LookCardUi.kt` (section, row) and `SpecialEffects.kt` (list, values).

- **Section:** "Spezialeffekte" (English "Special effects"), the fourth section of the look card after Film, Ton and Effekte, shown above the button "Mehr im Pro-Modus". It carries the marker "geändert" (changed) when `SpecialEffects.changed` is true. The section is not shown if `SpecialEffects.ALL` is empty (the list is filtered to modules that exist in `ModuleCatalog`).
- **Checkbox:** one row per module in the order of `SpecialEffects.ALL` (lens and filters, then capture, process, darkroom and lab): haze, prism, lens_ghosts, anamorphic, motion_blur, zoom_burst, collodion, infrared, autochrome, lith, reticulation, uneven_dev, newton, instant_chem. Title from the module (`ModuleStrings`). Test tag `special_<id>`. Switching on sets the values of the column "Checkbox value" in §2, switching off sets them to 0. The row is on if one of these controls is not 0. At least 48 dp high.
- **Slider:** only when the checkbox is on. It changes the main control (the first entry of the values) in the range from the `module.yaml`, with reset to the checkbox value. Test tag `special_<id>_amount`. The slider writes the value when the finger is lifted (`onDone`).
- **Other controls** of a module (angle, hue, cell size, …) are not in the card. They keep their values and are reachable in Pro. The values belong to the preset like the other card values (they are block controls, so presets store them).
- **Dice:** the dice of the card leaves the special effects as they are (`diceCardValues` copies them from the old values after drawing the other card values).
- **Factory:** `withCardValues` in `FactorySimple.kt` carries the special-effect values together with the card values (`SpecialEffects.copyFrom`).
- **Sections start expanded:** all sections of the look card are open at the start (docs/34 §4.1).

## 4. Licenses and sources

All 14 modules are own implementations based on general expertise. Method implemented independently, no code or text taken over, no third-party code, no measured or manufacturer data. The code of the modules is the project's own code and is under the repository's license (Apache-2.0). Numbers that are analytic choices (filter colors, sensitivity weights, tints, ghost magnifications) are marked as such in the READMEs.

| Module | Named source in the README |
|---|---|
| `haze` | H. Koschmieder, "Theorie der horizontalen Sichtweite" (1924); Lord Rayleigh (J. W. Strutt, 1871), scattering by small particles; public-domain textbook knowledge. Depth-based fog as in classic computer graphics (e.g. OpenGL 1.0 fog, 1992). The soft band shape (SOFT, UP_FALLOFF) and the ground plane distance model are own simple assumptions; the airlight takes the color of the scene light. |
| `motion_blur` | Exposure as the time integral of the image irradiance during uniform motion (box kernel), general optics and photography textbook knowledge. Parallax: image shift = focal length · camera translation / depth, basic projective geometry; velocity-buffer motion blur as long-known real-time graphics practice (e.g. GPU Gems 3, ch. 27, 2007), prior art only, no text or code taken over. |
| `zoom_burst` | Exposure as the time integral while the image scale changes (geometric optics), textbook knowledge. |
| `prism` | Thin prism (deviation δ = (n − 1)·α); A. L. Cauchy, dispersion formula (1836); textbook knowledge. |
| `lens_ghosts` | M. B. Hullin, E. Eisemann, H.-P. Seidel, S. Lee, "Physically-Based Real-Time Lens Flare Rendering", ACM SIGGRAPH 2011 (method only, the module does not trace rays); E. Hecht, *Optics* (5th ed., 2017): Fresnel reflection, reflectance of a single thin film; R2 dither (M. Roberts, 2018) and golden-angle spiral for disk taps (H. Vogel, 1979) as general numerical methods. |
| `anamorphic` | Own implementation; background: Hullin et al. 2011 (method only); E. Hecht, *Optics* (5th ed., 2017); sampling by quantiles of the exponential distribution and the R2 sequence (M. Roberts, 2018) as general numerical methods. |
| `collodion` | Collodion process of F. Scott Archer (1851), blue sensitivity of silver halides, orthochromatic sensitization by dyes after H. W. Vogel (1873); general history and chemistry of photography. The sensitivity weights are an analytic approximation. |
| `infrared` | General description of color infrared film and its false-color mapping (Kodak Aerochrome / Ektachrome Infrared), high near-infrared reflectance of green vegetation (red edge). The infrared estimate is an own heuristic. No manufacturer data. |
| `lith` | Infectious development of hydroquinone developers and the warm color of fine silver, general photographic literature (e.g. C. E. K. Mees and T. H. James, *The Theory of the Photographic Process*). Density curve and tints are an own analytic model. |
| `autochrome` | Autochrome process of Auguste and Louis Lumière (patent 1903, long expired; product 1907). The filter colors are an own analytic approximation. Hash finalizer after MurmurHash3 by Austin Appleby (public domain). Cell hash multipliers are the xxHash primes PRIME32_1 to PRIME32_3 (Yann Collet, BSD-2-Clause), constants only. |
| `reticulation` | General darkroom practice literature (e.g. Ansel Adams, *The Negative*, 1981); cellular pattern as textbook procedural texturing (S. Worley, 1996). Integer hash lowbias32 by Chris Wellons (hash-prospector, Unlicense). Cell primes 73856093 and 19349663 from the spatial hash of M. Teschner et al. (VMV 2003). |
| `uneven_dev` | General darkroom practice literature (e.g. Ansel Adams, *The Negative*, 1981, on agitation); value noise as textbook procedural texturing. Integer hash lowbias32 (Unlicense). Cell primes 73856093 and 19349663 from the spatial hash of M. Teschner et al. (VMV 2003). |
| `newton` | Interference in thin films (I. Newton, *Opticks*, 1704), textbook optics of the air wedge and Newton's rings. The LCG constants 1664525 and 1013904223 are from W. H. Press et al., *Numerical Recipes* (attributed to Knuth and H. W. Lewis), numbers only. |
| `instant_chem` | Instant photography after E. H. Land (1947) and general knowledge of how instant prints develop and fail. The shapes and numbers are simple own approximations. |

**Integer hashes:**

- `autochrome`: finalizer of MurmurHash3 (Austin Appleby, public domain), evaluated in uint32 in shader and lab. The inputs are first mixed with the xxHash primes PRIME32_1 to PRIME32_3 (0x9E3779B1, 0x85EBCA77, 0xC2B2AE3D; Yann Collet, BSD-2-Clause), constants only, no code.
- `reticulation` and `uneven_dev`: lowbias32 (Chris Wellons, hash-prospector, Unlicense), the same hash as in `modules/grain` (grain uses other cell multipliers). The cell coordinates are combined with the primes 73856093 and 19349663 from the spatial hash of M. Teschner et al., "Optimized Spatial Hashing for Collision Detection of Deformable Objects" (VMV 2003), numbers only. Same bits in shader and lab.
- `newton` uses a fixed integer LCG (st · 1664525 + 1013904223 mod 2³²; constants from W. H. Press et al., *Numerical Recipes*, attributed there to Knuth and H. W. Lewis, numbers only), `collodion` and `instant_chem` use only sums of sines with fixed phases.

**Patents (`lens_ghosts`, docs/39 §4):**

- The Hullin family (US 2014/0210844, EP 2702565, WO 2012/146303) is abandoned or withdrawn. No protection exists.
- Two US patents are relevant: US 10,074,195 B2 (Sungkyunkwan University: linear paraxial approximation via matrices, sprites, blending of prerecorded ghost patterns) and US 10,713,836 B2 (Microsoft: ray tracing builds a PSF lookup table that later acts on new images). docs/39 §4.3 says not to rebuild these combinations.
- `lens_ghosts` works on the image only: mirrored, scaled and blurred copies of the scene with fixed magnifications and analytic tints. It does not combine paraxial ray-transfer matrices with sprite placement and blending of prerecorded ghost patterns, and it does not trace rays to build a PSF lookup table. This must stay that way (README of the module).
- Claim check of 8.12.2026: the independent claims of both patents were read in their wording (status on Google Patents that day: US 10,074,195 "Expired - Fee Related", US 10,713,836 active). US 10,074,195 needs a look-up table of non-linear ghost patterns pre-generated over the incident angle (claims 1, 18) or from simulation and camera capture (claim 11). US 10,713,836 needs a PSF, ray tracing of a raster image and a look-up table of pixel contributions. `lens_ghosts` and `anamorphic` have none of these features, and no other new module has a PSF, ray tracing or such a table. Proximity: low. Details and the rule for later changes (no angle-dependent ghost tables, no camera-captured flare patterns, no PSF look-up table, no light source detection, US 8,824,821) are in docs/39 §4.4. This is our own assessment, not legal advice.
- Any later extension of the two modules needs a new check of the claims. The entry in "Über NLG" claims nothing about patents.

## 5. Known limits

- **`haze`:** With a depth map the distance is d = 1 / max(z, 0.1), where z is `scene.depth` (1 = near, 0 = far): the nearest object has d = 1, the sky has d = 10. The module reads `scene.depth` and has `depth_when: density`, so the app estimates the depth while `haze.density` is not 0 (docs/46 §5.3, docs/37). The release build has no depth estimation, so there the modules run without a map. Without a depth map (no map yet, a missing file or the release build) the horizon model stays. In it, the distance follows from a flat ground below a horizon line in a soft band: d = (1 − y_h)/sqrt((a · (y − y_h))² + s²) with s = 0.1 (half width of the band) and a = 1 below the horizon and 0.5 above it; the numerator is at least 0.05. d is about 1 at the bottom edge, largest ((1 − y_h)/0.1) at the horizon and smaller again towards the top. There is no hard edge at the horizon and no clamp. y is the height in the upright crop: the film pass runs on the unrotated sensor image, so the module has the input `orientation` (EXIF code 1, 3, 6, 8, default 1, other values act as 1). Scenes that are not a landscape with a horizon get a wrong distance. The airlight has the color of the scene light (white of the pack illuminant for photos, D65 in the viewfinder and for tables loaded from a folder) and the luminance 0.18 · 2^airlight; its brightness is a simple assumption, not measured. The blue of distant haze comes only from the wavelength dependent extinction.
- **`motion_blur`, `zoom_burst`:** 16 taps in the photo, 8 in the viewfinder. At long paths in large photos (and far from the zoom center) the taps are several pixels apart, which can show steps in fine bright details. The rear flash is placed half the path ahead in the direction of motion.
- **Direction-dependent effects in the viewfinder:** The viewfinder shows the camera image rotated on a portrait surface. For `uneven_dev`, `newton` and `instant_chem` the crop fractions swap axes when the orientation of the scene texture (`lens_aspect()`) differs from that of the output; the long edges and the pod side follow from the half extents of the frame. Direction controls (`motion_blur.angle`, `prism.angle`, `anamorphic` streak along the x axis of the scene image) refer to the scene image, so check their direction in the viewfinder against the photo. `haze` follows the hold of the phone: the viewfinder sets its input `orientation` from `DeviceOrientation.exif`, the development from the EXIF orientation of the scene, so "up" is the same as in the photo. Lens effects such as the `anamorphic` streak stay tied to the sensor, which is physically correct.
- **`prism`:** The dispersion is linearized over five wavelengths mapped to linear sRGB with fixed weights.
- **`lens_ghosts`, `anamorphic`:** Sparse taps (8 per ghost, 3 in the viewfinder; 24 and 12 for the streak) are shifted per pixel by an R2 dither. Small light sources can look noisy because the few taps fill the disk or the line only on average. There is no threshold and no light source detection: a uniform bright field gets a weak veil (sum of the ghosts or of the streak). The tints use three wavelengths (610, 545, 465 nm) for the three channels, not measured spectra. No oval bokeh in the streak (the lens catalog has an oval lens).
- **`collodion`:** The sensitivity weights are an analytic choice, not measured spectral curves. The plate edge acts only with `amount > 0`.
- **`infrared`:** The phone has an IR-cut filter, so near infrared is not recorded. The module estimates it from the visible light (a base that follows red plus a foliage term). This is a creative effect, not a measurement. Materials that reflect infrared differently from their visible color look different from real infrared film.
- **`lith`:** Density curve and tints are an own analytic model without measured data.
- **`autochrome`:** When a grain covers less than about 2 output pixels (smoothstep 1.5 … 3 px), the result blends to the mosaic average. At photo resolution real grains (10–15 µm) are below two pixels (about 9 µm per pixel for 135 film at 4000 px), so the real size shows no mosaic. `grain_um` goes up to 300 µm for the clumps of one color seen on real plates. The viewfinder shows only the mosaic average. Single grains can exceed 1 in bright areas.
- **`reticulation`:** Below one pixel the line widens to 0.7 px and gets weaker, so the mean density stays the same, but a fine network is then not resolved.
- **`uneven_dev`:** The surge tongues assume the perforation pitch of 135 film (4.75 mm), whatever the film is.
- **`newton`:** The contact patches come from a fixed LCG (`seed` 0 … 99), not from the image. The ring colors wash out with higher orders and toward the edge of the patch.
- **`instant_chem`:** The pod is at the end with the larger coordinate (right in a landscape frame, bottom in a portrait frame). Shapes and numbers are simple approximations.
- **Card:** The look card exposes only the main control of each module. The other controls are reachable in Pro.

## 6. Tests

- **Lab tests** (`modules/<id>/test_<id>.py`, 65 tests in total). Every module has `test_off_is_identity`. Further tests:
  - `haze` (8): haze band densest at the horizon without an edge, transmission of the scene light, distance turns blue, airlight brightness in EV and color of the scene light, up direction follows the EXIF orientation, the depth map replaces the horizon, without a depth map the horizon applies.
  - `motion_blur` (7): point becomes a line along the motion, vertical motion and viewfinder, rear flash leaves a sharp image at the end of the path, keeps earlier changes, parallax blurs near objects more than far ones, without a depth map the parallax is uniform.
  - `zoom_burst` (4): radial streak away from the center, center in the image crop and viewfinder, keeps earlier changes.
  - `prism` (3): copy appears behind the facet with rainbow, white stays white.
  - `lens_ghosts` (5): ghosts lie mirrored about the center, ghost light is linear in the scene light, coating tints and weakens the ghosts, uniform field gets the sum of the ghosts. A ghost of bare glass carries 5 % of the light, a coated ghost about 0.01 … 0.4 %.
  - `anamorphic` (5): streak is a horizontal blue line, longer streak reaches further, uniform field gains the share of the light (0.08 · amount), streak light is linear in the scene light.
  - `collodion` (4): red dark and blue bright with neutral output, ortho sees green, plate edge dark and wavy.
  - `infrared` (3): false color mapping, foliage control acts only on green.
  - `lith` (3): hard shadows and soft highlights, warm highlights and neutral shadows.
  - `autochrome` (5): white stays white on average, mosaic has three colors in equal numbers, pastel average, small grains and viewfinder use the average.
  - `reticulation` (5): hash is lowbias32 of the grain, network of thin lines scaled by density, cell size sets the scale, lines below a pixel keep their mean.
  - `uneven_dev` (6): hash is lowbias32 of the grain, mottle is smooth blotches of the given size, surge marks along the long edges, crop moves the edges inward, extra density follows the density.
  - `newton` (4): patches from the LCG, rings around the contact point, rings appear in the image without shifting the mean.
  - `instant_chem` (5): cast cool and warm keeps the luminance, far edge and corners stay undeveloped, roller marks are bands across the spread, portrait frame spreads from the bottom.
- **Parity cases** (engine ↔ lab, in the `parity:` entry of each `module.yaml`, all `compare: exact`, generated into `PARITY_CASES` by the generator, docs/46 §4):
  - `haze` (and `haze_depth`: density 0.15, horizon 0.4, blue 2.0, airlight 1.0, `depth` 0.9; and `haze_portrait`: `orientation` 6, `frame_w` 0.9), `motion_blur`, `zoom_burst`, `prism`, `collodion`, `uneven_dev`, `instant_chem` with a crop (`frame_w`, `frame_h`).
  - `motion_blur_parallax`: length 0.05, angle 0, flash 0, `parallax` 1.0, frame `depth` 0.9.
  - `lens_ghosts` (uncoated, blurred), `lens_ghosts_coated` (coated, sharp) and `anamorphic` with the input `lamp` (8 × 8 px, Y 3000).
  - `infrared`, `lith`, `reticulation` (cell 400 µm), `autochrome` (grain 300 µm) and `newton` (3 patches, seed 7) on the color chart. The chart has about 79 µm per pixel, so `autochrome` needs 300 µm grains and `reticulation` 400 µm cells to compare the full pattern.
- **Look card:** `SpecialEffectsTest` (`core/lookui`, JVM unit test):
  - `everyEffectIsAModuleThatIsOffAtTheFilm`: every entry is a module of the catalog, its controls exist, it is off at the film and its checkbox values are above 0 and in the range.
  - `checkboxSwitchesOnAndOff`: on sets the main value, `changed` is true, presets store the value (`RecipeSettings.toNamed`), off resets.
  - `copyFromTakesAllSpecialValues`: `copyFrom` carries all special-effect values.
- **Generator check** before every commit that touches `modules/` (AGENTS.md): `cd lab && .venv/bin/python tools/gen_modules.py --check`.
