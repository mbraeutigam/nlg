# 45 – Standard Film

Basis: docs/27 (preset strength), docs/08 §4 (film preview as a single shader pass), docs/02 (film simulation), docs/12 §5 (preset packs).

## 1. Idea

The film "Standard" (id `standard`, preset `lab/presets/film/standard.yaml`, `nlg.film.standard`) is the app's default film (`ViewfinderController.DEFAULT_FILM`, previously `warm400`).

- It has no color simulation, but all physical film effects at default values.
- The strength control at 0 % (docs/27) is not enough for this, because it also switches off grain and halation (docs/27 §2).
- Anyone who has already chosen a film keeps it. The default film applies only when there is no stored choice.
- In the preset bar, "Standard" comes first (`FilmFamilies.COLOR_ORDER`).

## 2. Color path

The film has a clean neutral path. It does not use a film preset with "as neutral as possible" dyes.

### 2.1 Exposure

- The three layers receive exposure with the standard spectral values x̄, ȳ, z̄. The option `sensitivityModel: cie1931` in the plugin `nlg.op.film-exposure` sets this.
- It is the same approximation of the standard spectral values that the lab already uses (`spectral.cmfs`). It is not a new data source.
- As for all films, the normalization applies to the reference light D55 (daylight film, 5500 K). White under D55 exposes all layers equally.
- `lightCorrection: 0` means no laboratory compensation of warm light casts. The output does the white balance.

### 2.2 Gradation

- All three layers have the same curve: the green curve of Warm 400 (`data/film/warm400/curve_green.csv`). Grain and adjacency effects therefore behave as with a 400-speed film.
- The push table is the table of Warm 400. In Warm 400 it is already identical for all layers.

### 2.3 No dyes

The film has no `nlg.op.dyes`. The pack contains no `dyes.bin` and no `base.bin` for it.

### 2.4 Output "Neutral"

Preset `nlg.view.farbtreu`, plugin `nlg.op.neutral-view`, output kind `neutral`. The short name is `farbtreu` because `neutral` is already taken by the neutral scan.

Per pixel:

1. Density per layer.
2. Back to log H via the curve. This is the inverse of the curve that applies under standard processing. Flat parts such as fog and shoulder have no inverse. The calculation clamps them there.
3. Relative exposure: 0.18 · 10^(log H − log H_gray).
4. Multiply by the XYZ white of the reference light. The result is the XYZ of the scene.
5. CAT16 from the white of the scene light to D65, then linear sRGB.
6. Brightness and warmth.
7. Apply the neutral tone curve f(c) = a · c^γ / (1 + a · c^γ) with c = value / 0.18, a = g / (1 − g), g = `midGrey` = 0.18 and γ = `toneContrast`. Mid gray stays mid gray.

With γ = 1, the tone curve is the same as for the neutral reference of the preset strength (`neutral_color` in `engine/shaders/film_common.glsl`). Gray stays gray because the white balance follows the scene light.

**Tone contrast `toneContrast`** (19.11.2026): The user found Standard too flat compared with Warm 400. Measured on his hotel night photo (midtone spread, 25th to 75th percentile of brightness): Standard 2.5 EV, Warm 3.5 EV. Cause: with γ = 1, the curve has only the slope 1 − g = 0.82 at the gray card. For Standard, the existing contrast control acts through the film curve. It mainly makes the image brighter (the wall blows out, the midtones barely get steeper). It is therefore unsuitable. The new parameter γ in the neutral output solves this. Mid gray stays at g. The slope at the gray card becomes γ · (1 − g). The hue preservation gets the same slope γ · (1 − g) = γ / (1 + a) (`hue.py`, `keep_hue`). Default in the output "farbtreu" (Standard): **1.4**. The user chose it after an image comparison of 1.0 / 1.25 / 1.4 / 1.6. The value 1.4 matches the midtone spread of Warm 400 (3.5 EV). The plugin default of `nlg.op.neutral-view` stays 1.0. Stored states ("letzter Look" (last look), own presets) keep their values. Only the new output brings 1.4. Implementation: `lab/nlglab/neutral.py` (`tone`, `tone_keep_hue`), `pack.cpp` (`neutral_contrast` from `toneContrast`), `film_pass.cpp` (`u.neutral1[3]`), `film_common.glsl` (neutral branch with `pow`).

**Hue preservation** (18.11.2026): Under red stage light, saturated reds (screens, faces) tipped toward orange, pink or white. The film stage keeps the channel ratio. Only the per-channel tone curve squashes just the brightest channel into the shoulder, while the others keep rising. For very saturated colors, the engine therefore blends the per-channel output with a ratio-preserving output. The brightest channel follows the curve. The others keep their ratio to it, raised to γ, the slope of the curve at the gray card (here 1 − g). The weight is `hueKeep` · smoothstep of the purity 1 − min/max between 0.75 and 0.9 (initially 0.85 to 0.95, widened on 22.11.2026, see "Window widened"). Skin and wood under artificial light (purity around 0.8) stay practically unchanged in the test patches (only Satt up to 0.06). Red light in the hall (around 0.92) and other colored lights are fully captured. Gray stays exactly the same. `hueKeep` (0 to 1, default 1) is in the output preset and in the pack. If it is missing there, the engine uses 1.0. Implementation: `lab/nlglab/hue.py` and `keep_hue` in `engine/shaders/film_common.glsl`. Test patch red at +4 EV (Standard): before 229/134/122, now 229/95/86. Blends between per-channel and hue-preserving tone curves are a known principle (e.g. ACES 2, AgX). The implementation is our own.

**Purity without look** (22.11.2026): During the scan, the e values already run through the look matrix of the film, M = s·I + (1−s)·1·wᵀ. This matrix spreads all channel distances in log by exactly the saturation s. Satt has s = 1.79. A sky that was only slightly warm and bright therefore counted as highly saturated. `keep_hue` pulled it toward orange in the shoulder, with a crumbly pattern at the threshold (selfie in the park, Satt 400, 22.11.2026). Now the engine divides the distances for the purity by `spread` = max(s, 1). It reads s from the matrix as M[0][0] − M[1][0]. Only the weight changes. The blend still uses the e values with the look. Films with s ≤ 1 and the neutral output (spread 1) calculate unchanged. The window initially stayed at 0.85 to 0.95. Without this measurement, 0.75 to 0.9 produced large orange areas in the sky with Satt. With it, the widening went ahead, see "Window widened". Lab measurement on the park photo: the share of bright pixels with a keep_hue change above 0.05 (15 film families, each at ISO 400 or Standard). Before, only Satt 400 had an effect (0.54 %). Afterwards the share was 0 %. Red LEDs in the night photo (Neon 400) stay red.

**Window widened** (22.11.2026): Colored lights at night (red LEDs, stage red, magenta, blue, cyan) ran via pink or cream into white. The measurement without look spreading makes a wider window possible. `PURITY_LO/HI` (`lab/nlglab/hue.py`) and `HUE_PURITY_LO/HI` (`film_common.glsl`) are now 0.75 to 0.9. Lab comparison of the windows 0.85–0.95, 0.75–0.9, 0.65–0.85 and 0.55–0.8, with test patches (Standard, Satt 400, Warm 400, Neon 400, Kino Nacht 400) and three photos (park/Satt 400, car at night/Neon 400, church at night/Standard):

- At 0.75–0.9 the lights stay colored noticeably longer. The park photo is clean (0.03 % of the bright pixels changed by more than 0.05 compared with the old window). Skin, wood and warm sky stay unchanged, only with Satt up to 0.06. Sodium yellow and green still turn bright in the brightest steps with Neon.
- At 0.65–0.85, first orange crumbs appear at the sun in the park photo, and skin and wood become visibly stronger.
- At 0.55–0.8, sky and meadow become strongly orange.

The windows 0.65–0.85 and 0.55–0.8 were rejected. Decision: 0.75 to 0.9. The user approved it on the Pixel with real photos.

**Shoulder of the inverse** (19.11.2026): The inverse converts the dye densities back to the exposure via the film curve. Very bright highlights end up near the maximum density (2.478). There the curve is almost flat (slope dD/dlog H at D 2.47 only 0.04). Its inverse is extremely steep. Tiny density differences between the layers (grain, noise) became huge exposure differences. On a night photo (window with warm light, street lamp), this gave e.g. linear sRGB R −1708, G 2724, B 3152, i.e. pure cyan, and orange and blue fringes at edges. The pixels were not blown out in the raw. The highlight reconstruction was not the cause (two variants tried without effect).

Now the inverse ends at the top at the last point where the curve still rises with at least 0.3. The constants are (`GAMMA_MIN = 0.3` in `inverse_points`, `lab/nlglab/neutral.py`, and `kNeutralGammaMin = 0.3` in `neutral_rel_table`, `engine/src/film/pack.cpp`). That point is about 9 stops above mid gray. Above it, the exposure is clamped. All layers end up at white as with overexposed film. With 0.15, clear fringes remained. With 0.3, only a thin yellowish line remained.

Result: The cyan spots in the window and around the lamp are gone. 0.08 % of the pixels change (only very bright ones). The app packs stay unchanged because the engine calculates the inverse on loading. Lab: 428 tests green. Engine in the emulator green except `film_shader_matches_lab_preview`. That test already failed there before on the gray scale (0.0220, a quirk of the emulator, green on the Pixel before).

The inverse does not calculate back push, contrast and exposure index. As with a scan with fixed settings, they show up as brighter or harder images.

### 2.5 Pack

- `film.json` has `neutral.xyzWhite` (XYZ white of the reference light), its own output list (`outputs: [nlg.view.farbtreu]` in the preset) and no cross outputs.
- `pairs.json` contains an empty object for the pair. The pair needs no calibration.
- `output.json` of the output: `kind: neutral`, `brightnessEv`, `midGrey`, `toneContrast` (default 1.4. If it is missing, 1.0 applies).

## 3. Preview and engine

The preview stages are modules with hooks (docs/46-modules.md).

- The shared calculation steps are in `lab/nlglab/neutral.py` (lab and lab baking `pack_bake.py`). `engine/src/film/pack.cpp` (`neutral_rel_table`) calculates them again.
- The inverse is one-dimensional per layer. The pack stores it as a 1D table `neutral_curves` (3 × 1024: relative exposure over the density 0 … amountMax) in the slot of the print curves (binding 9, `print_curves`). Table B stays empty.
- Reason: a 3D table B with 33 grid points was too imprecise. Measurement on the color chart against the exact path:
  - Linear values in B: ΔE2000 up to 1.5 on average at 3200 K and −2 EV.
  - Log values in B: up to 3.3, because the inverse is very steep near the fog.
- With the 1D table, ΔE2000 averages 0.10 … 0.16. 95 % of the values are below 0.53 (D55 and 3200 K, −2 … +1.5 EV).
- Shader: output kind 4 (`out_kind.x`), uniforms `neutral0..2` (matrix relative exposure → sRGB row by row, `neutral0.w` = a, `neutral1[3]` = γ).
- Warmth acts as a factor 10^(0.01 · CC) per channel, as with slide film. The brightness acts before the tone curve. The "Schatten" (shadows) control acts as stray light, as in projection. Color crossover acts as with negative film.
- Dodge and burn have no effect with the neutral output (note in the lab).

## 4. Effects and defaults

Set values, as with Warm 400:

- **Grain:** like Warm 400 (strength 1.0, size 1.0, RMS 4.24, negative, not monochrome), but with **identical grains in all layers** (`sharedPattern: true` in the plugin `nlg.op.grain`, in the pack `grain.sharedPattern`, already present in the engine as `grain_shared`). Grain therefore acts only in the brightness.
  - Reason: with three independent grain images in the layers X, Y, Z, the matrix to sRGB (red ≈ 3.24·X − 1.54·Y − 0.50·Z) mixes the fluctuations into strong color noise (bug report "Beim neuen Standard Preset ist das Farbrauschen extrem" (with the new Standard preset the color noise is extreme)).
  - Measurement in the lab preview (gray area, app grain strength, 3 % sensor noise), color spread a*: Standard without grain ±1.03, with independent grain ±1.91, with identical grains ±1.03. For Warm 400 ±1.27 → ±1.38. The brightness grain stays the same (L* ±0.48). Sensor noise and denoising were not the cause.
  - Decision of the user on 17.11.2026. The existing option "einfarbig" (monochrome) (`monochrome`) does not fit. It copies the green density into all layers and makes the image black and white.
  - Exact lab path: the Poisson draw consumes a different number of random numbers depending on the density. Even small density differences decouple the layers. For identical grains, the plugin therefore takes the fluctuation of the green layer for all layers. Preview and shader use the same cells per layer and do not need this.
- **Halation:** 1.0, radius 120 µm, share R 0.02 / G 0.006 / B 0.0005, antihalation protection grey-base.
- **Sharpness and irradiation:** σ R 3.889 / G 3.111 / B 2.8 µm.
- **Adjacency effects:** R 0.12 / G 0.12 / B 0.12, radius 55 µm (since 19.11.2026). Standard is a neutral film, and all layers have the same curve. With unequal values (previously R 0 / G 0.12 / B 0.06), G and B got more density than R next to very bright areas. The flat shoulder of the neutral output amplified this into strong cyan at bright edges (scene value almost neutral → output (0, 255, 173), and white without adjacency effects). Together with the bilinear demosaicing next to blown-out values (docs/12), the colorful spots and fringes on the night photo are gone. One of the two corrections alone is not enough.
- **Reciprocity:** like Warm 400, but with the green column for all three layers (`data/film/standard/reciprocity.csv`, derived, `PROVENANCE.yaml` in the folder). Gray therefore stays gray even at long exposure times.
- **Controls:** at the app default (`Viewfinder.FilmSettings`).
- **Bloom:** 10 % as default like for all films except Neon (15 %) (since 21.11.2026. On 20.11. it was briefly 5 %, before that 10 %, before that 25 %. `settings: scene_optics.bloom: 0.1` in the preset → `film.json` "defaults" → `PreviewTables::setting_defaults`). "Bloom nur Lichter" (bloom highlights only) stays at 75 %. In addition there is the neutral bloom with 100 % as default (`settings: scene_optics.bloom_neutral: 1.0`, also for all films since 20.11.2026). The glow shines in the white of the scene light. The occasion was a night photo with LED street lamps that glow violet under the warm white balance (3,570 K). The bloom spread this color, and the glow looked lavender. The neutral glow always stays free of a color cast.
- **Not present:** lateral chromatic aberration (Warm has 12 ‰ from the factory, here 0), vignette, color fringing, color crossover, split toning, matte.

Limitation of the reciprocity: it depends on the illuminance per layer.

- Under artificial light, the z̄ layer receives so little light in deep shadows (about 2 % reflectance) that it gets up to about 3 % more density. The image becomes slightly bluish there.
- From about 5 % reflectance, gray stays exact to 0.05 %.
- Under daylight, this is true everywhere.

## 5. Tests

**Lab**

- `lab/tests/test_standard.py`:
  - Gray series under D55, D65, 3200 K and 7500 K, with and without reciprocity.
  - Color chart against pure colorimetry. Gray patches: Δa*, Δb* ≤ 0.3. Colors: on average ΔE2000 < 1 in daylight and < 3 at 3200 K (because of the spectral upsampling of the scene, which affects all films).
  - Effects change the image, not the gray balance.
  - Grain without color noise (gray, skin tone, blue under D55 and 3200 K: a*, b* ± < 0.25 with visible brightness grain. Exact path: identical fluctuation in all layers).
  - Inverse monotonic and clamped.
- `test_pack.py`: lab baking from the pack = lab baking from the plugins (3200 K and 6500 K).
- `test_preview.py`: preview against the exact path (3200 K).

**Engine**

- `test_pack.cpp`, `pack_bake_neutral_matches_lab`: baking on the device = lab baking at 3200 K and 7500 K. The test also covers outputs, bloom default and matrix.
- `test_film_pass.cpp`: shader against lab preview (set `standard` under 3200 K). In addition the gray wedge `gray_ramp`: R = G = B to 1 % × 1.4 (toneContrast) above deep shadows. The steeper curve amplifies the small channel differences of the deep shadows by γ (measured 1.22 %).
