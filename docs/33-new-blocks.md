# 33 – New Development Blocks and Switching Off Steps per Preset

Plan dated 7.11.2026.

**Basis:**
- docs/13: creative blocks, slots, waves.
- docs/12 M5: schema and plugins in the pack.
- docs/27: strength.
- docs/32: speed and battery, measurement phase 0.

**Existing:**
- 18 creative blocks (docs/13 §1).
- 13 schema plugins per film in the pack: `film-exposure`, `halation`, `develop`, `adjacency`, `dyes`, `grain`, `reciprocity`, `scan`, `print`, `projection`, `paper-color`, `reflection`, `paper-bw`. `irradiation` exists only in the lab (decision of 26.11.2026: not in pack, photo and viewfinder).
- Planned but not built: edge lettering, dust and scratches.

Note: The blocks of this document (among them the vignette) exist in the film preview as modules (structure and hooks: docs/46-modules.md). The grain does not come from here but from docs/02.

## 1. Goals

1. **New blocks:** Lens defects (color fringing, chromatic aberration, color shift) and further analog effects that are missing today. Real causes are modeled, not filter optics.
2. **Switch off steps:** A preset names which steps it needs. Everything else does not run at all, neither in the photo nor in the viewfinder. This saves compute time and battery (docs/32).
3. **As before:**
   - The lab computes every block as a reference first, the engine follows with a parity test.
   - Viewfinder and photo show the same thing, in the viewfinder as an approximation where necessary.

## 2. New blocks

Slots as in docs/13: SOURCE → OPTICS (`scene.linear`) → SPECTRAL → EXPOSURE → DEVELOPMENT → PRINT/SCAN → OUTPUT.

### 2.1 Lens (OPTICS, before the film)

| No. | Block | Plugin | What happens physically | Parameters |
|---|---|---|---|---|
| O1 | **Lateral chromatic aberration** | `lateral-ca` | Red and blue are magnified differently toward the edge. At edges toward the image border, red/cyan or blue/yellow fringes appear, nothing in the center. | Strength in ‰ magnification per channel (R, B), profile (linear/quadratic over the radius), center |
| O2 | **Longitudinal chromatic aberration, purple fringing** (axial chromatic aberration) | `axial-ca` | Short wavelengths focus in front of the sensor. At hard edges to very bright areas (backlight, branches against the sky) a violet fringe lies on the dark side. A green fringe lies behind the plane of focus. | Width (µm on the film), color of the fringe (violet … blue), highlight threshold, green share |
| O3 | **Intentional fringing** (color fringe as a style) | Variant of O2 (`axial-ca`, `stylized`) | Like O2, but at all high-contrast edges and with selectable color (e.g. cyan/orange). Deliberately exaggerated, as with old enlarger lenses or simple plastic lenses. | Edge threshold, width, color inside/outside, direction (radial or gradient) |
| O4 | **Vignetting** | `vignette` | Natural edge falloff following cos⁴ and mechanical shading by the lens barrel (hard edge at open aperture). The sensor vignette is corrected by the GainMap today. This is the intended look. | Strength (EV at the edge), shape (cos⁴, mechanical), softness, aspect ratio |
| O5 | **Distortion** | `distortion` | Barrel or pincushion per Brown-Conrady, k1 and k2. Fisheye as the extreme. | k1, k2, automatic crop Built as module `distortion` (docs/48, 9.12.2026): one coefficient (k1 only, no k2), the frame stays filled automatically; no fisheye. |
| O6 | **Edge blur** | `field-blur` | The edge is blurred. Typical for old and cheap lenses. | Strength at the edge (µm blur circle), start (radius), radial or tangential |
| O8 | **Coma** on highlights | `coma` | Point lights at the edge become comets pointing outward. Like aperture stars only on light sources (highlight mask). | Length, strength, color (coupled with O1) Built as module `coma` (docs/48, 9.12.2026): a linear point spread function on all light, no highlight mask and no color coupling; patent check in docs/39 §23. |

### 2.2 Film and development

| No. | Block | Plugin | What happens | Parameters |
|---|---|---|---|---|
| F1 | **Color shift over density** (color crossover) | `crossover` | The gradation curves of the three layers do not run parallel: Shadows tip e.g. into green, highlights into magenta. This is the "error" of wrongly stored, pushed or wrongly filtered films. In the D step as offset and slope per layer, i.e. without compute time (folded into D). | Color of the shadows, color of the highlights, strength, pivot |
| F2 | **Misregistration of the color layers** | `misregister` | The three images lie slightly shifted against each other. This comes from Technicolor printing, three-color printing and scanner registration errors. Gives red, green and blue double edges. | Offset per layer in µm (x, y), rotation |
| F3 | **Reticulation** | `reticulation` | A temperature shock during development makes the gelatin wrinkle, a coarse, net-like grain arises over the normal grain. | Cell size, strength, sharpness |
| F4 | **Uneven development** | `uneven-dev` | Bromide streaks (dark streaks in the running direction from dense areas), clouds (blotchy density) and edge density at the perforation (surge). | Type, strength, direction |
| F5 | **True solarization** | `solarisation` | Extreme overexposure reverses the density (reversal in the shoulder region of the curve), not Sabattier. Folded into the D curve. | Start in EV above white, strength Built as module `solarization` (docs/48, 9.12.2026). |
| F6 | **Faded colors** (dye fading) | `dye-fade` | Old prints and slides lose the dyes unevenly: Cyan holds, magenta and yellow fade. This gives the typical red or magenta cast of old photos. Unlike `aging` it acts after development on B or the print. | Years, storage (dark, light), per dye |
| F7 | **Dust, scratches, hairs** (already planned) | `dust` | Particles on film or glass: bright on the positive, dark with dust on the negative, scratches lengthwise. | Amount, size, negative or positive |
| F8 | **Edge lettering** (already planned) | `edge-print` | Edge writing exposed into the image (see docs/31). | – |

### 2.3 Lab, scan, print

| No. | Block | Plugin | What happens | Parameters |
|---|---|---|---|---|
| L1 | **Newton rings** | `newton-rings` | Interference between film and glass in the scanner or slide mount gives colored rings in patches. | Number of patches, size, strength. Built as module `newton` (docs/47) and removed again on 9.12.2026 (look not liked). |
| L2 | **Scanner character** | `scanner` | Slight blur, highlight blooming at density edges (flare in the scanner), fine streaks (CCD banding) and noise in the shadows of the negative. | Type (flatbed, film scanner, minilab), strength Built as module `scanner` (docs/48, 9.12.2026): streaks and shadow noise only; softness and highlight blooming left out (the output hook does not see neighbouring pixels). |
| L3 | **Paper texture** | `paper-texture` | Surface of the print (pearl, semi-matte, baryta) as relief in reflected light. | Paper type, strength, light direction |
| L4 | **Yellowing and silver mirroring** | `print-age` | Old prints: paper white becomes yellow, in the depths a metallic silver sheen, especially at the edge. | Years, strength |
| L5 | **Instant film chemistry** | `instant-chem` | Unevenly distributed paste: streaks and blotches from the edge, chemical borders, color cast on the fresh image. Fits the instant photo borders (docs/31). | Type, strength |
| L6 | **Projection** | `projector` | Slide on the screen: vignette of the lamp, structure of the screen, slight stray light veil. Supplements the existing output "Projektion" (projection). | Screen, strength Built as module `projector` (docs/48, 9.12.2026): hotspot, lamp color and screen texture; keystone and the stray-light veil are left out. |

### 2.4 Capture

| No. | Block | Plugin | What happens | Parameters |
|---|---|---|---|---|
| A1 | **Camera shake, panning blur** | `motion-blur` | Directional blur. With the gyroscope at shutter release also real (path from the gyro data, docs/25). | Length, direction or "from gyro", second-curtain flash (sharp end) |
| A2 | **Zoom effect** (zooming during the exposure) | `zoom-burst` | Radial blur from the center. | Strength, center |

### 2.5 Suggested order

| Wave | Blocks | Why |
|---|---|---|
| N1 | O1 lateral chromatic aberration, O2/O3 color fringe, F1 color crossover, O4 vignette | named by the user. O1 and F1 are cheap in the viewfinder (O1: three samples instead of one, F1: folded into D) |
| N2 | F2 misregistration, F6 fading, L3 paper texture, F7 dust/scratches | supplement the print and instant photo looks (docs/31) |
| N3 | O5 distortion, O6 edge blur, O8 coma, A2 zoom | lens character, more expensive |
| N4 | F3 reticulation, F4 uneven development, F5 solarization, L1, L2, L4, L5, L6, A1 | rare, rather special presets |

## 3. Implementation of the first wave (N1)

### 3.1 Lateral chromatic aberration (O1)

**New state (implemented 12.11.2026).** The earlier approach (shifting red and blue as sRGB channels with scale 1 + k·r², green stays) is replaced, see below.

- **Model:** Physical instead of shifting the sRGB channels: Every wavelength is imaged with its own magnification. Offset = s · D(λ) · ((1 − m) · h · g(h) + m · R).
  - h: image height (corner = 1). g(h) = (1 − q) + q · h². q is the "profile toward the edge": 0 = lateral chromatic aberration of 1st order per Seidel (∝ image height), 1 = ∝ image height³.
  - m: "decentered element", a fixed horizontal offset across the whole image (formerly "also in the center").
  - R: corner radius. s: strength in ‰ of the corner radius.
- **D(λ)** in x = 1/λ² (Cauchy), reference d line 587.6 nm:
  - Single lens: −(x − x_d) (red/cyan and blue/yellow).
  - Achromat: (x − x_F)(x − x_C) − (x_d − x_F)(x_d − x_C) (secondary spectrum, green/magenta, violet fringes).
  - Apochromat: (x − x_F)(x − x_d)(x − x_C) (only in the violet).
  - Normalization: single lens D(650) − D(450) = 2 (s corresponds to the old red +s/blue −s and old recipes stay equally strong). Achromat and apochromat span 2 in 400 … 700 nm.
  - Sources: Conrady (1929), Kingslake (1978), Cauchy (1836). Own implementation, no glass or lens data.
- **Per film layer:** Weights light source × layer sensitivity (× filter) over 380 … 780 nm (during baking, in the manifest and in the tables as `layerWeights`). From this per layer a distribution over D (32 intervals, distribution function and first moment). The shader samples per layer at most 1 px apart (2 … 48 samples). Each sample has the layer's share in its interval and sits at the centroid of this share. Each layer is exposed with its own image (three accesses to table A).
- **Accuracy:** For neutral edges exact up to the sampling: against the per-wavelength calculation (`lateral_ca.spectral_reference`) ≤ 0.5% of the edge step. With colored edges a small residual error remains (test < 15% of the fringe).
- **Immediately effective:** Type and profile take effect without rebaking (kernel in `FilmPass::update`).
- **Removed:** "Farbstärke innen/außen" (color strength inside/outside) (not physical) and "brightness from the unshifted image". Fields 40/41 remain for old recipes, without effect. New: fields 42/43 (type, profile). Old recipes without them: single lens, profile 1 (like the earlier calculation).
- **Photo/darkroom:** now sample the scene linearly instead of nearest pixel (OffscreenRenderer), like the viewfinder. Identical at pixel centers. Shifted samples become smooth (before, the offset jumped pixel by pixel).
- **Lab:** `nlglab/lateral_ca.py` (model, kernels, mirror of the shader, `spectral_reference`), PreviewRenderer (uniforms `lateral_ca`, `lateral_ca_type`, `lateral_ca_center`, `lateral_ca_profile`), tests `lab/tests/test_lateral_ca.py` (7). Parity case "lateral_ca" (achromat 20 ‰, decentered 10%, profile 50%): engine against lab ΔE2000 mean 0.02 … 0.06 across all films and outputs (emulator). Engine test `lens_lateral_ca_types` replaces `lens_lateral_ca_color_ramp`.
- **UI:** Look card, tab "Bausteine" (blocks): type chips single lens/achromat/apochromat, controls strength, profile toward the edge, decentered element ("Dezentriertes Glied").
- **Default:** For color films achromat at the factory, 12 ‰, profile 50%, decentered 3%. For B/W films off (see §7).
- **Viewfinder approximation (13.11.2026):** In the viewfinder (`lens2.w > 0.5`) `expose()` runs only once per pixel. Each layer additionally receives log10 of the ratio of its model channel (M·xyz shifted / unshifted). Photo and darkroom continue to compute exactly three times.
  - Measurement on the Pixel (viewfinder path, 1920×1440, sustained load, lateral chromatic aberration 12 ‰). Base cost 63 ms per frame, exact +46 ms, approximation +24 ms. The triple `expose` accounts for about half of the +46 ms (only one `expose`: +25 ms). Only 2 samples per layer: +36 ms. sRGB without `pow`: +39 ms. Reciprocity only per layer: no gain.
  - Accuracy: test `lens_lateral_ca_viewfinder_matches_photo`, deviation viewfinder − photo at most 0.068 with a fringe of up to 0.584 (limit 0.25 × fringe, before ≤ 0.08).
  - In the running viewfinder the GPU times are not meaningful: At 30 fps the GPU clocks down, the timestamps contain waiting times. The saving shows as lower load (battery, heat), not as shorter frame time. The earlier assumption (24 ms instead of 6 ms in the viewfinder due to lateral chromatic aberration) rested on these timestamps.
- **Patent situation:** docs/39 §18, low risk, design rules P20.
- **Cap for shifted light (19.11.2026):** Clipped areas are up to about 230 times brighter than white (scene Y, white = 1). An example is the television in the living room (Warm 400, HDR series, achromat 12 ‰). Lateral chromatic aberration shifted enough light from these areas into darker neighbors, even with a small share. Saturated, burned-out blue speckles arose there at the edges between foliage and sky. A blue line arose at a window edge. The lab reproduced this: clean without lateral chromatic aberration, with 12 ‰ as on the phone.
  - **Rule:** Every sample of the shifted image is capped. ref = max(Y of the scene at the pixel, CAP_REF). If the sample's Y lies above it, it is softly lowered at the same color (same ratio of components) to ref + e·K/(e + K), e = Y − ref. CAP_REF = 1 (white), CAP_KNEE K = 1. A dark pixel gets from its neighborhood at most about twice white in light. A bright pixel is not capped against itself. Scenes up to white compute exactly as before. The comparison tests against the spectral reference stay unchanged.
  - **Cap downward (20.11.2026):** The cap previously only limited the brightening of dark neighbors. Now it also applies to the opposite case in very bright areas. If a sample lies more than CAP_REF below the pixel's Y, the shortfall d beyond that is limited to d·K/(d + K). This case is only possible for pixels brighter than white. The fill uses the pixel's color. Below white nothing changes. The reason was the night photo parking lot (NLG_20261118_194746, Warm 400). Car and lamp lights (Y up to about 18) showed a sharp orange crescent on the left side of each light core. This happened because the blue layer is shifted by about 8 px and the blue was missing at the edge. Halation was not the cause, the raw is clean. Implementation: `cap(s, ref, s0)` in `lateral_ca.py`, `ca_cap(s, s0, ref)` in `film_common.glsl`. Tests: lab `test_dark_shift_into_bright_is_capped`. Engine `lens_lateral_ca_capped_dark` (fringe in the bright area at 0.9× white 0.4658, at 40× white 0.0015. The edge in the dark stays unchanged at 6.44 at 4× and 6.82 at 40× white).
  - **Discarded:** compress the whole scene before shifting and convert back afterwards. This removed the blue speckles but produced orange speckles inside the bright areas (the back-conversion is very steep near the cap).
  - **Implementation:** Lab and shader compute identically: `lateral_ca.py` (`CAP_REF`, `CAP_KNEE`, `cap()`), `film_common.glsl` (`CA_CAP_REF`, `CA_CAP_KNEE`, `ca_cap()`), for photo, viewfinder samples and neutral output. `ca_layer` gets the scene's Y at the pixel.
  - **Tests:** Lab `test_shifted_light_is_capped` (area 400 times white next to 0.05: in the dark the light stays below 2, without cap 16.8). The fringe stays visible. The area itself is unchanged. Engine `lens_lateral_ca_capped` (fringe in the dark with area 4× and 40× white: 6.44 and 6.82, so it hardly grows with the brightness).

*Old state (replaced on 12.11.2026):*

- **Photo:** in the scene image before the film (`scene.linear`). Resample the red and blue channel with scale 1 + k·r² around the image center (bilinear or bicubic), green stays. This is exact and cheap.
- **Viewfinder:** the same approach in the film shader. The scene is read per channel at a shifted location, that is three samples instead of one. With the preview LUT from docs/32 §5 this happens before the table access, so it stays cheap.
- **Coupling with the zoom:** The strength applies to the lens's full image field. With a crop (zoom) only the crop is shown, as with a real lens.
- **Lab:** `nlglab.plugins.lateral_ca`, parity ΔE ≤ 0.5.
- **Default:** For color films on at the factory (12 ‰, see §7), for B/W films off.

### 3.2 Color fringe (O2, O3)

- **Mask:**
  - For O2 the highlights above a threshold in the scene: luminance above x · white, softly faded out.
  - For O3 the edge gradient (Sobel on the log luminance).
- **Fringe:** The mask is blurred by the width in µm (pyramid as with light sources, ¼ resolution in the viewfinder). The fringe is the part outside the mask, the dark side. It tints the scene there spectrally: Violet means more blue and a little red, less green, same brightness, then capped.
- **Green behind the focus:** only with depth (bokeh path). Without depth on the bright side of the edge, selectable.
- **Viewfinder:** ¼ resolution, ≈ 0.3–0.5 ms. In "battery first" (docs/32 §8) only in the photo, the viewfinder then shows an approximation (O1-like only) or nothing. The difference is stated in the hint.

### 3.3 Color crossover (F1)

- In the D table per layer: log H → density with a small addition Δ(D) = a + b · (D − D₀). It is computed from "color of the shadows" and "color of the highlights" and converted into the layers: green = less magenta density, etc.
- Costs nothing in the viewfinder and in the photo, because it is baked along. It acts through the real film chain (B, output), therefore film-typical instead of digital.

### 3.4 Vignette (O4)

- Exposure offset per pixel before the film (EV mask), like dodge and burn. In the viewfinder a formula in the shader, no texture, so free of cost.

## 4. Switching off steps per preset

### 4.1 Today

Every film simulation runs through the whole chain. Halation, adjacency effects, reciprocity and grain compute even at strength 0, just with factor 0 or in the shader by branching. Particularly expensive are:
- in the **photo:** halation (blurring at full size), adjacency effects (two blurs), grain at full resolution, light sources (pyramid).
- in the **viewfinder:** the same passes per frame (docs/32 §1).

### 4.2 New: process plan per preset

- **Process plan** (`ProcessPlan`) during baking: It determines which steps the preset really needs:
  - **automatically:** A step with effect 0 is dropped (halation strength 0, adjacency effects 0, grain 0, reciprocity without time difference, creative block not chosen).
  - **explicitly:** The preset can switch off steps (`"off": ["adjacency", "halation"]`), even if the film would have them.
- **Engine:**
  - Switched-off passes are not recorded, their textures are not created.
  - In the shader with Vulkan specialization constants: one own pipeline per combination without the branches. This saves registers and branches in the shader. The pipelines are created during baking and cached, at most a handful of variants.
  - Photo and viewfinder use the same plan. The viewfinder can additionally omit further steps after "battery first" (docs/32 §8), the photo never.
- **Pack and lab:** `film.json` or preset gets `off` (list of plugin names), the schema a column "switchable off". Not switchable off are `film-exposure`, `develop`, `dyes` and the output. The lab computes the same plan, the parity stays.
- **Factory (full mode):** new tab "Bausteine" (blocks).
  - List of the steps of the chain with switch and estimated compute time (measured per docs/32 phase 0, e.g. "Kanteneffekte · 180 ms im Foto · 1,2 ms im Sucher" (adjacency effects · 180 ms in the photo · 1.2 ms in the viewfinder)).
  - Switched-off steps appear gray with the hint "spart …" (saves …).
  - The own preset stores `off`.
- **Recipe:** `off` of the look is written along. Old recipes have no `off` and compute as before.
- **Defaults for the bundled presets:** measure once and switch off what brings nothing visually. A candidate is adjacency effects for color negative with fine grain. The decision is made by the parity and visual comparison (ΔE < 1 between on and off).

### 4.3 Expected gain

Measure first (docs/32 phase 0). Reference from docs/07 §8: Halation, adjacency effects and light sources together account for ≈ 3–4 ms per frame in the viewfinder. In the photo they account for several hundred ms. Where a preset does not need them, this drops out entirely.

## 5. Tests

- **Lab:** every new block with reference images (color chart, edge chart, highlight points) and value tests, e.g.:
  - O1: offset of the R and B edge at the border = k · r² · image width ± 0.1 px.
  - F1: gray wedge tips as specified.
- **Engine:** parity per block (ΔE2000 mean ≤ 0.5 in the photo, ≤ 1.0 in the viewfinder). Process plan: A switched-off step is bit-identical to effect 0, a preset without `off` stays bit-identical to today.
- **Device:** time per step in the photo and in the viewfinder before and after switching off (probe like `MergeSpeedProbe`).

## 6. Decisions (user, 7.11.2026)

1. **First wave N1:** lateral chromatic aberration, color fringe, color crossover, vignette.
2. **Color fringe in the viewfinder:** as an approximation, also in "battery first".
3. **Switching off in the bundled presets:** by hand per preset.
4. **Tab "Bausteine" in the Factory:** for everyone.

## 7. Implementation status (7.11.2026)

**Implemented (wave N1):**
- **Engine** (`film_common.glsl`: `lens()`, color crossover in `film_color`):
  - Lateral chromatic aberration: Red and blue resampled from the scene image and applied as a shift to the light, which also works with light sources.
  - Color fringe: at highlights (purple fringing) or at all edges, hue selectable.
  - Lateral chromatic aberration "Auch in der Mitte" (also in the center) (8.11.2026, replaced on 12.11.2026 by "Dezentriertes Glied", see §3.1). 0 … 100% of the edge offset apply as a fixed horizontal offset everywhere (red to the right, blue to the left). The rest stays radial (quadratic toward the edge). 0% = real lens, nothing in the center. Engine field `lateral_ca_center` (index 39, appended at the end, older recipes 0, continues to apply as decentered element). Test `lens_lateral_ca_center`.
  - Soft fringe (10.11.2026, replaced on 12.11.2026 by the spectral distribution per film layer, see §3.1). "Farbstärke innen/außen" and the brightness from the unshifted image are removed, fields 40/41 without effect. The reason was hard double edges at strong lateral chromatic aberration, visible in comparisons on real photos. Red and blue are no longer sampled at one location. They are averaged over 0.6 … 1.4 of the shift (densely sampled, step at most 1 px, up to 48 locations). The brightness comes from the unshifted image (ratio, limited to 1/2 … 2). New controls: "Farbstärke innen" (color strength inside) (default 75%) and "Farbstärke außen" (color strength outside) (66%). They have a gradient over the distance from the image center. Engine fields 40 and 41 (`lateral_ca_color_inner`, `lateral_ca_color_outer`).
  - Ranges (8.11.2026, triple on request): lateral chromatic aberration 0 … 45 ‰, color fringe strength 0 … 3. Above 1 the fringe becomes wider by the same amount (at 3 threefold). It thereby reaches full color earlier. At the edge it is already fully saturated at 1. Unchanged up to 1.
  - Lateral chromatic aberration at the factory (12.11.2026, starting values replaced on the same day, see below). All 15 color films (also Kino Nacht 400 Halo) carry a field `lens` in `film.json` with the starting values 12 ‰, decentered 3% (0.03). Color strength inside/outside dropped. B/W films (S/W neutral 400, S/W warm 100/400, S/W kühl 100) have none, there it stays off. The source is `LENS` in `lab/tools/build_film.py`. `nlglab pack-export` writes the field. `pack.cpp` reads it (`PreviewTables`, `default_lateral_ca` …). `FilmPass::defaults()` sets the controls to it. In the app "Querfarbfehler" (lateral chromatic aberration) is therefore on at the factory and can be switched off. The lab does not compute it. The parity test `develop_matches_lab` sets `lateral_ca = 0` (ΔE2000 mean ≤ 0.08, unchanged). New test `pack_lens_defaults_color_only`. Saved states keep their value ("last look", own presets, mostly 0). The new defaults apply only at the next film switch.
  - Lateral chromatic aberration, physical model (implemented 12.11.2026): replaces the channel shift including "Farbstärke innen/außen". Description, formulas, fields 42/43, lab, tests and UI in §3.1. At the factory for color films: achromat, 12 ‰, profile 50%, decentered 3%. Photo and darkroom sample the scene linearly. Not yet measured on the Pixel. Patent situation: docs/39 §18, low risk, design rules P20.
  - Vignette: strength and shape.
  - Color crossover: shadows and highlights each with their own hue. Density offset per layer, for negative and slide with the appropriate sign, off for B/W paper.
- **Viewfinder and photo** use the same shader.
  - The color fringe is the same approximation in both: 16 samples on two rings instead of a blur pyramid. According to decision 2 the approximation in the viewfinder is intended. The photo gets the same so that viewfinder and photo look alike.
  - The pyramid for the photo remains as a later improvement.
- **Passing on:** twelve new values in `FilmSettings` (C, C++, JNI, Kotlin) and in the recipe under `lens`. Old recipes compute unchanged.
- **Switching off steps:** Halation and adjacency effects no longer record a pass at control 0 (`Halation::enabled`, `TileBlurPrepass::prepare`, since plan 5b, before `Adjacency`). Grain with 0 is skipped in the shader.
- **Factory:** tab "Bausteine" for everyone.
  - Switches for halation, adjacency effects and grain. Off means "spart Rechenzeit" (saves compute time).
  - Controls for the four new blocks.
  - Own presets store the state.
- **Tests:**
  - Engine `lens_*`, five tests: off bit-identical, lateral chromatic aberration, vignette, color fringe, color crossover.
  - Film parity against the lab unchanged.
  - JVM `StrengthTest.lensModulesRoundTrip`.
  - Device `Stage3UiTest.modulesTabSwitchesSteps`.

**Open:**
- **Compute time per step** in the tab: measurement per docs/32 phase 0, then the tab shows it.
- **Specialization constants** for shader variants without branches (§4.2).
- **Lab reference** for the N1 blocks (`nlglab.plugins.lens`) and parity test lab ↔ engine.
- **Waves N3–N4.**

**Wave N2 (7.11.2026, implemented):**
- **Misregistration:** Red and blue shifted against green, in µm on the film.
- **Fading:** Stored in the dark, cyan and yellow go, which gives a red or magenta cast. In light, magenta goes, which gives a green or cyan cast. At most 60% density loss.
- **Yellowing and paper texture:** The texture is a relief with light from the top left.
- **Dust and scratches:** Bright on a negative scan, dark on a slide.
- **Where computed:** Everything in the film shader after the output (`aged()`), at the location on the film in µm, so equally large in viewfinder and photo. The misregistration sits in `lens()`.
- **Tests:** `n2_misregister_and_age`, `n2_texture_dust_scratches`.
- **Switch off at the factory:** `film.json` can contain `off` (list from `halation`, `adjacency`, `grain`). The default is then control 0, can be switched on again in the Factory. The lab YAML has the same field, `export_film` writes it.

**Switched off at the factory (7.11.2026, implemented):**
- **Visual comparison:** all 19 films with one step off against full, lab, 1600 px. Halation and edges each compared without grain, otherwise the grain pattern shifts along. Subject: living room with ceiling spotlights (hard edges and bright lights).
- **Threshold:** ΔE2000 at the strongest spots (99.9%) below about 1.5, i.e. invisible.
- **Halation off:** S/W kühl 100, S/W neutral 400, S/W warm 100, S/W warm 400, Kino Tag 200, Kino Nacht 400 (99.9% ≤ 1.4).
- **Adjacency effects off:** Grün 400, Kino Tag 200, Kino Nacht 400 Halo (99.9% ≤ 1.5).
- **Grain:** on everywhere (visible, off in the viewfinder anyway).
- **Where:** `"off"` per film in `FILMS` in `lab/tools/build_film.py`. The tool passes it on to the preset (Kino Nacht 400 Halo directly in the preset). The key is in quotation marks: YAML otherwise reads `off` as "false". Added to the `film.json` of the app, pack newly signed.
- **Mac instead of Windows (08.11.2026):** All films and the app pack were regenerated on the Mac (Python 3.13, SciPy 1.18, NumPy 2.5). The data deviate only in rounding places (CSV ≤ 1·10⁻⁵). The only visibly different numbers are edge radii of layers without adjacency effects (Kino Nacht 400 blue, Warm 200 red: strength 0, radius 36.15 → 3.0 µm). The fit cannot determine the radius there. In the image it has no effect. Baking with old and new pack, all 19 films, 6 parity cases: ΔE2000 at most 0.07, on average ≤ 0.002.
