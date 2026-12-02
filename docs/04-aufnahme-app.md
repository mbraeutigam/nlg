# 04 – Capture & App (Android)

## 1. Platform

- **minSdk 29** (Android 10), Kotlin, Jetpack Compose, Coroutines/Flow.
- **Camera: Camera2 directly.** CameraX does not abstract raw bursts, manual sensor control and metadata sufficiently.
- **Native:** C++20 (NDK), Vulkan 1.1 Compute.
- **ML** (depth, segmentation) via LiteRT (TensorFlow Lite) with GPU delegate or vendor delegates. Android deprecates NNAPI since version 15.
- **Saving:** MediaStore. The app stores raw as DNG: single frames via `DngCreator`, merged bursts via our own DNG writer. The app stores the recipe as sidecar and XMP.
- **Background rendering:** Foreground service or WorkManager (expedited). The app monitors thermals via `PowerManager.getCurrentThermalStatus()` / `getThermalHeadroom()`. When the device is hot, preview quality drops.
- **Import (phase 2):** DNGs from other cameras via our own decoder. Later, further raw formats also via our own readers. LibRaw does not go into the app, and the lab no longer uses it either (rawpy removed since 26.11.2026, 36).

## 2. Device Capabilities & Tiers

The app checks `INFO_SUPPORTED_HARDWARE_LEVEL` (FULL / LEVEL_3), `REQUEST_AVAILABLE_CAPABILITIES` (RAW, MANUAL_SENSOR, BURST_CAPTURE, LOGICAL_MULTI_CAMERA, DEPTH_OUTPUT) and the minimum frame duration for `RAW_SENSOR`.

| Tier | Requirement | Feature scope |
|---|---|---|
| **A** | raw + manual + raw burst ≥ 10 fps | full pipeline: multi-frame merge, raw live preview |
| **B** | raw (single frames/short series) | merge from a few frames, YUV preview |
| **C** | no raw | import of foreign raws only. For a capture from YUV, the app could not guarantee the authenticity |

**Device database** (remote config): The database lists quirks per device. Examples are faulty color matrices, defective shading maps, black-level problems and which lenses third-party apps can access. For the approx. 20 most important devices, there is an in-house calibration: color (ColorChecker) and lateral chromatic aberration per camera module and focus distance (dot-grid chart).

## 3. Raw Pipeline (Core, Before All Plugins)

1. **Linearization:** Black level per CFA channel (`SENSOR_DYNAMIC_BLACK_LEVEL`, otherwise static), white point, linearization table.
2. **Lens shading** via the shading map from `CaptureResult`. `STATISTICS_LENS_SHADING_MAP_MODE` must be active for this. It corrects vignetting and color shading of the smartphone lens. The mode is in **every** request (viewfinder with ring buffer, shutter, exposure bracketing). If it is missing in the request of the frame, `DngCreator` writes no GainMap (OpcodeList2) and the photo keeps dark corners (06.11.2026: the GainMap was missing in ZSL and series photos of the Pixel). Older photos without GainMap get it added during development, in the development space and during export. The app remembers the GainMap of each camera from photos that have one (key: camera ID, raw image size, color matrices of the module). It attaches the GainMap to a DNG of the same camera as OpcodeList2 (copy of IFD0 at the end of the file, `DngShading`).
3. **Aligning & merging** the burst in Bayer space, tile-based, following the HDR+ principle (Hasinoff et al. 2016). Several deliberately underexposed frames give a low-noise image with a large dynamic range and unclipped highlights. The result is a DNG with higher bit depth.
4. **Defective pixel correction.**
5. **Remove lateral chromatic aberration** (`nlg.op.chromatic`, mode `remove`, slot SENSOR): The app resamples the red and blue planes radially against green, **before** demosaicing. The values come from the calibration, from image analysis or from DNG opcodes (03, §6.2). Camera2 does not correct raw data itself.
6. **Demosaicing:** The final image uses a high-quality method (e.g. RCD). The preview uses a simpler method (Malvar-He-Cutler or 2×2 binning).
7. **Highlight reconstruction:** The app reconstructs clipped channels from the color ratios of the surroundings. It masks remaining clipping areas, e.g. for the bokeh highlights.
8. **Remove residual noise** in linear space (variance-stabilized), preserving detail. The goal is **no visible digital noise**, because the film grain comes afterwards.
9. **Color:** Camera RGB → absolute XYZ **without white balance**, via the inverted DNG color matrix (`SENSOR_COLOR_TRANSFORM1/2`, interpolation between the reference illuminants by CCT). Where available, the app adds the device calibration (root-polynomial fit on the ColorChecker).
10. **Light source estimation:** from `SENSOR_NEUTRAL_COLOR_POINT` → CCT/Duv → spectral distribution (see 02, §2.1).
11. **Geometry:** Remove the smartphone lens distortion (`LENS_DISTORTION`, `LENS_INTRINSIC_CALIBRATION`).
12. **Remove residual color fringes** (longitudinal chromatic aberration, purple fringing): `nlg.op.chromatic` at the start of the OPTICS slot (03, §6.2).

**Denoising of the raw stage, color planes (rule 5a, `denoise.py` and `develop/denoise`, 11.11.2026):** The wavelet thresholds (k · σ_l · s) hold for white noise. After demosaicing, however, color noise is correlated and coarse (2 … 8 px). Night shots showed red and magenta blotches in the shadows. This was sensor noise, not film grain (measured identical with and without grain). Therefore, for the color planes C₁ and C₂, from level 1 on, t'_l = max(t_l, k · min(median|d_l| / 0.6745, 1)) holds. The median comes from the detail plane itself on every second row and column. Without a countermeasure, this pulls the color across edges (dark branches in front of a bright sky turned cyan). Therefore an edge measure from the already denoised brightness weights it. e_l is the largest difference |Ŷ(p + a) − Ŷ(p − a)| horizontally and vertically for a = 1 … 2^l. The threshold is t_l + (t'_l − t_l) / (1 + (e_l / 2)²). In flat areas the new threshold applies. At edges the threshold of the model applies. Ŷ is already finished in the image buffer (channel 0) when the app denoises the color, so no intermediate buffer is needed. Discarded: a weight as a 1-byte plane per pixel, because engine and lab deviated from each other in rounding. Measurement: night shot Warm 400, ISO 376: color noise in dark areas (sRGB 25 … 50) from 5.6 to 3.3 levels (≈ −40 %). Day image ISO 24: color of fine branches unchanged (58.6/59.7/63.3 → 57.9/59.7/63.0). Denoising 12 MP on the emulator 0.62 s → 0.91 s, memory 24.4 bytes per pixel (limit 26), deviation engine/lab at most 2·10⁻⁶ (`raw_stage_matches_lab`).

**Upper limit (12.11.2026):** Without a limit, the rule mistook real color differences for noise in low-noise images. With the noise-free test chart (without NoiseProfile, noise model estimated from the image), the rule falsified color patches by up to 8.6 %. `test_raw_stage_recovers_scene_chromaticity` had been failing since commit 14d26d1. The app now limits the noise measure from the median to `NOISE_CAP` = 1.0 (engine `kNoiseCap`). After variance stabilization, the noise has, per the model, a spread of 1. A detail plane cannot carry more noise than that. Measurement (color noise in dark areas, sRGB 25 … 50, high-pass 16 px): night shots ISO 376 without 5a 14.1 and 15.4, with 5a 9.9 and 7.3. Branch photo ISO 84 6.6 → 4.8. Each value is identical with and without the limit. Test chart largest deviation 8.6 % → 2.5 %. Lab tests are green again (51 in `test_raw.py`). Engine against lab at most 2.5·10⁻⁶.

**Night denoising of the color (rule 5c, active again since 15.11.2026):** In very little light (single frame of the front camera, SNR in the face about 1.5), the color remained as confetti. The noise model was right (measured σ 4.37·10⁻³, model 4.46·10⁻³). The app just denoised the color too weakly, and the film amplified the remainder. A night weight w per image (median SNR via the NoiseProfile, smoothstep in log SNR between 8 and 2) blends only the color. k goes from 2 to 8, the upper limit of the noise measure from 1 to 6, and the filter uses seven instead of four à-trous levels (hole spacing up to 64, blotches up to about 128 px, levels 4 to 6 with threshold times w). The brightness stays at k = 1. At w = 0 (day), nothing changes. The user chose the strength from a comparison image. The share of pixels outside the reflectance gamut dropped from 31.5 % to 14.0 %. The implementation follows patent rules R1 to R6 (docs/39 §19.5). Constants: `STRENGTH_NIGHT`, `NOISE_CAP_NIGHT`, `LEVELS_COLOR` (engine `kStrengthNight`, `kNoiseCapNight`, `kLevelsColor`).

The result is `scene.linear` plus context metadata. **Status v1 (12 M3):** Implemented are 1 (without linearization table), 4 only as neutral clamping of blown highlights, 6 (Malvar-He-Cutler), 9 and 10 and the exposure meter. The lab (`sources/raw.py`) and the engine (`develop/raw`) follow the same rules. These steps are also plugins. A core preset per device sets their values. Users see only a few switches of them (e.g. color-aberration correction on/off).

## 4. The Virtual Camera (Core Concept)

**Physical capture and virtual exposure are decoupled.**
- The *physical* capture has only one goal: maximum image quality. The app protects highlights and minimizes noise via the burst.
- The *virtual* exposure is pure computation on calibrated linear data: film speed, time and aperture of the virtual lens.

```
Scene luminance:      L ≈ K_device · v · N_phys² / (t_phys · S_phys)        v = linear sensor value, K from calibration   [cd/m²]
Film exposure:        H = q · L · t_v / N_v²                                q ≈ 0.65                                      [lx·s]
```

H is thus directly in the units of the datasheet curves (log lx·s).

| Virtual parameter | Effect |
|---|---|
| Film ISO (fixed by the film) | anchor point on the film curve |
| Exposure compensation | **real** over- or underexposure of the film with film-specific behavior |
| Aperture | exposure, bokeh size, aberrations (glow decreases when stopping down), vignetting |
| Time | exposure, reciprocity. Phase 3: real motion blur by stacking many frames (long-exposure simulation) |
| Format (135, 6×6, 6×7, 4×5) | aspect ratio, grain scale, depth-of-field equivalence |

**Exposure modes:**
- *Automatic:* A virtual exposure meter (center-weighted or spot, as in classic cameras) aims at the speed point of the film.
- *Aperture priority* or *manual:* "Sunny 16" really works.

**Limit:** Strong virtual overexposure lifts shadows that the smartphone captured only noisily. Therefore the burst length adapts to the chosen virtual exposure.

## 5. Capture Flow

1. The viewfinder runs. On tier A a raw ring buffer fills in parallel (zero shutter lag).
2. **Highlight-protecting auto exposure:** The app chooses the physical exposure so that only a minimal share of the pixels clips. The basis is the histogram and the scene analysis, independent of the virtual exposure.
3. **Release:** N raw frames from the ring buffer and trailing frames. Motion and camera shake limit the exposure time (gyroscope-assisted). In extreme scenes, the app adds 1–2 short frames for the highlights.
4. **In the background:** merge → save DNG → render with recipe → JPEG/HEIC (optionally Ultra HDR) into the MediaStore.
5. In the gallery, "Entwicklung läuft …" (development in progress) appears with progress. A quick view is available immediately.

## 6. Preview

The live preview in camera mode has its own document: [07 – Live Preview](07-live-vorschau.md). Short version:
- Two input paths: **raw live** (tier A, exact color path) and **YUV approximation** (ISP set neutral without automatic white balance, plus device-specific linearization).
- Same presets and values as in development. Pointwise parts run as baked LUTs. Spatial effects are simplified.
- Goal: 30 fps at 1080p, adaptive quality when hot, measurable deviation from development.
- Aids that only NLG can offer: film zebra and film histogram on the curve of the chosen film.

## 7. Operating Concept

- **Viewfinder:** chosen film preset (as a film canister in our own design, see 06), lens preset with aperture ring, virtual exposure meter (needle/LED), frame counter in film-roll mode, focus by tapping and focus peaking based on the depth map.
- **Film shelf:** all film presets, with own presets in a compartment of their own. Each film has an info card with character, use cases, exposure latitude as a diagram ("Warm 400 tolerates +3 EV"), data situation (measured or reconstruction) and a link to the authenticity report.
- **Lens shelf:** character, bokeh examples, aperture range.
- **Development space:** Here you can change every plugin value (01, §2).
  - The plugins are in groups (color & tones, exposure, halation, sharpness, grain, bokeh, color fringes, geometry, print/scan). Each group shows its basic controls. Expert mode shows all values including the curve and spectrum editor.
  - Every value shows its origin (preset, own preset, changed). You can reset each value individually or group-wise.
  - You can take whole groups from other presets ("grain from S/W neutral 400").
  - You can save changes as an own preset that builds on the original.
  - A status label shows "Original" or "adjusted".
  - Also available:
    - print, scan or slide with an output preset
    - filtration in CC values and printing exposure as at the enlarger
    - push/pull
    - grain view at 100 %
    - A/B comparison between presets on the same photo
    - depth correction brush
- **Film-roll mode (optional):** 24 or 36 shots, no view until "developing". As in reality, push/pull applies to the whole roll.
- **Export:** JPEG/HEIC (P3), TIFF 16 bit, Ultra HDR (Android 14+), DNG + recipe. You can share own presets as a file.

## 8. Performance Budgets

Target values. The technical spike must verify them:

| Operation | High end | Mid range |
|---|---|---|
| Viewfinder (1080p, film + grain + bokeh approximation) | 30 fps | 24 fps |
| Controls in the development space (proxy ~3 MP) | ≤ 100 ms | ≤ 250 ms |
| Final development 12 MP, film only | ≤ 2 s | ≤ 5 s |
| Final development 12 MP, film + bokeh | ≤ 8 s | ≤ 20 s |
| Final development 50 MP, film + bokeh | ≤ 30 s (background) | – |
| Memory peak | ≤ 1.5 GB | ≤ 1 GB |
