# 07 – Live Preview in Camera Mode

## 1. Goal

The viewfinder shows live how the photo will look with the chosen film and lens preset: colors, tones, exposure behavior, grain, halation, bokeh and color fringes.

| Goal | Value (starting values, verify in the spike) |
|---|---|
| Frame rate | 30 fps high end, 24 fps mid range, never below 20 fps |
| Additional latency from processing | ≤ 1 frame (≤ 33 ms) |
| Resolution | display resolution of the viewfinder (~1080p) |
| Fidelity to development | ΔE2000 preview ↔ developed image (without grain): mean ≤ 2 for raw live, ≤ 4 for YUV approximation |

**Principle:** The preview computes with the same presets and the same resolved values as development (01, §2). It simplifies only the *how*, never the *what*. Where it simplifies, the docs describe this and the UI shows it.

## 2. Data Flow

```mermaid
flowchart LR
    CAM["Camera2 session"] -->|"preview stream<br/>raw or YUV"| IMP["Import without copy<br/>AHardwareBuffer → Vulkan"]
    CAM -->|"raw ring buffer<br/>(tier A)"| ZSL["Release without delay"]
    CAM -->|"CaptureResult<br/>by timestamp"| META["Exposure, focus,<br/>color matrices"]
    IMP --> GRAPH["Preview graph<br/>(quality level preview)"]
    META --> GRAPH
    DEPTH["Depth & matte<br/>small, every n frames"] --> GRAPH
    GRAPH --> SW["Vulkan swapchain<br/>SurfaceView, P3/sRGB"]
    GRAPH --> STAT["Statistics<br/>histogram, exposure meter, light source"]
    STAT --> AE["Exposure control of the camera auto mode<br/>(own control removed 24.11.2026, docs/22 §6)"]
    AE --> CAM
```

- **Without copy:** Frames arrive via `ImageReader` as `AHardwareBuffer` directly in Vulkan (`VK_ANDROID_external_memory_android_hardware_buffer`). The app reads YUV via `VkSamplerYcbcrConversion`.
- **Display:** `SurfaceView` with Vulkan swapchain, because it has less latency than `TextureView`. Where available, the output is in Display P3 (`VK_EXT_swapchain_colorspace`), otherwise in sRGB. The Android Frame Pacing Library (Swappy) smooths the frame rate.
- **Metadata matching the frame:** Exposure time, ISO, focus distance and color matrices come from the `CaptureResult` with the same `SENSOR_TIMESTAMP` as the image. Otherwise the brightness flickers as soon as the control changes the physical exposure. The image often arrives before its result. Therefore the camera reports the exposure at start (fixed exposure) or from partial results. The viewfinder does not wait for the data (docs/22 §6).
- **Threads:** camera callback → GPU queue for the viewfinder. LUT baking and depth run separately at lower priority and never block the viewfinder.

## 3. Two Input Paths

### A – Raw Live (Tier A Devices)

- A `RAW_SENSOR` stream at preview frame rate. For quad-Bayer sensors, the app uses the binned default mode.
- On the GPU: 2×2 binning of the Bayer mosaic → RGB at quarter resolution → same color path as in development (black level, shading, color matrix, lateral chromatic aberration).
- Without ISP noise reduction, the image is noisy in low light. A fast temporal noise filter on the GPU with motion detection reduces this.
- Advantage: Color and exposure behavior are practically identical to development.

### B – YUV Approximation (All Other Devices)

- **Set the ISP neutral:** edge sharpening off, minimal noise reduction, known tone curve (`TONEMAP_MODE_CONTRAST_CURVE` linear, otherwise gamma preset, which the app inverts), fixed color correction, ISP color-aberration correction on.
- **No automatic white balance in the ISP:** AWB off, fixed color gain. Film does no white balancing, so the viewfinder must also show the incandescent cast. NLG estimates the light source itself from the linear data (fixed, known gain).
- **Device-specific linearization LUT:** In a calibration session, the app captures pairs of raw and YUV frames of the same scene. From them it learns a 3D LUT that maps the ISP result to `scene.linear`. The device database (04, §2) distributes the LUT. It clearly raises the accuracy of the YUV path.

## 4. What Runs Live

| Plugin / step | Live implementation | Difference from development |
|---|---|---|
| Linearization | A: binning + simple demosaicing. B: linearization LUT | lower resolution, B is an approximation |
| Lateral chromatic aberration, distortion, vignetting | one shared warp with calibrated values | none |
| Remove residual color fringes | off or heavily simplified | fringes of the smartphone lens may remain visible |
| Bokeh | half resolution, gather with 32–64 samples, parametric PSF, two layers (foreground/background) | no inpainting, edges less accurate |
| Depth | small model at ~256 px, every 3–4 frames, temporally smoothed, upscaled along image edges | coarser, fusion only with focus distance |
| Glow, diffusion filter, veil | sum of blurs on the mip pyramid | kernel shape approximated |
| Add color aberrations | 4–6 spectral bands, lateral error exact, longitudinal error simplified | fewer bands |
| Film: exposure, development, pointwise part of the interimage effects | The parts of the model split it (08, §2): LUT "scene → layer exposure", three 1D curves "log H → dye amount" with push and contrast as uniform values. The app bakes them from the exact model | LUT error checked (08, §3) |
| Interimage effects, spatial part | small unsharp-masking kernel in the density | approximated |
| Halation | blur chain at ¼ resolution on bright exposures, weighted red/green, from the previous frame (08, §4) | kernel shape approximated, one frame offset |
| Grain | texture banks at display scale, blended by density and layer | statistically equal, not pixel-identical |
| Print/scan, output | 3D LUT "dye amounts → output" (scan or print + projection), display transform | lab automatic uses the statistics of the last frame |
| Reciprocity | pointwise, when the virtual time is long | none |

**Grain in the viewfinder:** By default, every frame gets a new grain pattern, as with cinema film. A stationary pattern over a moving image looks like a dirty display. You can hide the grain in the viewfinder. The photo gets it anyway.

## 5. Exposure in the Viewfinder

- **Physical exposure:** An own control sets time and ISO (`SENSOR_EXPOSURE_TIME`, `SENSOR_SENSITIVITY`) and protects the highlights, exactly as during capture (04, §5).
- **The display shows the virtual exposure.** The app scales every frame by the ratio of virtual to physical exposure (from the metadata matching the frame). If the control changes the physical exposure, the viewfinder image still stays calm.
- Exposure compensation, virtual aperture and time take effect immediately, because they are just a scale factor in front of the film LUT.

## 6. Live Changes

| Change | Reaction |
|---|---|
| Virtual exposure, aperture, focus | immediately (uniform values) |
| Controls that only change uniform values (grain strength, halation strength, bokeh strength, color-aberration strength) | immediately |
| Push/pull, development contrast | immediately (uniform values per layer, 08, §2) |
| Values that affect a LUT (curve shapes, spectra, filtration, printing lights) | The app rebakes the LUT in the background (target ≤ 30 ms). Until then, the old LUT stays visible |
| Switch preset (swipe in the viewfinder, film shelf) | cross-fade over ~150 ms. The app prebakes the LUTs of the neighboring presets in the shelf, so that switching works without waiting (implemented in the preset carousel, docs/17) |
| Light source (automatic) | temporally smoothed with hysteresis, so that the color does not pump. The app rebakes the LUT only on a clear change |

## 7. Aids (Analog in Spirit)

- **Film zebra:** The preview knows the exposure of each film layer (`film.exposure`). It can therefore show where parts of the image land on the film curve. It marks areas in the toe (detail in the shadows is lost) or in the shoulder (for slide film: blown out). Separately, an indicator warns when the **sensor** clips. Normal zebras show only the latter.
- **Film histogram:** Histogram of the exposure over the film curve of the preset, with exposure latitude ("Warm 400: still +3 EV reserve").
- **Exposure meter** in the style of an analog camera (needle/LED) with virtual time and aperture.
- **Focus peaking** on the scene light before the film. Optionally, the depth map with plane of focus.
- **Before/after split** by swiping, and the status label "Original" / "adjusted".
- **Frame lines** of the virtual format (3:2, 6×6, 6×7, 4×5).

## 8. Time Budget per Frame

High end, 1080p. These are estimates. The spike must measure them.

| Step | GPU time |
|---|---|
| Input (binning/demosaicing or linearization LUT) | ~1.5 ms |
| Warp: lateral chromatic aberration, distortion, vignetting | ~1 ms |
| Depth (amortized, ~15 ms every 4 frames, preferably on the NPU) | ~4 ms |
| Bokeh (½ resolution, 48 samples) | ~6 ms |
| Glow, diffusion, veil (pyramid) | ~1.5 ms |
| Add color aberrations (4 bands, only when active) | ~2 ms |
| Film: LUT scene→density, halation, grain, LUT density→output | ~3 ms |
| Display transform, aids | ~1 ms |
| **Total** | **~20 ms** |

## 9. Adaptive Quality & Thermals

There are four preview levels (L0 full to L3 minimal). A controller observes the GPU time per frame and the thermal headroom (`PowerManager.getThermalHeadroom()`). It steps down in this order:

1. fewer bokeh samples, bokeh at ¼ resolution
2. compute depth less often
3. color aberrations with fewer bands, then as an RGB approximation
4. render at 720p and upscale

**HQ preview in the viewfinder** (addendum 22.11.2026, docs/09 §4.1): The switch is a flag next to the levels, not a fifth level (`PreviewEffects.of(tier, hq)`).
- Off: Lateral chromatic aberration, halation, adjacency effects, bloom and the light-source blocks (glow, diffusion, veil) are off at every level. What remains are film tables, grain, bokeh (own switch) and the Mackie lines of the Sabattier effect.
- Off takes precedence over "live preview" (energy saving to maximum) and over the control. The surface (`surfaceScale`) still follows the level, so the control may shrink it.
- Why the adjacency effects are off as well: They are the most expensive prepass in the viewfinder. The control sacrifices them first anyway (L1), and they are barely visible on the phone display. A "cheap viewfinder" without them matches the intention. The Mackie lines stay, because they make up the Sabattier look.
- The photo never changes.
- App default: off. The engine itself stays on via the C API. The `ViewfinderController` sets it to the app default when it creates the engine.
- With HQ off, the control skips L1 in both directions (L0 → L2 → L3, upward L3 → L2 → L0). Reason: L1 then only switches off adjacency effects that are already missing (`QualityGovernor.stepDown/stepUp`, levels count as equal when `PreviewEffects.of` is equal). There is no empty level change.

**The film LUT is never switched off.** It is the core of the product and costs the least. If the viewfinder is still and nobody operates it, the frame rate drops to 15 fps to save battery.

## 10. Fallbacks

- If the GPU performance is not enough for live bokeh, the viewfinder shows film and grain live. The bokeh then appears in the instant view right after capture. The viewfinder says so.
- Devices without raw (tier C) have no camera mode (04, §2).

## 11. Tests

- **Preview ↔ development in the device lab:** Capture a scene, compare the last viewfinder frame with the developed image (without grain), ΔE targets from §1.
- **LUT error:** When the app bakes a LUT, it automatically checks the result against the exact path. The Python reference model provides the reference for this and fixes LUT size and shaper.
- **Stability:** Brightness and color must not flicker when the app readjusts the physical exposure and the light source (measurement over image sequences).
- **Endurance run:** 10 minutes of viewfinder without throttling below L1 on the reference devices.

## 12. Placement in the Roadmap

| Phase | Scope |
|---|---|
| 1 | YUV approximation, film LUTs, grain banks, halation approximation, virtual exposure, exposure meter, preview ↔ development test |
| 2 | raw live, live bokeh with depth, color aberrations, film zebra and film histogram, adaptive quality, device-specific linearization LUT |
| 3 | HDR viewfinder for slide mode, further aids |
