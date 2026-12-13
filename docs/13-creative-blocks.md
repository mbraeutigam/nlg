# 13 – Creative Blocks: New Plugins for the Process Chain

Plan of 24.10.2026. It extends the film and lens simulation with filters and techniques from photography and the darkroom. These include light sources (bloom), attachment filters, aperture stars, lens flares, multiple and long exposure, lab processes, light leaks and darkroom work.

**Principle as in 01, §4:** Every effect arises where it arises physically.
- A color filter changes the exposure integral.
- A light leak is additional exposure.
- Silver retention is additional density.
- Dodging is less paper exposure.

As a result every effect then goes through film curve, grain and print, and its look follows from that. No block is a layer blend mode on the finished image.

Every block is a plugin with a parameter schema (01, §2). Presets assign it values, such as "Rot" (red), "Selen" (selenium) or "Filmanfang" (film start). In the recipe it stands under a role of its own (§2, V1).

## 1. Overview

Note: Several of these blocks run in the film preview as modules of the modular pipeline (structure and hooks: docs/46-modules.md).

| No. | Block | Plugin | Slot (domain) | Preview in the viewfinder | Wave |
|---|---|---|---|---|---|
| 1 | Light sources (glow, diffusion, veil) | `glow`, `diffusion`, `veil` | OPTICS (`scene.linear`) | pyramid, ≈ 1.5 ms | K1 |
| 2 | Color filter in front of the lens | `nlg.mod.filter` | SPECTRAL | folded into table A, 0 ms | K1 |
| 3 | Graduated gray filter | `graduated` | SPECTRAL + mask | exposure offset or second A lookup, ≤ 0.3 ms | K1 |
| 4 | Aperture stars, star filters | `starburst` | OPTICS | rays at ¼ resolution, ≈ 0.8 ms | K2 |
| 5 | Lens flares, ghost images | `flare` | OPTICS | sprites per light source, ≈ 0.5 ms | K3 |
| 6 | Anamorphic | `anamorphic` + bokeh parameters | OPTICS | streaks ¼, ≈ 0.4 ms. Bokeh in the bokeh budget | K3 |
| 7 | Tilt-shift | bokeh parameters + `perspective` | OPTICS | in the bokeh or warp budget | K3 |
| 8 | Pinhole, zone plate | `pinhole` | OPTICS | pyramid, ≈ 0.6–1.1 ms | K2 |
| 9 | Multiple exposure | `multi-exposure` (+ `sandwich`) | EXPOSURE (`film.exposure`) | first exposure as texture, ≈ 0.2 ms | K1 |
| 10 | Long exposure by stacking | `stack` | SOURCE (→ `scene.linear`) | accumulation buffer, ≈ 0.5 ms | K2 |
| 11 | Silver retention (bleach bypass) | `silver-retention` | DEVELOPMENT or PRINT | folded into table B, 0 ms | K2 |
| 12 | Cross processing | `cross-process` | DEVELOPMENT | rebake D and B, 0 ms | K2 |
| 13 | Expired film | `aging` | EXPOSURE + DEVELOPMENT | uniform values like push, 0 ms | K1 |
| 14 | Light leak, film start | `light-leak` | EXPOSURE | texture in the exposure step, ≈ 0.2 ms | K1 |
| 15 | B/W paper, grade, split grade | `paper-bw` | PRINT (`film.density` → `print.density`) | B with 4 channels, times as uniform values, 0 ms | K2 |
| 16 | Dodging and burning | `dodge-burn` | PRINT/SCAN | mask texture, ≈ 0.2 ms | K2 |
| 17 | Toning (selenium, sepia, iron blue) | `toning` | PRINT (`print.density`) | 1D table density → color, 0 ms | K2 |
| 18 | Sabattier effect | `second-exposure` | DEVELOPMENT or PRINT | rebake 1D + Mackie lines ¼, ≈ 0.3 ms | K2 |

IDs without a prefix are called `nlg.op.<name>`. The preview times are estimates for 1080p on a mid-range GPU, measurement per 08 §7. Waves K1–K3 are in §9.

Already planned in 01 and not elaborated further here: edge printing (`edge-print`), dust and scratches (`dust`). They follow the same preliminary work.

## 2. Preliminary Work in Pipeline and Lab

Today the lab knows only two roles (film, output), a chain without side inputs and no optics. Before the blocks it needs:

| No. | Preliminary work | Content | needed by |
|---|---|---|---|
| **V1** | **Roles and insertion by slot** | New roles in the recipe: `lens` (lens), `filter` (attachment filter, list), `capture` (multiple, long), `lab` (process, aging, light leak), `darkroom` (paper interventions, toning). Every plugin class names slot and rank. `build()` inserts the plugins of all roles stably by slot and rank. The domain check remains. Value keys as before `role/target.param`. | all |
| **V2** | **Spectral modifiers** | Plugins `nlg.mod.*` supply a transmission T(λ), optionally with a mask. `film-exposure.prepare` multiplies it into the weights (`S'ᵢ = T · Sᵢ`). In the preview this ends up in table A. | 2, 3 |
| **V3** | **Exposure function and side inputs** | `film-exposure` puts `ctx.expose(scene, ev, t)` into the context. That is exposure plus reciprocity for a further scene. `ctx.sources` holds second images and image sequences. The CLI gets `--second foto2.dng` and `--frames ordner/`. | 9, 10 |
| **V4** | **Domain `print.density` and component model** | Print and paper output `print.density`, projection and the new reflection viewing read it. `DyeModel` becomes a component model: dyes, silver, mask, toning products, each component with a spectrum. `film.density` gets an optional silver channel. Table B of the print is split in two (dye amount → print log H, then print curve), as with the scan. Printing lights thereby become uniform values. | 11, 15, 16, 17, 18 |
| **V5** | **Masks in the recipe** | Vector masks in mm on the film: gradient (line, angle, width) and brush strokes (polyline, radius, edge width, strength in stops). The app rasterizes them per quality level, so they are resolution-independent. Random shapes depend on the seed. | 3, 14, 16 |
| **V6** | **Optics building blocks in the lab** | Energy-conserving convolution (direct, FFT, Gaussian pyramid), decomposition of `scene.linear` into 6–8 spectral bands via the upsampling, detection of bright sources. The color-aberration block needs the same decomposition (03 §6). | 1, 4, 5, 6, 8 |
| **V7** | Depth and bokeh renderer | from 03 and phase 2 (05), not part of this plan | 6, 7 |

**Status of the photos:** Creative blocks do not change the film preset. The photo remains "Original" in the sense of 01 §2. The recipe and the authenticity report list the blocks ("Warm 400, red filter, selenium"). If a block changes the film itself (cross processing, aging), the status states this explicitly ("Warm 400, cross-processed").

## 3. Optics and Attachment Filters

### 3.1 Light Sources: Glow, Diffusion, Veil (`glow`, `diffusion`, `veil`)

This is the physical form of "bloom". The physics is in 03 §5.3. The implementation is added here. In the app the group is called "Leuchten" (light sources).
- **Glow** (spherical aberration): `PSF = (1 − η) · δ + η · Halo(r; w)`. The halo width w grows with the opening roughly like N⁻³. The share η drops when stopping down. The lens preset stores η and w per aperture from the lens lab (03 §7).
- **Diffusion** (attachment filter): `PSF = (1 − s) · δ + s · K_long`. K_long is a sum of 3–4 Gaussian kernels and approximates a power-law tail `r^−k`. The scattering angle is a property of the filter, so the radius on the film grows with focal length.
- **Veil** (coating): `L' = (1 − g) · L + g · L̄_kernel`, kernel very wide. g follows from the coating era (uncoated, single, multi-coated) and the number of glass-air surfaces.
- **Parameters:** basic strength, size. Expert kernel shape, spectral behavior (scatter slightly bluer with fine particles).
- **Computation path:** in `scene.linear`, i.e. with HDR. Only real highlights glow visibly, the energy is conserved.
- **Preview:** sum of weighted levels of the mip pyramid (07 §4). The weights are fitted to the kernel shape.
- **Presets:** Aura 135 (glow), Flou ⅛–1 and Flou Noir (diffusion), Patina 35 (veil) from 06. Plus "Leuchten" (light sources) as a preset of its own for every lens.
- **Check:** integral of the PSF = 1 (energy ±0.5 %). Midtones of a normal scene change by ΔE < 1 at strength ¼. Glow shrinks when stopping down.
- **Bloom tint (19.11.2026):** Additional, switchable option of the app bloom (variant A "tinted", docs/39 §21). Two controls at the end of the field table: `bloomTint` (strength 0 … 1, default 0 = off) and `bloomTintHue` (hue in degrees, default 30°, warm orange). The JNI array has 55 values. `settings.lens` in the recipe has 40 values (new group 39 … 40, old recipes: tint off). The factor per channel in linear sRGB is T = mix(1, hue, strength), normalized to Y = 1 (`bloom_tint` in `optics.cpp`, shader `optics_scale.frag`. Since plan 5b: `modules/scene_optics/prepass/scene_optics.cpp` and `scene_optics_scale.frag`). When adding up, the code weights only the scattered light with it (XYZ → sRGB, × T, back). The brightness of the glow remains. The bright field keeps its color. Strength 0 is bit-identical to before. Viewfinder and photo run the same code, also the fast path when the user drags the control. In the app: pro tab "Bausteine" (modules) with "Bloom-Tönung" (bloom tint) (0–100 %, only when bloom > 0) and "Farbton" (hue) (0–360°, only when tint > 0). The simple look card has a row "Bloom-Farbe" (bloom color) (color swatches as with split toning, only when bloom > 0). A newly chosen color gets strength 50 %. Tests: `lens_bloom_tint` (warm: R/B of the glow 1.0 → 6.6 at full strength, brightness 0.0845 → 0.0864), `FilmSettingsArrayTest`, `RecipeCompatTest.bloomTintIsOptional`, `LookCardTest.bloomTintColors`. Deliberately not: tinted Flou filters in the lab (`nlg.op.diffusion`). The lab does not compute the app bloom.
- **Neutral bloom (19.11.2026):** A further bloom setting: The glow can shine in the white of the scene light instead of in the color of the light. The reason was a night photo with LED street lamps that glow violet under the warm white balance (3,570 K) (white-balanced in the raw R/G 1.69, B/G 2.12, not blown out). The bloom spread this color, the glow looked lavender. Control `scene_optics.bloom_neutral` (0 … 1, default 0 = off, Kotlin property `bloomNeutral`) at the end of the field table. The JNI array has 56 values. Since format 3, the recipe stores it under this name in `settings` (before as the 41st value of the list `settings.lens`, old recipes: 0). If the value is missing, the default applies. When adding up, the code blends the scattered light by the share `bloomNeutral` toward the white of the scene light at equal brightness Y (a = mix(a, Y·white, k)). The bloom tint follows (`optics_scale.frag`, `optics.cpp`. Since plan 5b: `modules/scene_optics/prepass/scene_optics_scale.frag`, `scene_optics.cpp`). The white comes from the illuminant when baking (`Pack::bake`, `PreviewTables::scene_white_xyz`, XYZ with Y = 1). In the viewfinder the camera image is already white-balanced, there D65 applies. Only the control acts. Nothing comes from the image content (docs/39 §21, P23). Strength 0 is bit-identical to before. The preset "Standard" sets 100 % (`settings: scene_optics.bloom_neutral: 1.0`, docs/45). Since 20.11.2026 this applies to all films: `scene_optics.bloom_neutral: 1.0` is in all lab presets (`lab/presets/film/*.yaml`, block `settings`) and in the `film.json` of the packs ("defaults"). Reason: With the bloom default 10 % and `bloomNeutral` 0 the glow around the LED lights of the night photo parking lot shone lilac-pink (light color under warm white balance). The pro control default 0 still applies to recipes without the value. In the app: pro control "Bloom neutral" (0–100 %, only when bloom > 0). The row "Bloom-Farbe" of the simple card now shows "Natürlich" (natural) instead of "Aus" (off) (color of the light, neutral 0, no tint) and "Weiß" (white) (neutral 1, no tint). A chosen color tints with 50 % and leaves the neutral share as it is. Tests: `lens_bloom_neutral` (violet light: distance of the glow from gray 1.087 → 0.039. Brightness equal to that of a gray light of equal brightness Y, 0.0640 to 0.0640. 0 = bit-identical), `test_pack`, `film_settings_*` (56 fields), `FilmSettingFieldsTest` (formerly `FilmSettingsArrayTest`), `RecipeCompatTest`.
- **Bloom default and levels (20.11.2026):** All films have 5 % bloom from the factory (before 10 %). The simple look card has the levels 0 / 5 / 10 / 15 / 25 / 50 / 75 / 100 % (new 5 %), `LookSteps.BLOOM` in `feature/darkroom/.../LookCard.kt`.
- **Accuracy in the brightened viewfinder (20.11.2026):** Cause: The light-sources chain (scene_optics_src → scene_optics_scale/blur → film, until plan 5b optics_src and optics_scale) stores the scene light in fp16 textures. In the viewfinder the camera image is only brightened in the film by its own brightening (up to +5 EV). In very dark scenes the scene values before that lie so low that channels fall into the subnormal fp16 range (below about 6·10⁻⁵). There they lost on average about 78 % in the chain (measured: ratio bloom/sharp 0.22 for Z between 10⁻⁶ and 3·10⁻⁵, otherwise 1.00). With almost pure red, dark light (camera values near black) blue in the model RGB thus became zero or minimally negative. The blue layer got no light, the scan showed rich blue (B 0.64 instead of 0.008). Symptom: flickering blue patches in the dark viewfinder (Warm 400, lateral chromatic aberration 12 ‰ and bloom from the factory), only in every second camera image, because the camera near black jumps between slightly bluish and slightly reddish images. Found with a playback test: 150 stored camera images through the real film shader on the Pixel, intermediate values read out. Rule: With camera input with brightening (EV > 0) the light-sources textures store the light prescaled by 2^EV (at most 2^12). The film divides again when reading. The threshold "bloom only highlights" is scaled along. Otherwise factor 1, photos compute bit-identically as before. Implementation: `FilmPass::optics_scale()` (`film_pass.cpp`), uniform `optics.y`, `optics_src.frag`, `film_common.glsl` (reading `optics_tex`), `optics.cpp` (threshold). Check: playback test 0 % blue pixels (before 1.5–1.9 % in the affected images). Device test in the dark 8 screenshots without blue. Engine tests `film_*`, `pack_bake_scene_optics_matches_lab`, `viewfinder_*` passed.

### 3.2 Color Filter in Front of the Lens (`nlg.mod.filter`)

- **Physics:** `S'ᵢ(λ) = T_F(λ) · Sᵢ(λ)`. The scene spectra come from the upsampling, so the filter acts spectrally correctly: A red filter darkens blue sky and lightens skin and lips (02 §2.9).
- **Filter factor:**
  - Without compensation the image becomes darker by the factor `∫E·T·S_V / ∫E·S_V`, computed with the overall sensitivity of the film.
  - With "exposure through the filter" the virtual camera opens up by the filter factor, like a photographer. This is the default.
- **Filters, named by effect (06):**
  - Yellow (edge 500 nm), orange (550 nm), red (590 nm), dark red (630 nm), green (maximum 530 nm, broad), blue.
  - Didymium (13.12.2026, docs/50 #2): own curve with the absorption bands of neodymium and praseodymium, see modules/filter/README.md.
  - Conversion warm/cool in mired. Their transmission is exactly the ratio of two Planck spectra, `T(λ) ∝ B(λ, T₂) / B(λ, T₁)`.
  - The edge filters have their own smoothed curves that follow typical measured curves (model internal).
- **Parameters:** basic filter, compensation on/off. Expert edge position, steepness, own transmission curve.
- **Preview:** Table A is baked with the new weights (a few ms on the GPU), afterwards the filter costs nothing.
- **Not possible:** Polarizing filter. The polarization is no longer contained in the photo.
- **Check:** A gray filter gives a pure EV shift. S/W neutral 400 with red makes the sky-blue patch of the color chart darker by ≥ 1 stop and leaves the gray card unchanged with compensation.

### 3.3 Graduated Gray Filter (`graduated`)

- **Physics:** Location-dependent transmission `T(x, λ) = 1 − m(x) · (1 − T_F(λ))`. Because the exposure is linear in the spectrum, exactly `H = (1 − m) · H_without + m · H_filter` holds.
- **Transition:** The mask m is a gradient (V5). The filter sits directly in front of the lens, so the lens images its edge out of focus. The transition width on the film grows with the pupil diameter f/N. A hard edge becomes soft at open aperture, as in reality.
- **Parameters:** basic strength (1–3 stops), hard/soft, angle, position. Expert color (neutral, tobacco, blue), inverted gradient (densest point in the middle, for sunsets).
- **Preview:** Neutral it is a location-dependent log-H offset, one arithmetic operation. In color it is two A lookups, blended with m, and only where 0 < m < 1 or m = 1.
- **Check:** m = 0 is bit-identical with no filter. The blending rule agrees with the exact path (ΔE ≤ 0.2).

### 3.4 Aperture Stars and Star Filters (`starburst`)

- **Aperture stars** arise from diffraction at the polygonal aperture: `PSF(λ) = |𝓕{P}(x / λf)|²`.
  - N blades give N rays for an even number and 2N for an odd number.
  - The rays become longer when stopping down because the diffraction pattern grows with λN.
  - They have color fringes because the length is proportional to λ.
  - Blade count and roundness are already in the lens preset (03 §2).
- **Star filter:** a grid of engraved lines. Each set of lines produces a pair of rays perpendicular to the lines. The filter gives 4, 6 or 8 rays, clearly longer than aperture stars. Parameters: line spacing (length, strength), rotation, strength.
- **Computation path (final):** PSF per spectral band via FFT from the aperture shape, convolution of the whole image, energy-conserving (V6).
- **Preview:** Bright parts at ¼ resolution are smeared with directional blurs along the N directions (logarithmic steps, 3–4 passes per direction). The band colors come via a small 1D table along the ray.
- **Presets:** "Stern 4", "Stern 6", "Stern 8" (star 4/6/8) (filter). Aperture stars belong to every lens preset.
- **Check:** Number of rays N or 2N. Energy preserved. Ray length grows linearly with the f-number.

### 3.5 Lens Flares and Ghost Images (`flare`)

- **Physics (simplified matrix method after Hullin et al. 2011):** Every ghost is a light path with two reflections at glass surfaces.
  - Position and size follow paraxially from 2×2 ray matrices: The ghost lies on the line through light source and image center at `x_g = a_g · x_q`, a_g can be negative.
  - Its shape is the blurred image of the aperture.
  - The brightness is the product of the two residual reflections `R₁(λ) · R₂(λ)`.
- **Coating color exactly:** The residual reflection of a λ/4 layer (MgF₂) follows from thin-film interference and is minimal at 550 nm. Single-coated ghosts therefore become magenta to violet, uncoated ones bright and colorless. The formula needs no measurement data.
- **Extended sources:** Ghost image = (bright parts, scaled by a_g) ⊛ aperture disc × R₁R₂(λ). This also works for windows and rows of lamps, not just points.
- **Data:** Ghost table per lens (a_g, defocus, surface pair) from the lens lab (03 §7), at most 16–32 relevant ghosts.
- **Preview:** Bright sources from the ¼ image (at most 8), one sprite with aperture shape per ghost. The veil comes from `veil` (3.1).
- **Check:** Without a bright source no flare. Ghosts lie on the line through the image center. Brightness ∝ R₁R₂. Changing the coating era changes color and strength.

### 3.6 Anamorphic (`anamorphic`)

- **Physics:** A cylindrical attachment squeezes the image horizontally (1.33×, 1.5×, 2×).
  - Bokeh discs become vertically oval, as bokeh parameter `squeeze`.
  - Reflections at the cylinder surfaces produce horizontal light streaks, mostly bluish due to the coating.
  - Slight "mumps" distortion via the shared warp.
  - The aspect ratio is chosen via crop (e.g. 2.39 : 1, 09 §3.4).
- **Streaks:** horizontal convolution of the bright parts with a long kernel (power law), color from the coating, length ∝ focal length.
- **Preview:** Streaks at ¼ resolution. The oval bokeh needs depth (V7).
- **Preset:** "Ovalis 40 A" (preliminary search passed, 06 §3).
- **Check:** Streaks only horizontal. Bokeh aspect ratio = squeeze factor.

### 3.7 Tilt-Shift (Bokeh Parameter `tilt`, Plugin `perspective`)

- **Tilt (Scheimpflug):** The plane of focus is tilted. For points on a tilted plane the disparity is linear in the image coordinates: `d_f(x, y) = d₀ + t_x · x + t_y · y`. The bokeh renderer uses d_f(x, y) instead of a fixed value (03 §2), nothing more is needed. Tilting the other way gives the miniature effect.
- **Shift:** A shift in the large image circle corresponds to a perspective correction (converging lines). It runs as a homography in the shared warp with distortion and lateral chromatic aberration. The position comes from the orientation sensor at capture time or from vanishing lines.
- **Parameters:** tilt angle and direction, shift horizontal and vertical (mm).
- **Preset:** "Inclina 90 TS" (preliminary search passed, 06 §3).
- **Check:** Tilt angle 0 gives normal bokeh. The line of focus lies where the plane puts it (synthetic scene with known depth).

### 3.8 Pinhole and Zone Plate (`pinhole`)

- **Pinhole:** `PSF(λ) = disc(D) ⊛ Airy(1.22 · λ · f / D)`.
  - Optimum per Rayleigh: `D ≈ 1.9 · √(f · λ)`, e.g. 0.3 mm at f = 50 mm.
  - Infinite depth of field, hence without a depth map. The phone photo is sharp almost everywhere, the convolution is correct for it.
  - Strong natural vignetting (cos⁴θ) and mechanical vignetting from the foil thickness.
  - The f-number is at f/150–f/300. The virtual exposure time thereby becomes long, and reciprocity acts by itself.
- **Zone plate:**
  - Focal length `f = r₁² / λ`, so strongly chromatic: Only one wavelength is sharp, the others are defocused.
  - About 10 % of the light goes into the first-order focus, about 25 % remains as undiffracted zeroth order. This gives a broad, colored halo.
  - Computed in spectral bands (V6).
- **Preview:** Gaussian pyramid with weights fitted to the PSF. The zone plate gets an additional broad halo term.
- **Presets:** "Lochblende 0,3" (pinhole 0.3) and "Zonenplatte" (zone plate) (descriptive) in the lens "Pertusa 50" (preliminary search passed, 06 §3).
- **Check:** The PSF width has its minimum at Rayleigh's D. The time becomes long enough that reciprocity kicks in. The zone plate shows color fringes at the halo.

## 4. Capture

### 4.1 Multiple Exposure (`multi-exposure`, `sandwich`)

- **Physics:** `H = Σₖ Hₖ` in `film.exposure` (01 §4).
  - Each partial exposure has its own exposure compensation and its own time.
  - Reciprocity acts per partial exposure before the sum, halation on the sum. Halation is linear, so this is equivalent.
  - An expert parameter gives the intermittency effect: Several short exposures act slightly weaker than one long one.
- **Flow:** in the camera "do not advance the film". The next capture lands on the same image. The recipe holds the partial exposures (V3).
- **Sandwich** (darkroom): two negatives on top of each other. Densities add in `film.density`, including twice base and mask.
- **Parameters:** basic number of exposures, EV per exposure (default −1 for two). Expert intermittency, offset and rotation.
- **Preview:** The first exposure exists as a log-H texture at viewfinder resolution (≈ 8 MB) and is added in the merged pass, with one texture fetch. While composing you see the ghost image.
- **Check:** Twice the same scene at −1 EV each gives one capture at 0 EV (without reciprocity and intermittency, ΔE ≤ 0.1).

### 4.2 Long Exposure by Stacking (`stack`)

- **Physics:** Exposure is an integral over time. N images of an image sequence (raw burst or video) are averaged in `scene.linear`, `H = t_virtual · Ē`.
  - Moving things really blur: water, clouds, light trails.
  - The virtual time enters the reciprocity.
  - A virtual gray filter results from the aperture and time that the virtual camera sets.
- **Gaps:** If each single frame exposes shorter than the frame interval, stroboscopic gaps arise with fast objects. The camera therefore requests the longest single time (≈ 360° shutter). An optional frame-interpolation compensation is expert.
- **Alignment:** optionally to the static background (handheld), moving parts stay blurred.
- **Parameters:** basic time (0.5–30 s), handheld on/off. Expert single-frame rate, compensation.
- **Preview ("live long exposure"):** moving average in an RGBA16F buffer. You see the result during capture. Cost: ≈ 16 MB of memory traffic per frame (08 §5), only while active.
- **Check:** N equal images give exactly one image. The reciprocity sees the virtual time. The alignment error on the static test subject is < 0.5 px.

## 5. Film and Lab

### 5.1 Silver Retention, Bleach Bypass (`silver-retention`)

- **Physics:** Without bleaching the developed silver remains in the film next to the dyes.
  - The silver amount follows the developed amount per layer: `D_Ag = r · Σₖ wₖ · (aₖ − fogₖ)`. Here r is the retained share (0–1) and wₖ the silver-to-dye ratio of the layer.
  - Silver is almost neutral, with density rising slightly toward blue.
  - Result: more contrast, less saturation, deeper black. This follows from the component model (V4), without own curves.
- **Position:** at the end of development after the grain. The silver thus takes over the grain of the layers, as in reality. Variant "on the print" (cinema print, cinema look with deep black) in the PRINT slot on `print.density`.
- **Parameters:** basic share (0–1), stage (negative or print). Expert wₖ, silver spectrum.
- **Preview:** Silver is a function of the dye amounts and is folded into table B. Cost 0.
- **Data:** Silver spectrum from the literature. wₖ estimated, comparison with reference scans.
- **Check:** r = 0 is bit-identical. Gray stays neutral. Saturation drops monotonically with r.

### 5.2 Cross Processing (`cross-process`)

The reversal follows from the chemistry, so no measured curves are needed:
- **Slide in the negative process:** The color developer develops the exposed silver halide directly into dye. The dye amount is thus what the reversal process would have removed as "exposed": `a_cross(H) = a_max + a_min − a_slide(H)` per layer.
  - Result: a negative without mask with the contrast of the slide film, i.e. very steep.
  - The layers have different slopes, which gives the typical color shifts.
  - Default output: scan.
- **Negative in the slide process:** The first developer removes the exposed halide, dye forms from the remainder: `a_pos(H) = a_max + fog − a_neg(H)`.
  - Result: a flat positive. The orange mask remains and gives a strong color cast.
  - Default output: light table.
- **Process activity:** Factor on the slope (like push, uniform values) and fog.
- **Extension:** The mask of a color negative is actually image-dependent (couplers that did not react). With V4 it becomes a component of its own `m · (a_max − a)/a_max`. This also improves the normal simulation.
- **Preview:** D and B are rebaked (1D and 33³). Afterwards it costs nothing.
- **Data status:** "Schätzung" (estimate) (no test rolls, §11).
- **Check:** a_cross + a_slide is constant. Crossing twice makes no sense and is rejected by the check. The output is switched accordingly.

### 5.3 Expired Film (`aging`)

- **Physics:** Storage time and temperature make fog grow, differently per layer. Sensitive layers and high-speed films are affected more.
  - Speed and contrast drop.
  - Background radiation (cosmic and terrestrial) gives additional fog, proportional to time and grain size, i.e. to ISO.
  - Model per layer k:
    ```
    Δfogₖ = (αₖ · e^(−Eₐ/R · (1/T − 1/T_ref)) + βₖ · ISO^γ) · years
    Δlog Hₖ = cₖ · Δfogₖ          contrast factor gₖ = 1 − dₖ · Δfogₖ
    ```
  - More fog automatically gives more grain, because grain arises from the density (11).
- **Parameters:** basic years, storage (freezer −18 °C, refrigerator 5 °C, room 20 °C, attic 30 °C, glove compartment 45 °C). Expert radiation, rates per layer. Optionally "luggage scanner": a broad, wavy fog stripe as exposure (as in 5.4).
- **Preview:** Δlog H, contrast factor and Δfog are the same three uniform values per layer as with push (08 §8). Cost 0.
- **Data:** Rules of thumb (with room storage about 1 stop overexposure per decade) and literature. Data status "Schätzung" (estimate) (§11).
- **Presets:** "Kühlschrank, 10 Jahre" (refrigerator, 10 years), "Dachboden, 20 Jahre" (attic, 20 years), "Handschuhfach, 3 Sommer" (glove compartment, 3 summers).
- **Check:** 0 years is bit-identical. Fog grows monotonically with time and temperature. High-speed film ages faster.

### 5.4 Light Leak and Film Start (`light-leak`)

- **Physics:** Additional exposure in the EXPOSURE slot (01 §4).
  - **Back wall:** Light comes through the base. It first hits the red layer and is attenuated by the antihalation layer and the layers above it. Weights per layer from the film structure. `antiHalation` from the halation is used along. A film with a rem-jet layer (Kino Nacht) gets hardly any light leak, without a rem-jet layer a lot. The color thus results by itself as orange-red.
  - **Front** (bellows, mount): normal layer sequence, i.e. the color of the light source.
  - **Film start:** The first frames of a roll are flashed from the end when loading, often to saturation.
- **Place and time:** A leak sits fixed in the camera and therefore hits every frame at the same place. Its strength grows with the time since the last capture. The timestamps come from the capture. Seed per roll, strength per frame.
- **Shapes:** soft tongues from the edge, stripes along the film travel direction, traces of the perforation (V5, randomness with seed). Light color daylight or room light.
- **Parameters:** basic strength (EV above the gray card, typically +4 … +10), type (back wall, front, film start), position. Expert shape seed, light type, time dependence.
- **Preview:** Texture at ¼ resolution, added in the exposure step like the halation. Cost ≈ 0.2 ms.
- **Check:** Strength 0 is bit-identical. Back wall is red-dominant. Kino Nacht with rem-jet layer is at least 10× weaker. The same seed gives the same position across the roll.

## 6. Darkroom

### 6.1 B/W Paper, Variable Grade, Split Grade (`paper-bw`)

- **Physics:**
  - Variable-grade papers contain two emulsions: a blue-sensitive, hard one and a green-sensitive, soft one.
  - A filter on the enlarger (yellow ↔ magenta) distributes the light. The density is the sum of both silver images, `D = D_hard(log H_b) + D_soft(log H_g)`.
  - The exposures come spectrally from enlarger light × filter × negative transmission × paper sensitivity. A color negative on B/W paper therefore becomes flat through the mask, as in reality.
- **Grade 00–5:** filter choice, fitted to the datasheet curves per grade.
- **Split grade:** two exposures, soft (grade 00) and hard (5): `H_b = t₀ · F₀,b + t₅ · F₅,b`, `H_g` likewise.
- **Enlarger:** condenser or diffuser. The Callier effect makes silver negatives harder under the condenser (Q ≈ 1.3–1.5), dye images hardly.
- **Paper and viewing:**
  - Baryta paper glossy (D_max ≈ 2.2) or matte (≈ 1.7). D_max limits the surface reflection.
  - New reflection viewing: `D_eff = −log₁₀(10^−D + r_surface)` under D50.
  - Paper tone warm, neutral or cool via the silver spectrum (grain shape).
- **Domain:** `film.density` → `print.density` (silver, 1 channel) → reflection → `output.linear` (V4).
- **Preview:**
  - B becomes a 3D table with 4 channels (F₀,b, F₀,g, F₅,b, F₅,g).
  - Times or grade are uniform values, followed by two 1D curves and a 1D table density → color.
  - Grade and split grade can thus be moved live. Cost as before B.
- **Data:** Datasheets for variable-grade papers (internal models: V-04, V-05), digitized like the films. Silver spectra from the literature.
- **Output presets (descriptive):** "Baryt Glanz" (baryta glossy), "Baryt Matt" (baryta matte), "PE Glanz" (PE glossy), each neutral and warm.
- **Check:** Datasheet curves per grade are hit (ΔD ≤ 0.05). Split grade soft only gives grade 00. Color negative on B/W paper is flatter than silver negative.

### 6.2 Dodging and Burning (`dodge-burn`)

- **Physics:** Locally more or less paper exposure, `H' = 2^EV(x) · H`.
  - The tool above the paper casts a blurred shadow. The edge width grows with the height of the tool and with the movement during exposure. Parameter "Kantenbreite" (edge width) in mm.
  - With split grade a stroke acts on the soft, the hard or both exposures.
- **Effect per output:**
  - Scan: on the reconstructed exposure e.
  - Color print: on the print log exposure (split table B, V4).
  - B/W paper: on t₀ and t₅.
  - In all three cases the paper or output curve applies afterwards, as in the darkroom.
- **Masks:** Brush strokes in mm (V5), plus "burn edges" as a preset. The automatic variant remains the dynamic mapping (10 §3).
- **Preview:** Mask texture at ¼ resolution, one texture fetch. Cost ≈ 0.2 ms.
- **Check:** empty mask is bit-identical. +1 EV in the stroke gives exactly one stop more paper exposure. The edge width is independent of the output size.

### 6.3 Toning (`toning`)

- **Physics:** A toner converts silver into another compound with its own spectrum. The order depends on the density:
  - **Selenium:** converts silver into silver selenide, densest places first: `f(D) = 1 − e^(−k · t · D)`. Shadows become purple-brown, D_max rises by ≈ 0.1–0.2.
  - **Sepia** (bleaching + sulfur): The bleach dissolves thin silver completely first. Partial bleaching gives a partial toning with brown highlights and black shadows. Redevelopment to silver sulfide (yellow-brown).
  - **Iron blue:** converts silver into Prussian blue with intensification (density × 1.2–1.5) and a slightly blue fog in the paper white.
- **Components:** silver, Ag₂Se, Ag₂S, Prussian blue, each with a spectrum (V4, data from the literature).
- **Parameters:** basic toner, time or strength. Expert degree of bleaching (sepia), dilution. Combinations in order, e.g. sepia, then selenium.
- **Preview:** B/W paper is a function of the silver density. The toning sits in the 1D table density → color and is rebaked in microseconds. Cost 0.
- **Check:** Time 0 is bit-identical. Selenium colors shadows before highlights. Sepia with partial bleach tones highlights before shadows. Paper white remains unchanged with selenium and sepia.

### 6.4 Sabattier Effect (`second-exposure`)

- **Physics:** During development the film or paper is exposed once more uniformly.
  - First image after the time fraction τ: `D₁ = Γ(τ) · C(H₁)` with `Γ(t) = Γ∞ · (1 − e^(−kt))`.
  - The second exposure H₂ acts attenuated by the already developed silver on the remaining halide: `H₂' = H₂ · 10^(−D₁) · (1 − D₁ / D_max)`.
  - Both images develop to completion, `D = D₁(final) + Γ(1 − τ) · C(H₂')`. The result is a partial tone reversal.
- **Mackie lines:** Development products (bromide) diffuse from dense areas and inhibit the development of the second image next to them: `D₂' = D₂ · e^(−m · max(0, G_r ⊛ D₁ − D₁))`, r ≈ 50–100 µm. This gives bright lines at edges.
- **Position:** on the film (DEVELOPMENT, per color layer, colored Sabattier images) or on the paper (PRINT, classic).
- **Parameters:** basic time τ, strength of the second exposure (EV). Expert Mackie strength and radius, light color of the second exposure (color film).
- **Preview:** The pointwise part is a new 1D curve (rebake in µs). The Mackie lines run like the adjacency effects at ¼ resolution. Cost ≈ 0.3 ms.
- **Check:** H₂ = 0 is bit-identical with normal development. For large H₂ the characteristic becomes non-monotonic (reversal). Mackie lines lie only at edges.

## 7. Preview: What Is Folded Where

Most blocks cost nothing in the viewfinder because they fall into the existing tables of the preview chain (08 §8):

| Kind | Blocks | Mechanism |
|---|---|---|
| folded into table A | color filter, graduated filter (colored: second A) | new weights, rebake |
| uniform values | aging, process activity, grade, split-grade times, printing lights (with V4) | like push and contrast |
| folded into D or B | silver retention, cross processing, Sabattier (pointwise), toning | rebake (ms) |
| textures in the exposure step | multiple exposure, light leak, graduated filter neutral | 1 texture fetch |
| masks in the output step | dodging, burning | 1 texture fetch |
| own passes, reduced | light sources, stars, flares, anamorphic streaks, pinhole, Mackie lines, long-exposure accumulation | pyramid or ¼ resolution |

Since plan 3 of the modular pipeline every block is a module (`modules/<id>`, selectable via `selectable`). The baking is in `bake_from_pack`, see docs/46 §8.1 and §8.2.

Implemented (12 M2, step 2): graduated filter, light sources, light leak, multiple exposure, dodging/burning, toning and Sabattier with Mackie lines. Light sources runs via Gaussian kernels at full or downscaled resolution instead of via the mip pyramid so that it matches the lab. Sandwich stays in the development space.

The optics passes step down first when warm (07 §9). All spatial blocks at the same time cost up to ≈ 5 ms per frame. The app therefore limits the simultaneously active optics passes to the budget from 07 §5.

## 8. Data and Sources

| Block | Data | Provenance | Status until measurement |
|---|---|---|---|
| Color filter | transmission curves | idealized by effect, comparison with measured curves (internal) | close to measured |
| Conversion | Planck ratio | formula | exact |
| Coating | residual reflection | thin-film formula | exact |
| Glow, ghosts, aperture stars | PSF, ghost table | lens lab (03 §7) | from ray tracing |
| Silver, toning products | spectra | literature | literature |
| B/W paper | curves per grade, sensitivities | datasheets (internal) | datasheet |
| Cross processing | – | derived from the film curves | estimate (permanent) |
| Aging | rates per layer | rules of thumb, literature | estimate (permanent) |
| Light leak | layer weights | film structure, antihalation | estimate |
| Sabattier | Γ(t), Mackie values | literature, test rolls | estimate |

Status and provenance are in the preset as with the films (`dataStatus`, 02 §6). Manufacturer names internal only (06).

## 9. Order and Placement

Lab first, as with the films: Every block gets model, presets, test report and preview folding in the lab before the engine gets it.

| Wave | Preliminary work | Blocks | Why this order |
|---|---|---|---|
| **K1** | V1, V2, V3, V5 | color filter, graduated filter, multiple exposure, aging, light leak, light sources (with the V6 part pyramid) | no new domains, hardly any new data, fold almost for free into the preview |
| **K2** | V4, V6 | silver retention, cross processing, B/W paper with split grade, dodging, toning, Sabattier, aperture stars and star filters, pinhole and zone plate, long-exposure stacking | need `print.density`, component model, spectral bands or image sequences |
| **K3** | V7 (depth, bokeh, lens lab) | flares and ghosts, anamorphic, tilt-shift | depend on phase 2 from 05 |

**Effort per block (lab / engine), rough:** S = days, M = 1–2 weeks, L = more.

| S / S | S / M | M / M | M / L | L / L |
|---|---|---|---|---|
| color filter, aging | graduated filter, light leak, multiple, toning, silver retention, cross | light sources, B/W paper, dodging, Sabattier, pinhole, stars | long exposure (camera flow), anamorphic | flares (lens lab), tilt-shift (depth) |

**Placement in 05 and 12:**
- K1 in the lab in parallel to M2–M4. In the engine as **M7 "creative blocks 1"** directly after M6. The preview folding needs the merged pass from M2 and the ¼ branch from M4.
- K2 with the development space (M5) as an expansion "darkroom" in phase 2. It replaces the item "papers, toning, expired film, cross processing" from phase 3. B/W developers and instant photo remain there.
- K3 with lenses wave 2 in phase 3, as already planned for flares.

**Operation (draft, details with M5):**
- Capture: attachment filters, multiple, long. Pinhole as lens.
- New area "Labor" (lab): process, aging, light leak.
- New area "Dunkelkammer" (darkroom) in the development space: paper, dodging, toning, Sabattier.

Each area corresponds to a role in the recipe (V1).
