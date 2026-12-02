# 08 – Performance Review of the Live Preview (Energy)

First review after building the film simulations (as of 24.10.2026). Focus: **energy efficiency of the live preview**. The basis is the reference model (`lab/`) and the live preview plan (07). Measurements on devices are still outstanding. §7 contains a protocol for them. All performance and energy figures in §5 are orders of magnitude until someone measures them on devices.

## 1. Result in Brief

- **The film part of the preview is cheap if built correctly.** It needs:
  - one merged full-frame pass
  - tables totaling ≈ 1.2 MB
  - per pixel ≈ 100 arithmetic operations and 6–8 texture fetches
  - ≈ 12–15 MB of memory traffic per 1080p frame instead of ≈ 48 MB with separate passes (§4, §5)
- **Accuracy measured:** The recommended chain deviates from the exact reference model by ΔE2000 ≈ 0.2 on average (95th percentile ≤ 0.6, black-and-white ≤ 0.07). The target from 07 (≤ 0.5) is met, even when push and contrast change only via uniform values (§3).
- **Most important decision:** The table "scene → layer exposure" must lie in the grid of the spectral model (brightness of the strongest channel plus two color ratios). An ordinary 3D grid in log-RGB is 15 to 35 times less accurate at the same size (ΔE 1.2–2.9 instead of 0.07–0.08 on the color chart). A 3×3 matrix or root polynomials are not enough (ΔE 2.5–6).
- **Number formats:** fp16 is uncritical everywhere. An intermediate image in R11G11B10F tolerates the exposure (max. ΔE 0.6) but not the dye amounts (max. ΔE 2.0). With the merged pass there is no full-frame intermediate image.
- **Energy:** The film part is small compared to camera and display. The biggest levers are merging, viewfinder resolution, frame rate and clock selection via ADPF (§6). The device measurement (§7) must confirm this.
- **Found and fixed along the way:** Very bright, saturated light colors (LEDs, neon) got different spectra per pixel in the reference model (metamer jumps). Now they take the spectral shape of the brightest still reachable reflectance, and the model scales them. The result is continuous and unambiguous (lab test).

## 2. What the Preview Really Has to Compute per Pixel

The reference model splits the film chain into parts with very different costs. For the preview it matters which parts are pointwise and how many input dimensions each part has:

| Part | Plugin | Kind | Input → output | Live implementation |
|---|---|---|---|---|
| A | film-exposure (+ reciprocity) | pointwise, spectral | scene RGB → 3 layer exposures | LUT (see §3) |
| – | halation, irradiation, adjacency | spatial | exposure or density | ¼ resolution or small kernel |
| D | develop | pointwise, **1D per layer** | log H → dye amount | three 1D curves. Push and contrast as uniform values |
| – | grain | random, spatial | dye amount | texture bank |
| B | scan or print + projection | pointwise, spectral | 3 dye amounts → display RGB | 3D LUT |

Conclusions from the model:
- **Push/pull and development contrast need no new baking.** The push table is per layer a shift in log H, a factor and a fog offset before or after the 1D curve. These are six to nine uniform values. Plan 07 provided a rebake for this. This rebake is dropped.
- **Reciprocity is pointwise and per layer a 1D function of the illuminance** (02, §2.3). In the preview it costs a table with 64 values per layer. It runs only if the virtual time is longer than ~1 s.
- **Exposure, aperture, time** are a factor in front of A (07, §5).
- Rebaking is needed only on changes to spectra, curve shapes, output preset, light source or printing lights.

## 3. Measurements on the Reference Model: LUT Size and Number Format

Tools: `lab/tools/perf_lut.py`, `perf_stage_a.py`, `perf_chain.py`. Test set per film: color chart (24 patches) in an exposure series −5 … +6 EV in half steps (552 samples) and 6000 random colors over ±6 stops. The random colors are deliberately often extremely saturated. For natural subjects the color chart is more meaningful. The measured value is ΔE2000 of the finished image against the exact path. The test films are Warm 400, Blaugrün 100, Kino Nacht 400 (with Cinema Print) and S/W neutral 400.

**A – Scene → layer exposure** (development and output exact):

| Variant | Color chart: mean / p95 | Random: mean / p95 |
|---|---|---|
| 3×3 matrix | 4.1–6.2 / 12.6–17.6 | 4.9–6.9 / 16–20 |
| root polynomial 3rd degree (13 terms) | 2.5–3.5 / 8.6–13.9 | 3.7–4.9 / 14–18 |
| 2D chromaticity table × brightness | – | all samples: 3.3–4.4 / 13–16 |
| 3D table 33³ in log-RGB | 1.2–2.9 / 3.6–11.6 | 1.3–3.3 / 4.3–15 |
| 3D table 65³ in log-RGB | – | all samples: 0.5–1.0 / 2.1–4.6 |
| **Model grid 3 × 17³** | 0.22–0.28 / 0.81–0.99 | 0.42–0.57 / 1.2–1.8 |
| **Model grid 3 × 33³** | **0.07–0.08 / 0.24–0.29** | **0.12–0.14 / 0.30–0.42** |

Why: The spectral model maps RGB to a spectrum via the brightness of the strongest channel and two color ratios, with one table per strongest channel. In this grid the layer exposure is smooth. In the log-RGB grid the sample points lie too far apart in the color direction. The exposure is also not simply proportional to the scene brightness, because the spectral shape depends on the brightness. This is why the 2D chromaticity table fails. Outside the range s_min … reachable brightness, scaling is exact. For this the shader needs a small 2D table "reachable brightness" per strongest channel (3 × 64², 24 KB).

Edge case: 0.3–0.4 % of the random colors deviate by more than ΔE 2. These are very bright, deep blue or deep red light colors beyond any reflectance. There RGB does not fix the long-wavelength part of the spectrum (metamerism). Even small differences in the reconstruction change the exposure of the red layer. Natural surface colors (color chart) stay below ΔE 1.1.

**B – Dye amounts → output** (3D table, trilinear):

| Size | Mean | p95 | Max |
|---|---|---|---|
| 17³ | 0.27–0.53 | 0.57–1.38 | 1.3–3.0 |
| **33³** | **0.07–0.14** | **0.20–0.35** | 0.38–1.15 |
| 65³ | 0.02–0.04 | 0.04–0.12 | 0.10–0.34 |
| 33³ with fp16 entries | like 33³ | like 33³ | like 33³ |

Trilinear interpolation is enough. The GPU's hardware filtering can then read the table (one texture fetch). Tetrahedral interpolation in the shader is not needed.

**Number formats for intermediate values:**

| Format | Mean | Max |
|---|---|---|
| fp16 for exposure and dye amounts | 0.003 | 0.03 |
| fp16 for dye amounts only | ≤ 0.011 | ≤ 0.10 |
| R11G11B10F for the exposure (linear, relative to the gray card) | 0.06–0.07 | ≤ 0.59 |
| R11G11B10F for dye amounts | 0.11–0.25 | ≤ 2.0 |

**Recommended chain end to end** (A: model grid 3 × 33³, D: three 1D tables with 1024 entries, B: 33³, everything fp16):

| Film | Standard: color chart mean / p95 | Push +1 and contrast 1.2 as uniform values only: color chart mean / p95 |
|---|---|---|
| Warm 400 | 0.18 / 0.56 | 0.13 / 0.41 |
| Blaugrün 100 | 0.18 / 0.41 | 0.19 / 0.41 |
| Kino Nacht 400 → Cinema Print | 0.20 / 0.51 | 0.19 / 0.55 |
| S/W neutral 400 | 0.03 / 0.10 | 0.05 / 0.26 |

Random colors are at 0.05–0.25 on average and ≤ 0.57 at the 95th percentile.

**Memory demand of the tables:** A 3 × 33³ × RGBA16F = 862 KB, reachability 24 KB, D 3 × 1024 × fp16 = 6 KB, B 33³ × RGBA16F = 287 KB, together ≈ 1.2 MB per preset combination. For prebaking the neighboring presets in the shelf (07, §6) that means ≈ 2.4–3.6 MB. Baking on the GPU needs ≈ 140,000 spectral evaluations (A and B), ≈ 0.2 GFLOP, and takes a few milliseconds.

## 4. Pass Structure

Goal: as few accesses to main memory as possible. On tile-based mobile GPUs (Mali, Adreno, PowerVR, Xclipse) every pass over a full image costs bandwidth. It also keeps the GPU awake longer.

**Recommended: one merged full-frame pass plus a small halation branch with one frame of offset.**

```mermaid
flowchart LR
    CAM["Camera frame N<br/>YUV/raw, without copy"] --> F["Full-frame pass (fragment shader)<br/>linearization → ×exposure → A → + halation(N−1)<br/>→ D (1D + push uniforms) → grain → B → display"]
    F --> SW["Swapchain<br/>SurfaceView overlay"]
    F -->|"bright exposure, ¼ resolution"| Q["Halation branch (compute, ¼ … 1/16)<br/>blur pyramid"]
    Q -->|"for frame N+1"| F
    F -->|"⅛ resolution"| S["Statistics: film zebra, histogram,<br/>exposure meter, light source"]
```

- **Halation from the previous frame:** The shader takes the halo from the ¼ exposure of frame N−1. A 33 ms offset is not noticeable with a soft halo. The full intermediate image of the exposure (write and read, 2 × 8.3 MB at 1080p) is not needed. In fast pans over light sources the halo can lag one frame. If that is visible, the pipeline inserts an own early ¼ pass for the halation (measurement in the spike).
- **Implemented (docs/12, status M4):** The halo comes from the current frame. A small prepass reads the camera image directly at ¼ resolution. So there is neither a full intermediate image nor an offset in pans.
- **Fragment instead of compute shader** for the full-frame pass: The output stays in the GPU's tile memory until the GPU writes it.
- **Statistics from the ¼ image** (film zebra, film histogram, exposure meter, light source estimation) instead of an own full-frame pass.
- **SurfaceView instead of TextureView** (07, §2): The display controller places the viewfinder image as an overlay. TextureView would force an additional GPU composition (read and write of a full frame per frame).
- **Optics effects** (bokeh, glow, color aberrations) stay separate passes at reduced resolution (07, §4). They are optional. They step down first when the device is warm (07, §9).

## 5. Bandwidth and Energy per Frame

1080p viewfinder (1920 × 1080 = 2.07 MP), 30 fps, film part only.

| Variant | Memory traffic per frame | at 30 fps |
|---|---|---|
| Naive (07, several full-frame passes: exposure and dye amounts as intermediate images in RGBA16F) | input 3.1 MB + 2 × (16.6 + 16.6) MB + output 8.3 MB + halation ~3 MB ≈ **48 MB** | ≈ 1.4 GB/s |
| Merged, intermediate images in R11G11B10F | 3.1 + 2 × (8.3 + 8.3) + 8.3 + 3 ≈ **31 MB** | ≈ 0.9 GB/s |
| **Recommended:** one full-frame pass, halation from frame N−1 in ¼ | 3.1 + 1.0 + ~2 + 1.0 + 8.3 ≈ **15 MB** | ≈ 0.46 GB/s |
| Recommended + viewfinder at display size of the image crop (e.g. 1440 × 1080 at 4:3) | ≈ **11.5 MB** | ≈ 0.35 GB/s |

Tables (LUTs, curves, grain tiles) together < 0.7 MB, sit in the GPU cache after the first frame and hardly matter in the memory traffic.

**Energy (order of magnitude, to be measured):**
- Memory traffic: LPDDR5 ≈ 3–5 pJ/bit including interface, i.e. ≈ 25–40 pJ/byte. The recommended variant saves ≈ 1 GB/s compared to the naive one. That is ≈ 25–40 mW.
- Computation of the merged pass (linearization ≈ 15, A ≈ 30, D ≈ 20, grain ≈ 15, halation ≈ 6, B and output ≈ 10): ≈ 100 operations and 6–8 texture fetches per pixel, at 62 MP/s thus ≈ 6 GOp/s. That is little for mobile GPUs. The energy depends mainly on the clock level of the GPU. It also depends on how long the GPU is awake per frame.
- Classification: Camera sensor and ISP in preview operation and the display together typically need 1–2 W. The film part must cost **≤ 10 % extra** compared to a pure pass-through preview (target value for the measurement in §7).

## 6. Saving Measures, Ordered by Effect

| No. | Measure | Effect | Effort |
|---|---|---|---|
| 1 | **One merged full-frame pass** (fragment shader) instead of separate passes with intermediate images | memory traffic ≈ −65 % (§5) | medium |
| 2 | **Halation from frame N−1** at ¼ resolution | saves a full intermediate image of the exposure | low |
| 3 | **Viewfinder resolution = visible image crop**, not sensor or stream resolution. Request a matching camera stream (e.g. 1440 × 1080 at 4:3) | pixels −25 % and more | low |
| 4 | **Couple the frame rate to the state:** 30 fps when operating, 15 fps with a still viewfinder (07, §9), 60 fps only on request | energy linear in frame rate | low |
| 5 | **Leave clock selection to the system:** ADPF performance hints (`PerformanceHintManager`, target time per frame), no sustained performance mode | GPU runs at the lowest clock level that manages the frame | low |
| 6 | **fp16 in the shader** for all steps that tolerate it per §3 | double throughput and half the register load on mobile GPUs | low |
| 7 | **Hardware filtering of the 3D LUT** (trilinear) instead of tetrahedral in the shader, if §3 allows it at 33³ | one texture fetch instead of four | low |
| 8 | **Push, contrast, exposure, grain and halation strength as uniform values** (measured without loss of accuracy, §3). Rebake only on curve, spectra and output changes, on the GPU (≈ 0.2 GFLOP, a few ms) | no baking when moving the most common controls | low |
| 9 | **Statistics (zebra, histogram, meter, light source) from the ¼ image** | no own full-frame pass | low |
| 10 | **SurfaceView overlay** instead of TextureView, camera buffer without copy (07, §2) | one full frame less to read and write per frame | already planned |
| 11 | **Grain from tiled texture banks** with random offset per frame (07, §4). Use procedural grain only if measurements show the ALU is cheaper than the texture fetch | low | low |
| 12 | **Prebaking at low priority.** Keep the LUTs of the neighboring presets in the shelf (07, §6). Cache them on disk between app starts | no baking on opening | low |

What is not saved: The film LUTs always stay on (07, §9). They are the core and cost the least in the merged pass.

## 7. Measurement Protocol for Devices

**Devices:** one each from high end (reference: Pixel with on-device power monitor, ODPM), upper mid range and mid range. Use at least one Mali and one Adreno device.

**Setup:**
- fixed scene (light box with color chart, 1000 lx)
- device lying free without a case
- 23 ± 2 °C room temperature
- airplane mode
- display brightness fixed (200 cd/m²)
- battery 60–90 %
- start at a case temperature < 30 °C
- 1 minute settling, then measure for 10 minutes

**Configurations** (3 runs each):

| No. | Configuration |
|---|---|
| K0 | system camera app, preview |
| K1 | NLG, preview without film (pass-through) |
| K2 | film LUTs (A, D, B) without grain and halation |
| K3 | K2 + grain |
| K4 | K3 + halation (frame N−1) |
| K5 | full level L0 with bokeh and depth |
| K6 | K4 with intermediate images in RGBA16F (counter-check of the bandwidth calculation) |

**Measured quantities:**
- Power per rail via Perfetto (`android.power`, ODPM: GPU, DDR, CPU cluster, display, camera) or battery current (`BatteryManager.BATTERY_PROPERTY_CURRENT_NOW`) on devices without ODPM.
- GPU time per frame (p50/p95) and GPU clock (Android GPU Inspector or Perfetto GPU counters), dropped frames.
- Thermals: `PowerManager.getThermalHeadroom()` and case temperature after 10 minutes, time of the first step-down (07, §9).

**Evaluation:**
- Extra cost of the film = K4 − K1 (target ≤ 10 %).
- Total K5 compared to K0 (target ≤ 25 %).
- Bandwidth effect = K6 − K4.

The results go into this document as a section "Measurement".

## 8. Implementation in the Lab: Preview Chain

The lab has the recommended chain from §3 and §4 as its own computation mode (`lab/nlglab/preview.py`). It is the template for the shader in M2 (docs/12). It delivers the reference tables for the engine's parity tests.

**Structure:** `bake()` creates all tables from the exact model once per preset combination, scene light and viewfinder size. `PreviewRenderer` then only computes with these tables and uniform values, in the same order as the merged pass:

| Step | Table | Uniform values (without new baking) |
|---|---|---|
| Scene → model RGB | 3×3 matrix (illuminant adaptation) | – |
| A: model RGB → ln H | `a_lut` 3 × 33³ × RGBA16F, `a_reach` 3 × 64² | exposure (EV, EI) |
| Reciprocity | `recip` 3 × 512 (failure function over log E) | exposure time, strength |
| Halation | – (downscaled red channel, frame N or N−1) | strength |
| D: log H → dye amount | `d_curves` 3 × 1024 | push (push table in the manifest), contrast |
| Grain | `grain_tex` 3 × 256² (mean 0, spread 1), `grain_sigma` 3 × 32 | strength, new pattern per frame |
| B: dye amount → output | `b_lut` 33³ × RGBA16F | scan: filtration, brightness, output curve. Projection: brightness, stray light |

For scan, B contains only the reconstructed exposure e. Filtration, brightness and the logistic output curve are uniform values. The lab automatic ("integrate-to-gray") takes its statistics from the downscaled image. Rebaking happens only for:
- a different preset
- a different scene light
- different spectra or curves
- different printing lights (Cinema Print)
- a different viewfinder size (only for the grain bank)

The lab drops blurs below half a pixel (irradiation, adjacency effects, scanner optics), as in the viewfinder. Dynamic mapping and scan sharpening exist only in development. The manifest notes them as a remark.

**Creative blocks (13, status K1):**
- Table A includes attachment filters. They cost nothing.
- A graduated filter needs a second table A (+842 KB) and a mask.
- Aging acts as three further uniform values per layer in D.
- Light leak is a ¼ texture (`leak`). The shader adds it to the exposure.
- Multiple exposure adds the stored exposure of the first shot.
- Light sources run as a blur on the scene light (mip pyramid).
- Cinema print (since K2): B is split into dye amount → print log H (3D), print curves (1D) and print → projection (3D). That costs one more texture fetch, turns the printing lights into uniform values and lowers ΔE on average from 0.2–0.33 to 0.03–0.15.

**Export for the app:** `python -m nlglab preview-export --film warm400 --width 1440 --height 1080` writes `manifest.json` (uniform values, axes, formulas, memory layout) and one `.bin` file per table (fp16, little endian). Together ≈ 1.5 MB, of which 384 KB grain bank. In the test the renderer reads the same files back in and delivers bit-identical images.

**Measured** (color chart 454 × 306 px, without grain, ΔE2000 against the exact path, `python -m nlglab bench`, tests in `lab/tests/test_preview.py`):

| Film → output | EV 0: mean / p95 | EV +1.5 | EV −2 | Push +1, contrast 1.2 (uniform) |
|---|---|---|---|---|
| Warm 400 → Neutral-Scan | 0.06 / 0.11 | 0.09 / 0.17 | 0.04 / 0.09 | 0.12 / 0.29 |
| Kino Nacht 400 → Cinema Print | 0.23 / 0.54 | 0.33 / 0.62 | 0.18 / 0.74 | 0.21 / 0.40 |
| Blaugrün 100 → light table | 0.07 / 0.16 | 0.13 / 0.21 | 0.04 / 0.18 | 0.09 / 0.22 |
| S/W neutral 400 → Neutral-Scan | 0.05 / 0.08 | 0.06 / 0.16 | 0.01 / 0.04 | 0.07 / 0.19 |

- All values are below the target from 07 (≤ 0.5 on average). The cinema print is highest because B holds two characteristics (negative and print) in one table there. 65³ would halve that but costs 2.2 MB.
- **Grain:** The spread of the image on a gray area matches the exact grain within ±1 % (color and black-and-white, 256 and 1024 px width).
- **Halation N−1:** The halo follows a light source with one frame of offset (test). The measurement on the device decides whether that is visible in pans (§9, point 4).
- **Computation time in Python:** 1.0–1.2 µs per pixel instead of 11–14 µs (10–14×). The many numpy passes limit the CPU replica. What matters is the shader (≈ 100 operations and 6–8 texture fetches per pixel, §5). Baking in Python takes ≈ 15 s, almost all of it for the 107,811 spectral evaluations of A. On the GPU it is ≈ 0.2 GFLOP (§3).

## 9. Next Steps

1. **Vulkan spike** with the merged pass (A, D, B, grain, halation N−1) on one Mali and one Adreno device. Tables come first from `nlglab preview-export`. Afterwards bake them on the device and check them against the export.
2. **Measurement per §7.** Enter the results here. Confirm or adjust the target values.
3. **Preview ↔ development** in the device lab against the reference model (07, §11).
4. **Evaluate the halation offset** in fast pans over light sources (§4, §8).
5. Then measure optics effects (bokeh, depth). We expect them to be more expensive than the film part (07, §8).
