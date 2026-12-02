# 11 – Film Grain Plugin (`nlg.op.grain`)

Goal: grain that does not look like digital noise but like the grain of a real film. The grain must look organic and change with density and exposure. It must show each layer on its own. It must have the same structure at every resolution.

## 1. What "Organic" and "Realistic" Concretely Mean

| Property | How to recognize it | How the plugin produces it |
|---|---|---|
| **No repetition, no pattern** | Tiles or textures stand out when comparing parts of the image | The plugin generates grain from random geometry, not from a texture (§3) |
| **Grains instead of pixel noise** | Noise is pixel-fine and uniform. Grain has shape, size and clumps | dye clouds or silver grains with size distribution and clumping |
| **Depends on density** | Visible in midtones, hardly in paper white, coarser in deep shadows of the print | Grain arises in the film density. Print or scan shape it afterwards (02, §2.6) |
| **Depends on exposure** | Underexposed areas become coarse | sublayers. With little light, only the large, sensitive crystals develop |
| **Color grain** | Fine colored speckles in color film | Each color layer has its own grain, plus a shared share of all layers as luminance grain (§3.5) |
| **Resolution-independent** | A 12 MP and a downscaled 48 MP image show the same grain | The plugin defines grain in µm on the virtual film and integrates it exactly over the pixel area |
| **Format-dependent** | 6×7 looks finer-grained than 35 mm | Pixel size in µm follows from the virtual format |
| **Reproducible** | Same recipe → same grain | counter-based randomness from seed and cell coordinate |

## 2. Physical Model

1. **Crystals:** Each (sub)layer contains silver halide crystals with log-normally distributed size. The shape depends on the film. It is cubic or octahedral (classic films such as the model of S/W neutral 400) or tabular (T-grain, models of S/W warm and many modern color films). Tabular crystals give flatter, finer grains.
2. **Developability:** A crystal becomes developable when it has absorbed at least *k* photons (Poisson statistics). Large crystals catch more photons and are more sensitive. It follows automatically that the large grains dominate with little light.
3. **Image element:**
   - In color film, a **dye cloud** forms around each developed crystal. It is larger and softer than the crystal. DIR couplers and diffusion limit its size.
   - In black-and-white film, **filamentary silver** remains with sharper edges.
4. **Density:** Densities add up (Lambert-Beer). The density at a location is the sum of the clouds or silver grains that cover it.
5. **Sublayers:** Each color layer has 2–3 sublayers (sensitive/coarse, medium, insensitive/fine) with its own crystal population.
6. **Clumps:** Real emulsions are not purely randomly distributed. Grains form visible groups. The model uses a cluster point process (Neyman-Scott): parent points, each with several grains nearby. The degree of clumping is a film parameter.

## 3. Rendering

### 3.1 Final: Cell-Based Random Geometry with Analytic Pixel Integration

- The film plane has cells (e.g. 8 µm). Each cell generates its grains from a counter-based random generator (seed, cell index, sublayer). There is no storage and no tiles. The computation is fully parallel and identical at every location.
- For each output pixel, the plugin evaluates the grains of the cells that touch its area (3×3 cell neighborhood).
- **Analytic integration:** The clouds have a Gaussian profile. The integral over a rectangular pixel is a product of error functions (`erf`). This gives exact values without Monte Carlo noise, at every resolution (further development of Newson, Delon & Galerne 2017).
- **Coupling to the development:** The mean density of each pixel comes from `develop` (so the gradation curve holds exactly). The grain model produces only the fluctuation around this mean. The plugin chooses the development probability per sublayer so that the expected density matches the curve.

### 3.2 Interactive: Grain Tiles (Until 9.11.2026)

Until 9.11.2026, the following held for controls in the development space: With the same model, the plugin generated grain tiles per sublayer and density level. It laid them with a random offset per cell and blended them by local density. The statistics matched the final rendering, but the pixels did not. This level no longer exists. The engine uses cell grain (§3.4), no tiles.

### 3.3 Preview: Texture Banks (Until 9.11.2026)

Until 9.11.2026, viewfinder and development read texture banks at display scale, with a new pattern per frame (07, §4). Since 9.11.2026, the viewfinder also computes cell grain (§3.4).

### 3.4 Engine and App: Cell Grain `cells-v1` (Since 9.11.2026)

The engine computes the grain per pixel from counted grains. There is no grain image, no texture and no blending.

- **Counting:** Per cell, sublayer and layer, the developed grains arise from a Poisson process with clumps. The probability that a grain is developed is p = D/Dmax per sublayer. Each grain has a mass.
- **Clouds:** The density of a pixel is the Gaussian mean of the masses over the neighboring cells.
- **Randomness:** counter-based hash from cell, layer and image. The same recipe gives the same grain.
- **Controls:** The strength acts on the grain mass (× strength²). The grain size acts on the mass (× size²), on clumps and clouds (× size).
- **Density:** The mean over Dmax stays the same as without grain. The grain is only the fluctuation around it.
- **Calibration:** The masses are calibrated against the RMS granularity of the datasheet (48 µm aperture, D = 1, 3 µm/px). Compared with the lab model, the spread stays constant over 3 to 40 µm/px (factor 0.89 to 1.01).
- **Fine pixels:** Removed since 12.11.2026. Photo and viewfinder show the same grain, as the physics demands. Reason: The luminance grain had become barely visible in the photos. Lab measurement at 8.8 µm per pixel, strength 1, Warm 400: σ(L*) at gray 0.03/0.09/0.18/0.45 went from 0.12/0.32/0.45/0.42 to 0.24/0.65/0.89/0.85. The state before the new film model was 0.10/0.30/0.40/0.38, so the film model was not the cause. Replaced, applied from 9.11. to 12.11.2026: Below 15 µm per pixel (L), the grain mass drops with × (clamp(L; 8.8 µm; 15 µm) / 15 µm)^2.6. Above 15 µm (viewfinder), it stays unchanged. Below 8.8 µm, the factor is constant. Reason: The photo should look as it did before cell grain (matched at the pixel, docs/41 §7.3).
- **Small clouds:** If the cloud is smaller than ¾ pixel, the engine does not average over 3×3 neighboring cells. One cell counts, and the engine scales its deviation with the Σw factor of the 3×3 Gaussian averaging. This is statistically the same and needs less computation.
- **Packs:** Without a grain bank, packs are smaller (2.7 MB instead of ≈ 9 MB).
- **Mirror in the lab:** `lab/nlglab/grain_cells.py` computes the same as the shader (`engine/shaders/film_common.glsl`).
- **Reason:** Patent avoidance, see docs/39 P4 and §5.3. Patent boundary: see docs/39 P10. Nobody has checked the look on the device. The runtime is only an estimate (viewfinder ≈ 1 to 2 ms, photo with 12 MP ≈ 30 to 100 ms).

### 3.5 Shared Share of the Color Layers (Since 24.11.2026)

Until now, each color layer had completely independent grain. This produces colored single-pixel speckles that look like digital color noise (reason: bright walls looked "grainy-noisy", docs/20 §3). Since 24.11.2026, the color layers share a part of the grain.

- **Two grain populations per sublayer:** Each sublayer has two populations with the same grain mass and the densities λ·(1−a) and λ·a. The first is in the own random stream of the layer. The second is in a shared stream (layer 3) that all color layers read identically. The shared grain acts equally on all channels. It is therefore luminance grain instead of colored speckles.
- **Preserved:** Mean density and spread per layer are unchanged (two independent Poisson populations together again give one with λ).
- **Pack value `grain.layerShare`:** the share a, in the lab `GRAIN_LAYER_SHARE = 0.7`. It goes into the shader as `grain_mix.x` (`grain_pop`, `grain_layer(..., common_share)`) and into the preview as `PreviewTables::grain_layer_share`. In the lab, `grain_cells.render_layer(..., mix)` computes the same.
- **Applies to:** color films without adopted B/W grain (`sharedPattern`). Black-and-white is unchanged.
- **Patent:** Counted grains remain. There is no noise from variance or correlation. This is compatible with patent rule P10 (docs/39).
- **Lab measurement** (Warm 400, D = 1, 8.8 µm/px, strength 3):

| Share a | 0 | 0.5 | 0.7 | 0.85 | 1 |
|---|---|---|---|---|---|
| σ luminance | 0.0245 | 0.0346 | 0.0380 | 0.0403 | 0.0425 |
| σ color | 0.0345 | 0.0244 | 0.0189 | 0.0134 | 0.0012 |

  The spread per layer stays at about 0.042.
- **Checks:** Lab test `test_layer_share_keeps_mean_and_layer_spread_but_reduces_colour_grain`. Engine test `film_shader_grain_layer_share_reduces_colour_grain` on the pixel (color grain 2.15 → 1.23, per channel 2.84 → 3.11, 8 bit). The pack parity compares `grain_layer_share`.
- **Choice 0.7:** A remainder of colored grain stays, as with real film. At 1, the grain would be purely gray.

## 4. Calibration

| Quantity | Source |
|---|---|
| RMS granularity at D = 1.0 (48 µm measuring aperture) | datasheets (e.g. DS-17: 9). You can transfer it to any pixel area with Selwyn's law (σ·√A = constant) |
| Granularity over density | Cinema datasheets show granularity per layer over exposure (e.g. model of Kino Nacht 400). For photo films, measurement on flat-field scans |
| Grain index instead of RMS | Manufacturer A photo films state the "Print Grain Index". A mapping calibrated on measurements maps it onto the model |
| Noise power spectrum (grain size, clumps) | flat-field scans of real rolls (reference campaign, 02 §4) |
| Cloud size relative to the crystal, degree of clumping | fit to spectrum and visual blind tests |

**Until the reference campaign:**
- RMS values from the datasheets determine the grain strength.
- Sublayers, clumping and cloud shape come from literature and typical values. The preset marks them "preliminary".
- You can change all values individually (01, §2).

## 5. Parameters (Excerpt)

| Parameter | Level | Meaning |
|---|---|---|
| `strength` | basic | factor on the fluctuation. 1 = measured film |
| `sizeFactor` | basic | factor on grain and cloud size |
| `model` | expert | `boolean-v1` (§3.1) |
| `rmsGranularity` | expert | RMS granularity ×1000 at D = 1.0 (48 µm) |
| `layers` | expert | per sublayer: share of the density, crystal size (median, spread), cloud factor, clumping |
| `animatePreview` | basic | grain renewed per frame in the viewfinder |

## 6. Checks

- **Statistics:** RMS granularity against density at a 48 µm virtual measuring aperture. The target is ±10 % against the datasheet or the measurement.
- **Resolution fidelity:** A rendering at 48 MP, downscaled to 12 MP, must have the same statistics and the same spectrum as a direct 12 MP rendering.
- **Seamlessness:** Tile and cell borders are invisible (difference image, spectrum without lines).
- **Determinism:** The same seed gives a bit-identical result.
- **Blind test** at 100 % view against real scans (02, §8).

## 7. Performance

- Final on the GPU: On average, there are 10–40 relevant grains per pixel and sublayer. At 12 MP and 3 layers × 2–3 sublayers, this takes a few 100 ms to a few seconds on high-end devices (the spike must measure this).
- Until 9.11.2026, the preview used textures only (07), so that the viewfinder stays energy-saving (08). Cell grain replaces this (§3.4). The estimate for the viewfinder is ≈ 1 to 2 ms, not measured on the device.

## 8. Implementation Status in the Lab

`lab/nlglab/plugins/grain.py` implements §3.1 in Python: cell-based grains, Gaussian clouds, analytic pixel integration, sublayers, clumping and calibration to RMS granularity. This is the reference model.

Since 9.11.2026, the engine and the app use cell grain `cells-v1` (§3.4). `lab/nlglab/grain_cells.py` is its mirror in the lab. The grain bank and the tiles from §3.2 and §3.3 no longer exist (docs/39 P4).

## 9. Literature

- A. Newson, J. Delon, B. Galerne (2017): *A Stochastic Film Grain Model for Resolution-Independent Rendering.* Computer Graphics Forum.
- T. H. James (ed.): *The Theory of the Photographic Process* (grain formation, development, granularity).
- J. Neyman, E. L. Scott (1958): *Statistical Approach to Problems of Cosmology* (cluster point process).
