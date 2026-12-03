# 02 – Film Simulation

Goal: reproduce films the way they work physically, and not just how a single example image looks.

**A film simulation is a preset** (01, §2): a chain of film plugins (exposure, halation, development, grain …) whose values come from measured data. Every value can be changed individually. Unchanged, the preset counts as "Original", otherwise as "adjusted".

> Why no LUTs? Classic film LUTs work on display-referred, already developed images. There it is lost how strongly the film was exposed, what spectral color the light had and what is in the highlights. But exactly these three things determine how a film reacts. We use LUTs only internally as a *baked acceleration* of the plugin chain (see 01, §6).

## 1. What Makes a Film Physically and Which Plugin Models It

| Property | Effect | Plugin | Data source |
|---|---|---|---|
| Spectral sensitivity per layer | color rendition, behavior under artificial light, metamerism | `film-exposure` | datasheet, measurement |
| Reciprocity behavior | long exposures, color shift | `reciprocity` | correction tables from the datasheets |
| Halation & antihalation | red halos around highlights | `halation` | night shots |
| MTF & irradiation | sharpness, microcontrast | `irradiation` | datasheet, slanted edge |
| Characteristic curves (D–log H), process, push/pull | contrast, toe/shoulder, exposure latitude, speed | `develop` | datasheet, step wedge |
| Interimage effects (DIR couplers, 4th color layer) | saturation, color separation, edge sharpness | `interimage` | fit to reference shots |
| Dye spectra & mask | color crosstalk, orange mask, print behavior | `dyes` | datasheet |
| Granularity (RMS, spectrum) | grain structure by density and layer | `grain` | datasheet, flat-field scans |
| Print / scan | final contrast, color balance, "lab look" | `print`, `scan` (own presets) | paper datasheets, lab scans |

All plugin IDs carry the prefix `nlg.op.` (e.g. `nlg.op.grain`).

## 2. The Model Step by Step

Note: docs/46-modules.md describes how the stages of the film preview hook into the shader as modules with hooks.

### 2.1 From Sensor to Spectrum (`film-exposure`)

The input is `scene.linear`: absolute XYZ, not white-balanced, plus the estimated light source E(λ).

```
1. Adapt color to reference white:     XYZ_a = CAT16(XYZ; white(E) → D65)
2. Estimate reflectance spectrum:      R(λ) = sigmoid(c₀λ² + c₁λ + c₂),   (c₀, c₁, c₂) = LUT_JH(XYZ_a / Y_white)
3. Reconstruct radiance:               L(λ) = k · E(λ) · R(λ)
```

- **Spectral upsampling** after Jakob & Hanika (2019): smooth, physically plausible spectra from three coefficients, LUT-based and therefore GPU-friendly.
- Brightness is determined relative to the scene white, which comes from the exposure metering. For values above white (light sources, highlights) the spectral shape of the brightest representable value applies, scaled linearly.
- Self-luminous, very saturated colors (LED, neon) lie outside the reflectance gamut. Implementation (lab, 24.10.2026): For each color ratio the model knows up to which brightness a reflectance can still reach it. This comes from the residual error of the upsampling table. Reachability is monotonic in brightness. Brighter colors get the spectral shape of this brightest reachable reflectance, scaled linearly. This is unambiguous and continuous. Previously the model did a refit per pixel, which gave different metamers for neighboring colors and thus jumps in the red layer. Remaining uncertainty: For deep blue and deep red lights the long-wavelength or short-wavelength part of the spectrum is not fixed by RGB.
- **Lab compensation of warm color casts** (14.11.2026, parameter `lightCorrection`, default 0.35): The scene light may be warmer than the film balance (e.g. incandescent lamp on daylight film). Then the lab brings 35 % of the cast back toward the balance. Cooler casts stay. More than 35 % would turn sky and shadows violet under mixed light. The lab (`film_exposure.light_correction`), `pack_bake.py` and the engine (`engine/src/film/pack.cpp`) compute it identically. It is stored as `lightCorrection` in `film.json`.
- **Light source:** automatically from the white balance metadata (AsShotNeutral → CCT/Duv → Planck or daylight SPD) or manually from spectral presets. The presets are daylight (D series), incandescent, halogen, fluorescent (F series), LED (several CRI levels), sodium vapor and mercury vapor. This matters because film reacts to spectra. Only a spectral model can show that daylight film turns green under fluorescent tubes and almost monochrome orange under sodium vapor.

**Runtime:** None of this is computed per pixel and wavelength. Steps 1–3 and the exposure integral (§2.2) together form a smooth function of the input color value. It is baked into a LUT at compile time and only recomputed when film, light source, filter or sensitivity values change. Measured (08, §3): The LUT must lie in the grid of the spectral model (brightness of the strongest channel × two color ratios, one 33³ table per strongest channel). An ordinary grid in chromaticity × log brightness is 15 to 35 times less accurate. This takes a few milliseconds on the GPU.

### 2.2 Exposure (`film-exposure`)

```
Hᵢ = q · (t_v / N_v²) · ∫ L(λ) · T_glass(λ) · T_filter(λ) · Sᵢ(λ) dλ        [lx·s]
```

- `Sᵢ(λ)`: spectral sensitivity of layer i (blue, green, red, for films with a 4th color layer also S₄)
- `t_v`, `N_v`: virtual exposure time and aperture (see 04, §4), `q`: lens factor (≈ 0.65, for apodization lenses the T-stop applies)
- **Anchor point:** A correctly metered 18 % gray card lands on the exposure point that corresponds to the nominal speed (ISO 5800 for color negative, ISO 2240 for reversal film, ISO 6 for B/W). So "+2 EV" is a true overexposure of the film. The datasheet curves are given in log lx·s and can be used directly.
- **Spectral path:** If a wavelength-dependent optics block is active (color aberrations, 03 §6), the scene light arrives as spectral bands. The exposure then sums directly `Hᵢ = Σ_k S'ᵢ(λ_k) · Δλ · L_k`, without LUT and without renewed upsampling. The compiler merges both steps into one pass.

### 2.3 Effects During Exposure (slot EXPOSURE: `halation`, `irradiation`, `reciprocity`)

- **Halation:** Light penetrates the emulsion, is reflected at the back of the film base and exposes the layers again from behind. It hits the red-sensitive layer most strongly because it lies at the bottom. That is where the red-orange halo comes from.
  ```
  Hᵢ ← Hᵢ + hᵢ · (K_halo ⊛ H_through)
  ```
  `K_halo` is a ring-shaped diffuse kernel. Its radius follows from base thickness and format (µm on the film → px). Without antihalation the light returns after total reflection at the back of the base at a distance ≈ 2 · thickness · tan 42° (≈ 230 µm for a 125 µm base). In the lab the kernel is for now a mixture of two Gaussian kernels. The ring shape and the strengths come from measurements on night shots. It holds h_red ≫ h_green > h_blue ≈ 0. Each film has its own antihalation (gray base, rem-jet layer for cinema film). The presets **Kino Nacht … Glühen** (one per night level, ID `…-halo`, formerly "Kinema … T Halo") inherit from the respective Kino Nacht level and only have different halation values: cinema film without rem-jet layer, strong halation.
- **Irradiation:** Light scattering in the emulsion, modeled as a small PSF per layer. The red layer at the bottom is the blurriest because the light has crossed the most layers there. This matches the MTF curves of the datasheets.
- **Reciprocity failure:** Beyond a threshold time the effectiveness of the exposure drops, differently strongly per layer. This produces color casts in long exposures. Implementation (lab, 24.10.2026):
  - The datasheet's correction table (time t_k → correction c_k in stops over the aperture) yields a failure function over the **illuminance**: f(E_k) = c_k with E_k = 2^c_k · H_graycard / t_k.
  - Each pixel gets the error of its own illuminance E = H/t. Shadows lose more than highlights in long exposures, the contrast rises (which is why manufacturers recommend shorter development there).
  - The datasheet curves were measured at a fixed sensitometer time and already contain its error. Only f(H/t) − f(H/t_ref) is applied (t_ref per datasheet, otherwise 1/100 s).
  - The model converts filter recommendations into layer values. A filter of density d lowers the correction of the layers it attenuates by d/log₁₀2 stops (e.g. 12.5M at 32 s: green loses 0.42 stops less than red and blue).
  - Beyond the longest table time the last slope is continued (estimate). Films without manufacturer values (the manufacturer A color negatives only state "no correction up to 1 s") do not get the plugin.
- **Multiple exposure, light leak, edge printing:** see 01, §4.

### 2.4 Development (`develop`, `interimage`: `film.exposure` → `film.density`)

- **Gradation curves:** `Dᵢ = Cᵢ(log₁₀ Hᵢ)` per layer fitted as a monotone spline, with toe, linear part (gamma), shoulder, D_min and D_max.
- **Caution with datasheet curves:** They show integral densities under gray exposure, the interimage effects are already contained in them. The model therefore separates "analytic" layer curves (`develop`) from the coupler matrix (`interimage`). Both are fitted together so that gray steps reproduce the datasheet curves and color patches reproduce the reference shots.
- **DIR couplers** (Development Inhibitor Releasing): When a layer is developed, inhibitors are released. They diffuse into the neighboring layers and laterally.
  ```
  I_j          = G_σ ⊛ D_j                          lateral diffusion (σ: a few to a few tens of µm)
  log Hᵢ,eff   = log Hᵢ − Σ_j M_ij · I_j             inhibition, matrix M from the fit
  ```
  It is solved with one to two fixed-point iterations. The compiler merges `develop` and `interimage` into one step for this. A single mechanism explains several effects: higher color saturation and purity, edge sharpness (MTF above 100 % at low frequencies, as in the datasheets) and colored adjacency effects.
- **4th color layer** (models: Blass 400 and Grün 400): an additional blue-green-sensitive layer without its own image dye that inhibits the red layer via interimage effects. It provides the more natural rendition under fluorescent light and the typical greens of these films. In the model it is a fourth sensitivity S₄ that only acts as a donor in M.
- **Push/pull:** The development time changes gamma, speed, fog and grain. Implementation (lab, 24.10.2026): one table per film with speed gain (log H), contrast factor and fog change per layer and push level, interpolated for intermediate values.
  - **Fitted from datasheet curves**, in dye amounts: Warm 800 (EI 1600/3200, residual ≤ 0.03 D RMS), S/W neutral 400 and S/W warm 100/400 (curves of different development times plus push times from the manufacturer tables, residual ≤ 0.02 D RMS).
  - **Default tables per film type:** color negative = channel mean of Warm 800, black-and-white = S/W neutral 400. Reversal film estimated for now (0.25 log H ≈ 0.8 stops of speed per push level, contrast unchanged).
  - Most important finding: Push gives color negative only little real speed (Warm 800: +0.13 log H ≈ ⅖ stop at push 1, +0.17 at push 2), but +19 % and +29 % contrast respectively. Pull levels are estimated for color negative for lack of curves.
- **Contrast control of development:** Factor on the density above fog, like a longer or shorter development (N+1/N−1 in the Zone System). Shadows stay, midtones and highlights become denser. Scanner and projection calibrate to the film's **standard processing** (no push, contrast 1, reciprocity of the sensitometer time). So development settings and capture conditions remain visible in the image and are not normalized away.
- **Cross processing** (slide film in the negative process) and **aging** (expired film: more fog, less speed per layer) come in wave 3 and are modeled empirically.

### 2.5 Dyes (`dyes`)

```
T(λ) = 10^−( Σ_k D_k · ε_k(λ) + D_base(λ) )
```

- `ε_k` is the spectral density of the cyan, magenta and yellow dyes from the datasheet, including the unwanted side absorptions. Realistic color crosstalk arises automatically.
- For color negative, mask couplers and base give the orange mask, contained in `D_base` and, depending on color, in `ε`.
- For black-and-white the image is silver, spectrally nearly neutral.

### 2.6 Grain (`grain`)

**Physics:** Silver halide crystals have different sizes. A crystal becomes developable when enough photons have hit it, and developed crystals become dye clouds. It follows that grain depends on density, layer and exposure.

- **Sublayers:** Each color layer consists of 2–3 sublayers (sensitive/coarse, medium, insensitive/fine). With little light only the coarse crystals develop. Underexposed areas therefore show coarser grain (for the negative, the shadows of the positive). The model reproduces these sublayers.
- **Final rendering:** stochastic Boolean model after Newson, Delon & Galerne (2017). The grains are randomly distributed discs with a size distribution and are filtered onto the output pixel via Monte Carlo. The result is resolution-independent, without pattern repetitions and has the same statistics at every export size.
- **Preview:** precomputed grain texture banks per film, layer and density level. They are laid with random offset and random rotation and blended by local density.
- **Position in the process:** in `film.density`, per layer, before print and scan. The print curve then distributes the grain correctly over highlights and shadows automatically.
- **Format:** The same grain is much finer relative to the image on 6×7 than on 35 mm. The frame geometry (mm per px) takes care of that.
- **Calibration:**
  ```
  σ_D (D = 1.0; measuring aperture 48 µm) from the datasheet
  → Selwyn: σ · √A = constant
  → σ for the pixel area in the virtual format
  ```
  In addition come noise power spectra (NPS) from flat-field scans at several densities.
- **Reproducibility:** Seed per photo, counter-based RNG on image coordinates.
- **Prerequisite:** Digital noise must be removed beforehand (see 04, §3), otherwise "noise plus grain" arises.

### 2.7 Print, Scan, Projection (slot PRINT/SCAN: own presets via `print` and `scan`)

Every film simulation refers to a default output preset. The user can change it freely.

**A – Optical print** (presets "Abzug Glanz", "Abzug Seidenmatt", "Cinema Print"):
```
Printing light E_K(λ) · filtration F_CMY(λ) · T_negative(λ)
  → paper exposure (S_paper) → paper curves → paper dyes → reflection under D50
```
- Filtration in CC units (cyan/magenta/yellow) as on the color enlarger, exposure in stops.
- **Lab automatic "integration to gray":** Like a minilab printer it sets the filtration so that the image becomes neutral on average. It also produces the typical errors, such as a magenta cast with a large green meadow. Alternatives are a fixed filtration (cinema print style with fixed "highlights") and manual adjustment.
- Paper D_min gives the paper white, D_max limits the shadows. This produces the typical print contrast.
- **Cinema Print** (formerly "Kinema Print", German "Kinokopie", ID `nlg.print.cinema`, implemented, lab 24.10.2026, internal model: DS-13): printing light incandescent 3200 K, layer sensitivities and Status A curves of the print film, its dyes and base (from "visual neutral − sum of the dyes"). The light determination follows the **LAD method** of the cinema labs. The model prints the gray card of the negative to a visual neutral gray of density 1.0 under xenon projection light. Printing light points (1 point = 0.025 log H) shift each color. The model views the print with the projection under xenon light (≈ daylight 6000 K). Result: the typical print look with deep black, slightly warm highlights and a narrow exposure series. Not yet modeled: sharpness and grain of the print film.
- **Abzug Glanz / Abzug Seidenmatt** (implemented, lab and app 02.11.2026, internal model: color print paper, datasheet DS-21): `nlg.op.paper-color` computes like the cinema print with the layer sensitivities, Status A characteristics (reflection) and dyes of the paper. Then `nlg.op.reflection` views the print under D50 with paper white and surface reflection (gloss 0.4 %, satin matte 1 %). Light determination: The gray card of the negative again becomes a neutral with 18 % reflectance (0.74 D). The model **estimates** two items, because the datasheet says nothing about them. These are the target of the light determination and the spectrum of the paper white (flat plus dye fog from D-min of the characteristics, without optical brighteners). The integration to gray and the CC filtration of the enlarger are still missing. The printing light points take over the filtration.

**B – Virtual scanner** (presets "Neutral-Scan", "Labor-Scan Brillant", "Labor-Scan Natürlich"):
```
Scanner light · T_negative(λ) → scanner sensor RGB → log → inversion & mask removal → lab curves & automatic
```
- **Neutral-Scan:** linear, documented inversion. This is reference A, true to the datasheet.
- **Scan look per film** (implemented 8.11.2026): The Neutral-Scan removes the contrast and gray balance of each film at the gray card. Without an addition the color negatives therefore looked almost the same (ΔE2000 on average: Orange 400 ↔ Warm 800 0.6, Grün 200 ↔ Grün 400 1.0, Blass 400 ↔ Grün 400 2.6). Every film preset therefore carries a block `scanLook` with the typical lab scan of its model:
  - `saturation`: matrix on the reconstructed exposure e around the gray card, M = s·I + (1 − s)·1·wᵀ with w = (0.25, 0.5, 0.25). Gray stays gray. It acts like the interimage effects that are otherwise missing in the model.
  - `contrast`: factor on the slope at the gray card (γ / factor).
  - `tint` {c, m, y}: base tone in CC, added color (shifts D_gray per channel).
  - Lab: `nlg.op.scan` parameter `look`, set from the film preset in `pipeline.build`. Pack: `pairs.json` carries adjusted `dGray`/`gamma` and `eMatrix`. The engine applies `eMatrix` when baking (`Pack::bake`, parity with `pack_bake`).
  - Values: as of 8.11.2026 (Warm 200/400/800, Orange 200/400, Satt 100, Blass 400, Grün 200/400, Kino Tag 200 and earlier Kino Nacht 500T). Since 14.11.2026 each family has a `scan` block at the reference speed in `FAMILIES` (`lab/tools/build_film.py`), e.g. Warm saturation 1.0 / contrast 0.97 / m12 y10, Orange 1.2 / 1.1 / m7 y18, Satt 1.6 / 1.2 / m3 y3, Blass 0.7 / 0.85 / c5 m−7 y3. `speed_variant()` raises saturation by 6 % and contrast by 3 % per stop (saturation/contrast/tone).
  - Result (color chart D55, without grain): every color negative pair ΔE2000 ≥ 3.0 on average, Blass 400 ↔ Grün 400 7.3. Estimated from the known character of the models, not measured. Lab scans of real rolls (reference B) are to replace the values later.
  - **Neon (21.11.2026):** Artistic look in the style of 80s synthwave (violet shadows, pink highlights, magenta-blue base tone, strong red halation, magenta bloom), strong both at night and by day. Color negative, reference speed 400, levels 100 to 800 via `speed_variant()`. Values: γ 0.7, grain 1.2, `tilt` (0.96, 0.94, 1.08), scan look saturation 1.15 / contrast 1.1 / c8 m14 y−16. Halation R/G/B 0.06 / 0.012 / 0.002 instead of 0.02 / 0.006 / 0.0005.
    - Factory control defaults: split toning shadows 250° strength 0.7, highlights 315° strength 0.5. Matte 0.6. Bloom 0.15 (otherwise 0.05) with bloom tint 0.6 at 310°.
    - New optional family fields in `FAMILIES` (`lab/tools/build_film.py`): `halation` (halation R, G, B) and `lens` (factory settings of the app controls, names as in `engine/src/film/film_settings_fields.h`). `LENS` now also contains `bloom` 0.05 and `bloomNeutral` 1.0, so that newly generated films match the bloom defaults of the other films.
    - Selection from four drafts in the lab comparison (two night photos parking lot, church at night, selfie under a lamp, branch by day, indoor at the window). The first draft with saturation 1.5 pushed artificial light toward orange-red.
    - Name and classification in docs/06. Preset bar: after Blau, before Kino Nacht (`FAMILY_ORDER` in `lab/nlglab/pack.py`).
  - **Light cast** (implemented 20.11.2026): `saturation` and `contrast` also amplify the fixed light cast in the reconstructed exposure e. Satt 400 (saturation 1.6, contrast 1.2) turned deep blue under cool light (gray card at 7500 K b* −26). When baking, an offset Δ is therefore added to e: Δ = k·c − contrast·M·c with k = 1.0 (`CAST_KEEP`, in the engine `kScanCastKeep`). c is log10 of the white per layer (layer sensitivity × light source × `lightCorrection`, without filter) minus its weighted mean (w = 0.25/0.5/0.25). The cast thus stays as strong as in the Neutral-Scan instead of being amplified by the look. Δ is only computed for a cool cast (c blue > c red). Warm casts (artificial light) stay amplified as before, matching `lightCorrection`. Afterwards Δ is made brightness-neutral by Rec. 709 luma (Δ −= luma·Δ).
  - Location: `look_cast_delta` in `lab/nlglab/plugins/scan.py` (also in `scan.invert`), `lab/nlglab/pack_bake.py` and `Pack::bake` in the engine (adds Δ to every `b_lut` entry after the look matrix, parity with `pack_bake`). `pairs.json` carries the field `lookContrast` for this (only if ≠ 1). Pack re-exported and signed. Test: `lab/tests/test_look_cast.py`.
  - Result Satt 400, gray card b*: 6500 K −15.1 → −4.4, 7500 K −26.0 → −8.4, 9000 K −36.1 → −12.6, 5500 K and 3200 K unchanged. Brightness at most about 1 L. Warm ≤ 0.5 b*, Blau and Kino unchanged.
- **Lab scans** in the style of the two widespread minilab scanner families. Their automatics are proprietary. We measure them empirically: a lab partner scans the same negatives on both device types. We assign the final descriptive names after the measurement (06). For many users this is "the" look of a film (reference B).

- **Hue preservation** (implemented 18.11.2026, Neutral-Scan and scan presets): For very saturated colors the logistic output curve per channel compresses only the brightest channel into the shoulder. Under red stage light, reds therefore tipped to orange, pink or white even though the film stage keeps the channel ratio. The model therefore blends the channel-wise output with a ratio-preserving one. The brightest channel follows the curve. The others keep their ratio to it, raised to γ (slope of the curve at the gray card). Weight = `hueKeep` · smoothstep of the purity 1 − min/max between 0.75 and 0.9 (initially 0.85 to 0.95, widened on 22.11.2026, see 45, "Fenster erweitert"). Skin and wood under artificial light (around 0.8) stay practically unchanged, gray exactly. Parameter `hueKeep` (0 to 1, default 1) per output preset. If it is missing in the pack, 1.0 applies. Blends between channel-wise and hue-preserving tone curves are a known principle (e.g. ACES 2, AgX), the implementation is our own (`lab/nlglab/hue.py`, `keep_hue` in `film_common.glsl`). For scans the purity is measured without the look's spread (saturation s > 1), see 45 ("Reinheit ohne Look", 22.11.2026). For the neutral output see 45, §2.4.

**C – Slide:** Projection or light table: `T_slide(λ) · light source → XYZ`. Slides have a very high density range, so an HDR output (Ultra HDR) "like on the light table" is optionally possible.

### 2.8 Viewing & Output

- XYZ under the viewing light → chromatic adaptation to the display white (CAT16) → Display P3 (default) or sRGB → hue-preserving gamut mapping (e.g. in Oklab) → encoding.
- Paper white is placed on display white by default. Optionally there is "paper visible".

### 2.9 Black-and-White

- The sensitivity is panchromatic. Color filters in front of the lens therefore act spectrally correctly. A red filter, for instance, darkens the blue sky. Filters are named by effect (yellow, orange, red, green), not by manufacturer numbers.
- Developer variants (fine-grain or acutance) as presets for `develop` and `grain`, only where manufacturer data exists (wave 3).
- Paper grade (00–5 via multigrade filtration), paper tone (warm, neutral, cool) and toning (selenium, sepia) in wave 3.

## 3. Where Exactness Ends

- **Spectra from three channels are estimated.** Metamerism, i.e. colors that look the same to the smartphone and different to the film, can only be reproduced approximately. Critical cases (foliage, skin, LEDs, textiles with optical brighteners) are validated separately.
- **"The" real film is itself not a fixed quantity.** Batch, storage, development and scan vary. The goal is therefore to lie within the spread of real rolls (§8).
- **Lab automatics are proprietary** and can only be reproduced empirically.
- **Discontinued films** are reconstructions and are labeled as such.
- **Smartphone limits:** Dynamic range and noise limit extreme cases, such as very strong virtual overexposure of shadows. The remedy is multi-frame raw (04, §3).

## 4. Data Acquisition per Film

The result of the data acquisition is the **values of a preset**.

1. **Datasheets:** including archived versions for discontinued films. The curves are digitized twice independently, the deviation is stored as uncertainty. The provenance is documented in the internal lab database, not in the shipped preset (06).
2. **Reference campaign:**
   - Subjects: ColorChecker Classic (24) and Digital SG (140 patches), gray wedge, skin tones of different skin types (with consent), foliage, sky, artificial light (incandescent, fluorescent, LED, sodium vapor), night scenes with point lights (for halation), slanted-edge chart (for MTF), uniform areas (for grain).
   - Exposure series: −3 … +4 EV for negative film, −2 … +2 EV for slides, each in 1/2 or 1/3 steps.
   - Analog camera with a known lens and smartphones (raw) from the same tripod position under the same light.
   - At least 2 rolls from 2 batches per film, developed in the same lab with documented process control. A transmission step wedge is exposed along.
3. **Measurement:** Densitometer (Status M for negative, Status A for slide and paper) for the curves. A linear, calibrated camera scan (fixed light, fixed exposure, no automatic) serves as reference A, lab scans on both minilab types as reference B.
4. **Fit:** Layer curves, coupler matrix, fine correction of the sensitivities (within the datasheet tolerance), grain parameters and halation. ΔE2000 and gradation errors are minimized, regularized toward the datasheet values.
5. **Release** via the quality gates (§8).
6. **Discontinued films:** Datasheets, remaining stock (measure and subtract aging fog) and archive scans. In the app they are labeled "reconstruction".

## 5. Film Catalog

Names follow our own naming system (06). The column "Model" is internal only and does not appear in the app, presets, packs or marketing. Since 12.11.2026 the data of all films comes from our own model (see "Own film model"). The IDs only designate the model whose character is reproduced according to our own description. Since 14.11.2026 every family exists in the four levels 100 / 200 / 400 / 800 (status in the lab). The waves below are the historical planning.

### Wave 1: Launch

The selection covers every engine path: color negative, slide, black-and-white and the 4th color layer.

*Note:* The names in these tables are the state of 24.10.2026. They are historical. Since 23.11.2026 all films have purely descriptive names and since 24.11.2026 also descriptive IDs (section "Film presets" below and docs/06 §2): formerly Sienna → Warm, Karneol → Orange, Cadmia → Satt, Kaolin → Hell, Celadon → Blass, Jade → Grün, Viridian (later Malachit) → Blaugrün, Lapis → Blau, Argent → S/W kühl, Graphit → S/W neutral, Onyx → S/W warm, Kinema 250D and 500T → Kino Tag and Kino Nacht.

| Name | Model (internal) | Type | What must be right |
|---|---|---|---|
| **Warm 400** | DS-01 | color negative | moderate saturation, natural skin tones, very large overexposure latitude, soft roll-off of the highlights, fine grain for ISO 400 |
| **Satt 100** | DS-04 | color negative | high saturation, strong reds and blues, extremely fine grain, less skin-friendly, smaller latitude than Warm |
| **Orange 200** | DS-05 | color negative | warm, golden base tone, consumer contrast, visible grain |
| **S/W neutral 400** | DS-07 | B/W | distinctive classic grain, rich midtones, forgiving when pushed |
| **Blaugrün 100** | DS-17 | slide | extreme saturation (green, blue), high contrast, deep shadows, very narrow latitude, clear reciprocity failure |
| **Hell 100** | DS-19 | slide | neutral, moderate saturation, fine grain, good long-exposure behavior |
| **Blass 400** | DS-14 (discontinued 2021) | color negative | pastel, airy, blue-green greens, 4th color layer, benefits from overexposure |
| **S/W kühl 100** | DS-20 | B/W | extremely fine grain, high sharpness, per manufacturer up to approx. 2 min without reciprocity correction |

### Wave 2

| Name | Model (internal) | Type | Special feature |
|---|---|---|---|
| Warm 200 / 800 | DS-02 / 800 | color negative | complete the Warm family |
| Orange 400 | DS-06 | color negative | strong, warm, more grain |
| Blau 100 | DS-10 | slide | neutral-cool, clean white, very fine grain |
| S/W warm 100 / 400 | DS-08 / DS-09 | B/W, tabular grain | fine grain, different curve shape from S/W neutral |
| Kino Nacht 400 + Cinema Print | DS-11 + DS-13 | cinema | tungsten-sensitized, huge range. The cinema look only comes with the print film |
| Kino Nacht 400 Halo | DS-11 without rem-jet layer | derived preset | strong red halation around light sources |
| Kino Tag 200 | DS-12 | cinema | daylight counterpart |
| Grün 400 | DS-15 | color negative, 4th layer | cool greenish shadows, strong greens |
| Grün 200 | DS-16 / 200 | color negative | consumer character of the Grün family |

### Wave 3: Reconstructions & Special Processes

| Name | Model (internal) | Note |
|---|---|---|
| Rubra 64 | V-01 | dyes only form during development, own model. Discontinued, last development 2010 |
| Velin 250 | V-03 (cinema) | flat, muted saturation. Discontinued |
| Carbon 400 | V-02 | B/W. Discontinued |
| Instant photo (name open) | instant film | own process model |
| Cross processing, expired film | – | empirical |
| B/W developers, papers, toning | – | see §2.9 |

### Status in the Lab (14.11.2026)

13 families in four speeds each (100, 200, 400, 800) plus four halo variants of the night family ("Glühen"): together 56 film presets (since 21.11.2026 with Neon: 14 families, 60 film presets). **Names since 23.11.2026, IDs since 24.11.2026:** All films carry purely descriptive names (pack name English / display German): Warm / Warm, Orange / Orange, Saturated / Satt, Cinema Day / Kino Tag, Bright / Hell, Pale / Blass, Green / Grün, Teal / Blaugrün, Blue / Blau, Neon / Neon, Cinema Night / Kino Nacht, halo variant "Cinema Night 800 Glow" / "Kino Nacht 800 Glühen", B&W Cool / S/W kühl, B&W Neutral / S/W neutral, B&W Warm / S/W warm. The IDs are descriptive (`warm400`, `cinemaday400`, `cinemanight800-halo`, `teal100`, `bwneutral400` etc.). The output is called "Cinema Print" (`nlg.print.cinema`). The mapping to the earlier fantasy names and IDs is in docs/06 §2. `index.json` and `film.json` carry the English names. `FilmNames.kt` (core/presets) translates family and name when loading the `FilmLibrary`. `Film.packName` stays English and goes into the photo metadata. Reason: docs/06 §3. The names in the paragraphs below partly come from older states (12 and 14.11.2026). The new ones apply now. Dropped are Warm 200 (formerly Sienna 160), Kino Tag 200 (formerly Kinema 250D), Kino Nacht 400 and Kino Nacht 400 Halo (formerly Kinema 500T) and Blaugrün 100 (formerly Viridian 50). Orange has the ID `orange…` (formerly `amber`, then `karneol`). When the app reads old IDs in recipes, presets, film rolls and settings, it redirects them (`core/presets/.../FilmIds.kt`): `sienna160` → `warm200`, `amber200` → `orange200`, `amber400` → `orange400`, `kinema250d` → `cinemaday200`, `kinema500t` → `cinemanight400`, `kinema500t-halo` → `cinemanight400-halo`, `viridian50` → `teal100`. Likewise all other old IDs (docs/06 §2). The family logic (`FilmFamilies.kt`) works as follows. The family comes from the pack (`family` in `index.json`), e.g. "Kino Nacht 200" → "Kino Nacht". The representative in the preset bar is the 400.

Each family has a character at its reference speed (`FAMILIES` in `build_film.py`). We tuned it by eye with the user so that the families clearly differ in coloring: Warm (`warm`) warm, rosy skin tone. Orange (`orange`) golden orange. Satt (`saturated`) rich and luminous. Kino Tag (`cinemaday`) muted, olive-golden. Hell (`bright`) bright, pure, airy. Blass (`pale`) pale gray-green, pastel. Grün (`green`) greenish midtones. Blaugrün (`teal`) rich teal. Blau (`blue`) clear and blue. Neon (`neon`) violet-pink. Kino Nacht (`cinemanight`) tungsten film, cold in daylight. S/W kühl (`bwcool`) cool silvery. S/W neutral (`bwneutral`) neutral, grainy. S/W warm (`bwwarm`) warm black (image tone via `scanLook` tint). `speed_variant()` derives the other levels with its own rules of thumb: per stop higher, softer toe, slightly more contrast and scan saturation (reversal film: slightly flatter and less saturated). Grain and blur follow the speed.

As of 12.11.2026: All presets come from our own model `lab/tools/build_film.py` (version 0.4.0, `dataStatus: estimate`). Our own model replaces the earlier datasheet stage (24.10.2026, with test reports against datasheet curves). The earlier stage is removed from the repo:

| Group | Presets |
|---|---|
| Color negative | Warm, Orange, Satt, Blass, Grün, Neon, each 100 / 200 / 400 / 800 |
| Slide | Blaugrün, Hell, Blau, each 100 / 200 / 400 / 800 |
| Black-and-white | S/W kühl, S/W neutral, S/W warm, each 100 / 200 / 400 / 800 |
| Cinema | Kino Tag (100 … 800), Kino Nacht (100 … 800), plus one Glühen variant per night level (e.g. Kino Nacht 400 Glühen). Output Cinema Print (German Kinokopie, formerly "Kinema Print") |

Open in wave 2: nothing. Open data questions: interimage effects (reference shots), halation strengths (night shots), grain (own rule of thumb). For Blau 100 (ID `blue100`) the deepest shadows are slightly greenish (a* −2.2). Slides have somewhat lighter blacks than before.

#### Own Film Model (12.11.2026)

All films (12.11.2026: 19, since 14.11.2026: 56) and the outputs Cinema Print, Abzug Glanz and Abzug Seidenmatt arise from our own parametric model, `lab/tools/build_film.py` (formerly prototype `build_film_param.py`). Datasheet curves are no longer used.

- **Shapes:** Layer sensitivities as skewed Gaussian curves. Negative characteristics as a line with soft toe and shoulder (softplus). Reversal film as a falling S-curve with a steeper shadow side (value `shadow`). Dyes as Gaussian curves with adjustable side absorption. Simplified orange mask.
- **Tables:** own push and reciprocity tables per film (`data/film/<id>/push.csv`, `reciprocity.csv`). Grain and sharpness by our own rule of thumb.
- **Gray card:** per ISO standard (`logHRef` empty). The gray balance of the reversal films is set by our own chain on our own gray scene.
- **Character:** per our own description and visual tuning with the user (four rounds of before/after on 12.11.2026). The tuning was by eye on the character, not on images from datasheet data.
- **Provenance:** every data folder carries a `PROVENANCE.yaml` with "own approximation" ("eigene Näherung"). IDs unchanged (`nlg.film.<id>`), presets 0.4.0, outputs 0.2.0.
- **`printLook`:** Film presets can carry `printLook` (printing light points per layer), analogous to `scanLook`. The print plugin has the value `lookPoints` for it. It is added to the light determination (LAD) and thus ends up in the pack in the value `printOffset` per film × output. Used by Kino Tag (red −4), Kino Nacht (blue +2) and the Kino Nacht Glühen variants (red −1, blue +3).
- **Kino Nacht and Glühen (halo):** tilted characteristics (blue flatter). Consequence: cooler shadows, yellower highlights.
- **Packs:** regenerated and signed with `nlglab pack-export` (as of 12.11.2026: 19 films, 9 outputs, 148 pairs, since 14.11.2026 56 films).

## 6. Preset Format (Example Warm 400, ID `warm400`)

```yaml
# presets/warm400.yaml. Values in <> come from our own model (tools/build_film.py).
# Shipped presets contain no original names (see 06).
preset: nlg.film.warm400
version: 1.3.0
kind: film
name: "Warm 400"
type: color-negative
format: { default: "135", available: ["135", "120-6x6", "120-6x7"] }
defaults: { output: nlg.scan.neutral }

chain:
  - plugin: nlg.op.film-exposure@^2
    group: color
    values:
      isoSpeed: 400
      balance: { type: daylight, cctK: 5500 }
      sensitivities: { blue: asset:data/spectra/blue.csv, green: asset:data/spectra/green.csv,
                       red: asset:data/spectra/red.csv }

  - plugin: nlg.op.reciprocity@^1
    group: exposure
    values: { enabled: true, table: asset:data/reciprocity.csv }

  - plugin: nlg.op.halation@^1
    group: halation
    values: { strength: [<r>, <g>, <b>], radiusUm: <…>, antiHalation: grey-base }

  - plugin: nlg.op.irradiation@^1
    group: sharpness
    values: { psfSigmaUm: [<r>, <g>, <b>], mtf: asset:data/mtf.csv }

  - plugin: nlg.op.develop@^2
    group: color
    values:
      pushPull: 0
      contrast: 1.0                       # factor on the gamma of all layers
      curves: { red: asset:data/curves/red.csv, green: asset:data/curves/green.csv,
                blue: asset:data/curves/blue.csv }
      pushTable: asset:data/film/warm400/push.csv   # per level and layer: log-H gain, contrast, fog

  - plugin: nlg.op.interimage@^1
    group: color
    values: { strength: 1.0, matrix: [[<…>, <…>, <…>], [<…>, <…>, <…>], [<…>, <…>, <…>]], diffusionUm: <…> }

  - plugin: nlg.op.dyes@^1
    group: color
    values: { cyan: asset:data/dyes/c.csv, magenta: asset:data/dyes/m.csv,
              yellow: asset:data/dyes/y.csv, base: asset:data/dyes/dmin.csv }

  - plugin: nlg.op.grain@^2
    group: grain
    values:
      strength: 1.0
      sizeFactor: 1.0
      model: boolean-v1
      rmsGranularity: <…>
      layers: asset:data/grain/layers.yaml   # sublayers, size distributions, NPS
```

A derived preset only overrides what differs:

```yaml
preset: nlg.film.cinemanight400-halo
base: nlg.film.cinemanight400@^1
name: "Kino Nacht 400 Glühen"
overrides:
  halation: { strength: [<r>, <g>, <b>], antiHalation: none }
```

### Controls per Plugin

Every value can be changed. The UI shows few **basic controls** per plugin, all further values in **expert mode** (01, §2).

| Plugin | Basic controls | Expert values |
|---|---|---|
| `film-exposure` | color balance (daylight/tungsten) | sensitivity spectra per layer |
| `reciprocity` | on/off | correction table |
| `halation` | strength, radius | strength per layer, antihalation, kernel shape |
| `irradiation` | sharpness | PSF per layer, MTF |
| `develop` | push/pull, contrast | curves per layer, push data |
| `interimage` | color separation | coupler matrix, diffusion |
| `dyes` | – | dye spectra, mask |
| `grain` | strength, size | sublayers, size distributions |
| `print` / `scan` | filtration (CC), exposure, automatic | paper or scanner data |

**Mixing:** Whole groups can be taken from another preset, e.g. "color from Warm 400, grain from S/W neutral 400" (01, §2).

## 7. Checks When Changing Values

Because every value can be changed, the engine checks combinations for physical plausibility. It forbids nothing but warns:
- Curves must stay monotone. Editors enforce this.
- Spectra are limited to their valid range (380–780 nm, non-negative).
- For mixed groups the schema checks compatibility, e.g. B/W grain (one layer) on a color film (three layers).
- A grain group from another preset keeps the layer structure (`monochrome`) and the process (`process`: negative or reversal) of the film's own preset. The donor gives the other grain values. In the pack (app), the grain of a donor with the other process gets the D-max per layer of the own film, split for the own process. The grain masses are scaled so that the analytic grain variance at D = 1 stays that of the donor. The lab calibrates the masses by simulation, so the pack masses can differ by some percent (up to approx. 8 %, RMS approx. 4 %). For a donor with the same process, the pack keeps the D-max and the masses of the donor.
- A notice for values far outside the measured range of all presets ("No real film behaves like this").

## 8. Quality Gates

**Definition of "authentic":** We measure against two references. Reference A is the neutral scan or the datasheet, reference B the lab scan. The gates apply to the **unchanged preset**.

| Criterion | Gate (starting values, to be adjusted after the first campaign) |
|---|---|
| Color | ΔE2000(simulation, mean of the rolls) ≤ ΔE2000(roll A, roll B): **the simulation is as close to the film as two real rolls are to each other**. Additionally absolute: mean ≤ 2.5, 95th percentile ≤ 5. Skin tones are evaluated separately. |
| Gradation | gray wedge −3 … +4 EV: \|ΔD\| ≤ 0.05 per channel in the usable range |
| Grain | RMS per density level ±10 %, NPS shape numerically and visually |
| Sharpness | MTF50 ±10 % |
| Halation | radius and color in the profile section against night shots |
| Blind test | ≥ 30 people with analog experience see pairs of real and simulated. Target: hit rate ≤ 60 % |

The results are published per film as an **authenticity report**, with measured values and comparison images. This builds trust and is marketing at the same time. The report does not name the model. It is described only by type, e.g. "professional portrait color negative film, ISO 400" (06).

## 9. Literature & References

- W. Jakob, J. Hanika (2019): *A Low-Dimensional Function Space for Efficient Spectral Upsampling.* Eurographics.
- A. Newson, J. Delon, B. Galerne (2017): *A Stochastic Film Grain Model for Resolution-Independent Rendering.* Computer Graphics Forum.
- E. Giorgianni, T. Madden: *Digital Color Management – Encoding Solutions* (densitometry, printing density, film in the digital workflow).
- R. W. G. Hunt: *The Reproduction of Colour* (fundamentals of color photography).
- T. H. James (ed.): *The Theory of the Photographic Process* (grain, development, interimage effects).
- agx-emulsion (A. Volpato, open source): spectral film simulation in Python. Good reference for the model structure. No code was taken over (36).
- Standards: ISO 5800 / ISO 2240 / ISO 6 (speed), ISO 5-3 (densitometry, Status A/M).
