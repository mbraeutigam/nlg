# 41 – Evaluation of Real Captures (8./9.11.2026)

First evaluation of real captures made with the Pixel 11 Pro in NLG. The evaluation checked cell grain and the CIE approximation, the HDR series, and bokeh with real depth maps.

**Basis:**
- docs/11: grain, tolerance for the grain strength (mostly ±10 %).
- docs/39: patent review. P13 (DE/EP wording) removed (29.11.2026).

**Result in brief:**
- Cell grain and CIE approximation: color not visibly changed, grain 1–15 % stronger.
- HDR: Merging works. There is a clear advantage at night, and at dusk only in the noise.
- Bokeh: Depth maps fit well. The app has the GPU implementation on raw light since 9.11.2026 (docs/03 §4.4).

## 1. Material

The photos are in private storage in `lab/private/realworld/2026-11-08_09/`. Git excludes the folder because the recipes contain the capture location. Therefore neither places nor images appear here.

| Item | Quantity |
|---|---|
| Captures in NLG (Pixel 11 Pro) | 36 (25 on 8.11., 11 on 9.11.) |
| per capture | DNG, recipe, developed JPEG (app state before the changes of 9.11.) |
| Depth maps (Depth Anything V2 Small, 518×518) | 21 |
| JPEGs from the Pixel camera for comparison | 4 |
| HDR series (6 frames, nEff 5.0–6.0) | 9 |

- Day: EV100 ≈ 10.5–14.7, ISO 24–53.
- Night and dusk: ISO 376, 1/30–1/58 s, EV100 ≈ 4.5–5.5.
- Films: bwneutral400, green400, cinemaday200, cinemanight400, blue100.

## 2. Cell grain and CIE approximation against the previous state

The evaluation compared commit 200dddb with the current state. The basis was 8 raws, developed with `nlglab render --quality preview` (mirror of the engine) at 2400 px. The light was the color temperature measured in the recipe.

### 2.1 Color

The measurement used block means of 16×16 px, so that the grain does not interfere.

| Capture | ΔE2000 mean | ΔE2000 95 % |
|---|---|---|
| 1 | 0.22 | 0.61 |
| 2 | 0.18 | 0.41 |
| 3 | 0.16 | 0.45 |
| 4 | 0.30 | 0.48 |
| 5 | 0.26 | 0.67 |
| 6 | 0.38 | 0.72 |
| 7 | 0.28 | 0.53 |
| 8 | 0.31 | 0.60 |

The means are between 0.16 and 0.38. The 95 % measure is at most 0.72. **The difference is not visible.**

### 2.2 Grain

Grain field = rendering with grain minus rendering without grain. The evaluation compared the spread of the brightness per tonal range, as the ratio new/old.

| Capture | Shadows | Midtones | Highlights |
|---|---|---|---|
| bwneutral400, day | 1.01 | 1.02 | 1.07 |
| green400, day | 1.09 | 1.13 | 1.15 |
| cinemanight400, night | 1.05 | 1.07 | 1.10 |
| blue100 | 1.15 | 1.08 | 1.02 |

- The new grain is 1–15 % stronger, mostly within ±10 % (docs/11).
- It is most noticeable in the highlights with color film.
- The appearance stays the same. At night it looks somewhat more even, with fewer colored clumps.
- **Decision (user, 9.11.2026):** back to the old impression. Implemented, see §7.3.

Note on the method: A high-pass on the finished image is unsuitable here. The image structure masks the grain. The ratio there was 1.00.

## 3. HDR against single frame

The evaluation used six image pairs of the same scene, seconds apart, handheld. The measurement used the raw (lab `dng.load`, 2000 px):
- Exposure: time × ISO, relative (HDR/single).
- Clipped highlights in %.
- Noise in flat dark blocks (high-pass relative to the local mean).
- Range: stops between the 1st and 99.9th percentile.

| Scene | Exposure HDR/1 | Highlights from %, HDR / 1 | Shadow noise, HDR / 1 | Range in stops, HDR / 1 |
|---|---|---|---|---|
| Night street lamp 1 | 0.67 | 0.121 / 0.213 | 0.031 / 0.057 | 10.6 / 10.4 |
| Night street lamp 2 | 0.52 | 0.112 / 0.182 | 0.045 / 0.088 | 10.6 / 10.1 |
| Dusk backlight 1 | 0.99 | 0.005 / 0.008 | 0.025 / 0.030 | 9.1 / 9.1 |
| Dusk backlight 2 | 0.97 | 0 / 0 | 0.071 / 0.064 | 8.1 / 8.1 |
| Dusk backlight 3 | 1.05 | 0 / 0 | 0.054 / 0.068 | 8.0 / 8.2 |
| Park backlight (day) | 0.91 | 0.001 / 0.002 | 0.164 / 0.169 | 8.4 / 8.3 |

**Interpretation:**
- **Night:** HDR exposes 0.6–0.9 stops tighter. There are about 40 % fewer blown highlights, and the shadow noise roughly halves.
- **Dusk and backlight:** The scenes span only 8–9 stops. The single frame is enough for the highlights. The HDR automatic therefore rightly did not expose tighter. The gain is only in the noise. A visual comparison of brightened crops confirms this.
- **Limits of the measurement:** In daytime scenes, texture (branches, asphalt) distorts the noise measurement. nEff 5–6 shows that merging worked.

## 4. Bokeh with real depth maps

The lab tested `nlg.op.defocus` on 3 scenes: street lamp at night, alley at night, tree at dusk. Preset: Norma 50/1.4. nearM = 1.5 m, focus point set by hand.

**Limitation:** The source was the developed JPEG (linearized). The highlights are already clipped in it, so the bokeh balls do not glow. In the app, the bokeh must work on the raw light.

**Result:**
- The depth maps fit well. Lamps, house edges and branches are cleanly separated.
- The blur increases evenly with depth.
- No dark fringes appear at the edges.
- Runtime in the lab: about 13 s per image at 1400 px (Python, CPU). The app therefore needs a GPU implementation.
- **Addendum (9.11.2026):** The engine and the darkroom now implement it. Real 11 MP photo (NLG_20261109_162445_105) on the Pixel 11 Pro: raw development 1.4 s without bokeh, 4.0–4.4 s with bokeh on the GPU (CPU: 7–9 s bokeh share, first version approx. 52 s). Details in docs/03 §4.4.

## 5. Conclusions and open points

1. **Grain:** Done (9.11.2026). Decision of the user: back to the old impression. Implemented as a curve for fine pixels, see §7.3 and docs/11 §3.4. **Replaced since 12.11.2026:** The curve is removed (§7.3). Photo and viewfinder show the same grain.
2. **HDR:** The automatic behaves plausibly. No action is needed.
3. **Bokeh:** The engine implementation on raw light is done (9.11.2026, patent-free part only). Open: The user must do a device test of the optics on a real photo.
4. **Scale of the depth:** Later, the relative depth (nearM) needs focus distance or focus point.
5. **More captures:** Backlight scenes with the sun in the frame are desirable for a real dynamic range.

## 6. Method and reproduction

- The evaluation scripts were in the scratchpad of the session and are **not in the repo**. You can therefore reproduce the numbers only via the paths named below.
- Developing: `nlglab render --quality preview` (mirror of the engine), 2400 px, light from the recipe.
- Raw measurement: lab `dng.load`, 2000 px.
- Color: block mean 16×16 px, ΔE2000.
- Grain: grain field as the difference with/without grain, spread per tonal range.
- The JPEG developments still come from the app version before the changes of 9.11.

## 7. Check on the device (9.11.2026)

Device: Pixel 11 Pro. State: with new packs, cell grain and CIE approximation.

### 7.1 Tests and runtime

| Check | Result |
|---|---|
| Engine tests | 85 passed, 0 failed. Parity tests lab ↔ engine: ΔE on average < 0.1. |
| Lab tests | 282 green. |
| Button "Tiefe berechnen" (compute depth) (darkroom) | Works. Depth model 518×518 in 553 ms for an 11 MP photo. |

Viewfinder (ViewfinderCostProbe), 30 fps. The grain costs less than 0.1 ms per frame.

| Film | with grain | without grain |
|---|---|---|
| warm400 | 8.23 ms | 8.18 ms |
| cinemanight400 | 7.08 ms | 7.04 ms |
| bwneutral400 | 7.31 ms | 7.38 ms |

Development (DevelopCompare), film pass per photo:

| Run | Time |
|---|---|
| first development per process | ≈ 2.0–2.8 s, also without grain (2045 ms) |
| afterwards without grain | 1157 ms |
| afterwards with grain | 1283 ms (grain ≈ 0.1 s) |

- **Earlier assumption (film tables) refuted.** The creation of the film tables is not the cause: `FilmPass.create` takes only ≈ 30 ms.
- **Proposal "pipeline cache on disk": tried, no gain, reverted.** The Vulkan cache was in `cache/vk` (99 KB). The cold start stayed at 2.7–2.8 s for the first development in the process. The driver evidently does not store compiled shaders in the cache. The assumption at the time (creating the film tables) is refuted. The effort is in the first setup of the renderer (see below). The change is not in the code.
- **Cause of the cold start (measured, timing points removed again):** On the first development per process, `OffscreenRenderer` builds the pipelines (film shader, halation, adjacency effects) in the first `set_input`. The driver translates the shaders in the process. The upload takes 813 ms the first time and 10–16 ms the following times.
- **Solution: warm-up.** `Developer::warm_up` runs a gray field of 256×192 with the standard film (warm400, standard output, 5500 K, 8.8 µm per pixel) through the film pass and the renderer. The path goes via the C interface `nlg_developer_warm_up`, JNI `nativeWarmUp` and Kotlin `Developer.warmUp`. `DevelopService.warmUpLater` starts it once per process 3 s after the app start in the background, under the development lock. `MainActivity` calls it. The measurement probe `DevelopCompare` has the option `-e warm 1` for this.
- **Measurement on the Pixel:** The warm-up takes 1.1–1.3 s in the background and 1.9 s at app start. The first development afterwards needs 1236 or 1639 ms in the film pass instead of 3449 or 2200 ms without warm-up (two runs each). This saves ≈ 1 s.
- **Cost:** Once per app start, some GPU time and battery.
- The old times from the recipes (mean 1038 ms) are not directly comparable.

### 7.2 Grain strength at full resolution

At full resolution (≈ 8.8 µm per pixel), the new grain on the device was 1.4 to 1.8 times as strong as the old one. This showed in the fine structure of the JPEGs for night color and black and white. Day color was at ≈ 1.05. In the lab mirror it was 1.3 times.

Reason: The old grain bank averaged over mip levels at small pixels. It was weaker there than the calibration.

### 7.3 Decision and implementation

**Replaced since 12.11.2026:** The reduction for fine pixels is removed (`grain_layer` in `film_common.glsl`, `FINE_REF_UM`, `FINE_MIN_UM`, `FINE_EXP` in `grain_cells.py`). Photo and viewfinder show the same grain, as the physics demands. Occasion: The user found the brightness grain in the photos hardly visible anymore. The curve below gave mass × 0.25 in the photo (L ≈ 8.8 µm). Lab measurement (Warm 400, gray areas, 8.8 µm per pixel, strength 1), σ(L*) at gray 0.03/0.09/0.18/0.45: before 0.12/0.32/0.45/0.42, now 0.24/0.65/0.89/0.85. State before the new film model (42b4ab2~1): 0.10/0.30/0.40/0.38, so the film model was not the cause. Green tests: lab `test_grain`, `test_k2_darkroom`, `test_paper_color`. Green engine tests: `film_shader_matches_lab_preview`, `film_shader_tiles_equal_whole`, `darkroom_proxy_matches_lab`, `develop_applies_all_settings`.

State until 12.11.2026 (replaced):

User decision 9.11.2026: back to the old impression.

- **Curve:** grain mass × (clamp(L; 8.8 µm; 15 µm) / 15 µm)^2.6, with L = µm per pixel.
- Above 15 µm (viewfinder), the grain stays unchanged. Below 8.8 µm the factor is constant.
- **Calibration on the device** with the grain control: Strength 0.65 matched the old JPEG. After the curve, the fine structure new/old was at 1.00–1.05 (three photos).
- **Lab mirror** at full resolution afterwards: 0.98–1.01.

### 7.4 Speed change in the cell grain

The app no longer averages clouds smaller than ¾ pixel over 3×3 neighboring cells. It calculates them as one cell, with the spread of a 3×3 Gaussian averaging (deviation × Σw factor). Statistically this is the same, and the computing effort is smaller. On the device it brings little, because the cold start dominates.

### 7.5 Carousel test

The failures of `PresetCarouselTest` were a test error. The bar creates entries outside the screen in advance without placing them. Their bounds are an empty rectangle at 0. The check "lies entirely within the bar" was true for them, because the bar starts at x = 0. The test picked such an invisible entry (e.g. S/W kühl 100 when S/W warm 400 was at the end of the bar) and tapped into the void. No tap arrived in the app. Diagnostic lines proved this. The lines were removed afterwards.

Fixed: The helper function `inBar` checks `isPlaced` and width > 0. `tapVisible` and `visibleFilmAt` use it. On a timeout, the test reports target, selection and controller.

Result on the Pixel 11 Pro (9.11.2026):

- `tapJumpsWithoutIntermediateLooks`: 5 of 5 green, individually and in the whole class.
- Whole class `PresetCarouselTest`: 4 of 5 runs green. The one failure came from `swipeFollowsTheCenterAndUsesPrebakedNeighbors`. The test then passed individually 4 of 4 times. The problem is rare and open.
- The earlier assumption (light tracking bakes twice) was not the cause.
