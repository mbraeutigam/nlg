# 32 – Viewfinder: Speed and Battery (Deep Dive)

Plan dated 7.11.2026.

> **Note 24.11.2026:** Own exposure (docs/22 §6), metering modes and animal detection (docs/30) were removed. The sections about them (meter grid evaluation, face detection by metering mode, `nlg-detect` for animals, `nlg-meter` with gain) are history.

**Reason:** The viewfinder image stutters during motion, especially with S/W neutral 400.

**User's requirement:** Battery takes priority over preview quality. The photo (development) stays unchanged, savings are made only in the viewfinder.

Basis:
- docs/07 §8–9 (time budget, quality levels)
- docs/19 (heat and power, plan of 3.11.)
- docs/22 §6 (own exposure, removed 24.11.2026)
- docs/30 (metering modes, removed 24.11.2026)

## 1. What happens per frame (status today)

| # | Step | Where | Suspected cost |
|---|---|---|---|
| 1 | Camera delivers viewfinder buffer (up to 1920 × 1440) **and** full raw (4080 × 3064, 16 bit) for the ring buffer, 30 fps | ISP, memory | ≈ 750 MB/s memory traffic for raw alone (docs/19), permanently |
| 2 | Import buffer (AHardwareBuffer → Vulkan) | CPU | small |
| 3 | Draw meter grid 64 × 48 and read it back **every frame**, `grid_meter` with quantile (sorting) on the CPU | GPU + CPU | small, but every frame |
| 4 | Halation and adjacency effects: own passes before the film | GPU | medium |
| 5 | Film shader at **full surface size** (display, e.g. 1344 × 2016 for the 2:3 area) | GPU | large |
| 6 | `vkQueuePresentKHR`, then **`vkWaitForFences` on the camera thread**, only then does the buffer go back to the camera | CPU waits | serializes camera, CPU and GPU |
| 7 | Display runs at its own rate (up to 120 Hz) | panel | unnecessarily high for 30 fps content |

**What the film shader does per pixel** (`film_common.glsl`):
- A table with `asin` and `sin`, reciprocity, D curves, B table (3D), output.
- With S/W neutral (B/W paper) additionally four exposures, each `pow(10, …)`, two emulsions, `pow` and `exp` and paper curves.
- Plus the creative blocks and, below 100%, the neutral reference (docs/27).

**Suspected cause of the stutter:**
- Step 5 is too expensive at full surface for paper outputs.
- Step 6 turns this into stutter: Every frame that takes longer than the budget stops the camera.
- During motion the image content changes strongly, which costs additional bandwidth (halation, adjacency effects). The stutter is also more noticeable during motion.

No measurement of these suspicions exists yet. Phase 0 takes care of that.

## 2. Goals and acceptance

| Quantity | Goal |
|---|---|
| Frame time viewfinder (GPU), S/W neutral 400, when panning | p95 ≤ 12 ms (to be measured today) |
| Dropped frames when panning | < 1% at 30 fps |
| Power consumption with the viewfinder open, at rest | at least −40% compared with the baseline |
| Power consumption while operating | at least −25% |
| Viewfinder open for 10 minutes | thermal state at most LIGHT |
| Color fidelity viewfinder to photo | ΔE2000 mean ≤ 1.0, 95% quantile ≤ 2.5 (today ≈ 0.5) |
| Photo | unchanged (bit-identical), shutter lag during operation unchanged |

## 3. Phase 0: Measuring (basis for everything else)

**Tools on the Pixel:**
- **Perfetto:**
  - GPU frequency and utilization, CPU scheduling, frame timeline of the SurfaceView.
  - Energy per rail, via the data source `android.power` (the Pixel's ODPM: CPU clusters, GPU, DDR, camera/ISP, display).
- **Extend engine stats:**
  - GPU time per pass via Vulkan timestamps: metering, halation, edges, film.
  - CPU wait time at the fence.
  - p50 and p95 instead of only the moving mean.
  - Dropped camera frames.
  - The camera report shows this.
- **Extend `PowerMeasurement`** (docs/19): new phases `bwneutral`, `cinema`, `pan` (device on a turntable or repeated panning by hand), `nometer`, `nohalo`, `scale75`, `scale50`, `lut` (from phase 2).

**Measurement matrix** (3 minutes each, cable disconnected, screen brightness fixed at 50%, room temperature noted):

| Scenario | Film | State |
|---|---|---|
| Rest | Warm (scan), Kinokopie (print copy), S/W neutral (paper) | phone lies still |
| Panning | the same | pan evenly |
| Blocks off individually | S/W neutral | ring, halation/edges, metering, half surface, 15 fps |

**Result:** a table with ms per pass and mW per rail. From it follows the order of phases 1 to 4. If something costs hardly anything, the step is dropped.

## 4. Phase 1: Quick, safe measures

1. **Tie the display rate to the content:** `Surface.setFrameRate(30, FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)` or `ANativeWindow_setFrameRate` with the camera's frame rate (30, 15 at rest). The LTPO panel can then run at 30 Hz instead of 120 Hz. By experience one of the biggest items on the display, without any loss of quality.
2. **Meter less often:** Grid and readback only every third frame (10 Hz). The own exposure (removed 24.11.2026) smoothed with τ = 0.6 s anyway. `viewMeter` for the photo takes the last value. Exception: Moving objects (docs/30 §3, removed) measured every frame.
3. **Smaller surface as the default:** `surfaceScale` 0.75 already at level L0. The display controller upscales for free. With battery priority this is the base setting. 1.0 only on explicit request (§8).
4. **Smaller viewfinder stream:** at most 1440 × 1080 instead of 1920 × 1440. This saves bandwidth in the ISP and on import. The viewfinder shows fewer pixels anyway.
5. **Halation and adjacency effects:**
   - In the viewfinder at ¼ resolution and only recomputed every second frame. In between the old halo image is reused. The halation is soft. The offset is hardly noticeable when panning.
   - Adjacency effects off in the viewfinder. At screen size they hardly have an effect anyway.
6. **Rest deeper** (docs/19 §3): After 5 s at rest the rate is 15 fps. After 30 s without motion of the phone (gyroscope) it is 10 fps. On operation or motion it is immediately 30 fps.

## 5. Phase 2: Preview LUT (biggest lever for speed and battery)

**Idea:** The whole color chain of the film depends per pixel only on its color:
- scene → A, reciprocity, D (with push and contrast), B, output.
- paper with toning, Sabattier without Mackie lines, strength (docs/27).

It can be baked once into a table for the current settings. The viewfinder then reads only this table per pixel.

- **Form:** 1D shaper curve (log2 of the linear brightness over −12 … +4 EV) plus a 3D table 33³, on strong devices 49³. Input is the camera image (sRGB-encoded) with the frame's exposure: The exposure only shifts the input of the shaper curve, the table stays.
- **Baking:** with the existing film shader via `OffscreenRenderer`. The input image is the table's grid (33³ ≈ 36,000 points as a 192 × 192 image), about 1 ms on the GPU. This makes the parity exact except for the grid spacing.
- **Rebaked on:** film change, controls (push, contrast, strength, brightness, shadows …), scene light. The exposure (EV, formerly also own exposure) does not count, it runs via the shaper curve. When dragging a control, at most 15× per second, in between the old table stays.
- **What does not fit in the table (location in the image):**
  - Halation: own pass as today, added in the table's input quantity. Approximation: The halation is converted to the exposure before the table.
  - Graduated filter, light leak, dodge/burn: the mask modulates the input of the shaper curve (EV per pixel). For the graduated filter with filter we bake two tables and mix by the mask, as today between the two A tables.
  - Double exposure, Mackie lines and adjacency effects have no table form: If one of them is on, the full shader runs as today. These cases are rare in the viewfinder.
- **Expectation:** The film pass drops to about one 3D texture access per pixel. With paper outputs the gain is largest. The gap to the photo stays small because the same shaders bake.
- **Check:**
  - Parity test table against full shader on the lab color charts, per output type: ΔE2000 mean ≤ 1.0, p95 ≤ 2.5.
  - Repeat the measurement of phase 0.

## 6. Phase 3: Frame cadence and waiting

1. **No waiting on the camera thread:** two frames in flight at the same time.
   - The camera buffer (Image) is only released when its fence signals, at the next frame or via a small release thread.
   - For this the ImageReader needs 1–2 more buffers (`MAX_IMAGES`).
   - A slow frame then delays only itself, not the next camera frame.
2. **Frame pacing:**
   - `VK_KHR_present_wait` / `VK_GOOGLE_display_timing` where available, otherwise FIFO.
   - The camera timestamp as presentation time, so the frames arrive evenly instead of in bursts.
3. **Readback without stall:** Meter grid and detection image into a ring of 2–3 readback buffers. The buffer from the previous time is read, without waiting for the GPU.
4. **CPU per frame:**
   - Quantile in the meter grid with a fixed histogram method instead of `nth_element` on copies.
   - No allocations in the frame path (reuse vectors).
   - Hint session with real working time.

## 7. Phase 4: Camera and memory traffic (battery)

Implementation of docs/19 §3, now with measured values:

1. **Throttle the raw ring buffer:**
   - When operating, raw only every second frame, via a repeating burst of requests with and without a raw target. This roughly halves 750 MB/s.
   - At rest (15 fps or phone lying still) ring completely off. On the first operation it comes back immediately.
   - Shutter release without ring becomes a single frame with a short delay (docs/19 §4).
2. **Raw statistics** (HDR choice): once per second instead of every 15 frames, only with HDR automatic.
3. **Face detection:**
   - SIMPLE instead of FULL if metering mode and autofocus need no eyes.
   - Off with metering mode image center, average or protect highlights with autofocus "Nur Mitte" (center only).
4. **Animal detection** (docs/30 §4, removed 24.11.2026): 4 Hz instead of 6 Hz, at rest 1 Hz.

## 7a. Threads (multithreading)

**Finding:** Almost everything runs on the one `HandlerThread` "nlg-camera", strictly one after the other:
- Camera results: exposure per frame, faces, focus, scene light.
- Viewfinder frame: `viewfinder.frame` with import, Vulkan recording, submitting, presenting and **waiting at the fence**, plus readback and metering.
- Raw ring buffer: fetch image, every 15 frames `statsOf` over a 12 MP raw (histogram on the CPU).
- Control commands (zoom, focus, restart of the request).

If the viewfinder waits for the GPU, raw images and camera results stay queued. If the statistics are computing, the next viewfinder frame comes too late. This is a likely source of stutter, independent of the GPU time. In phase 0 it will be confirmed with Perfetto (thread states).

**Division** (few, fixed threads, no thread pools per frame):

| Thread | Task | Priority / core |
|---|---|---|
| `nlg-camera` (stays) | camera callbacks only: store results, hand images to the queues | normal |
| `nlg-render` (new) | import viewfinder buffer, record, submit, present. Check the fence of the **previous** frame and release its buffer (two frames in flight, §6) | display priority, in the hint session (fast cores only when needed) |
| `nlg-ring` (new) | raw ring buffer: fetch, keep, release. Raw statistics (less often, §7) | background, small cores |
| `nlg-meter` (new, light) | evaluation of the meter grid (quantile, metering modes, motion) from the readback ring. Passes only the new gain to the render thread | background |
| `nlg-detect` (exists, animal detection removed 24.11.2026) | animal detection | background, 2 threads in LiteRT |
| Bake worker (exists) | film tables, in future preview LUT (§5) | background |

**Rules so that threads save battery instead of costing it:**
- **Nothing waits actively:** no polling loops. Handover via queues with at most 1–2 entries. If one is full, the oldest frame is dropped (`acquireLatestImage` principle).
- **Short, then sleep:** Only the render thread is in the performance hint session. Everything else runs at background priority (`THREAD_PRIORITY_BACKGROUND`) so that the scheduler puts it on the efficient cores. More threads on big cores would cost power without making the viewfinder smoother.
- **GPU parallel to CPU, not more CPU:** The gain comes from CPU and GPU working at the same time (recording frame n+1 while the GPU computes frame n). It also comes from nobody waiting anymore.
- **Vulkan:**
  - One command buffer and one fence per frame in flight (2), descriptors per frame.
  - The engine today locks with a mutex over the whole frame. This becomes narrower: Settings are passed as a copy, only the handover is locked.
- **Baking without stutter:** The preview LUT bakes on the bake worker into its own command buffer. Where the device has a second queue (async compute) it runs on that, otherwise in gaps between the frames. The new table is swapped in only at the next frame (double buffered).
- **Computing on the CPU only where it pays off:** `parallel_rows` (as in the development) only for one-off large work, e.g. when baking on the CPU. Not in the viewfinder's cadence: Starting threads costs more per frame than it brings.

**Measuring** (phase 0 and after this phase):
- Perfetto with thread states and core assignment.
- Wait time at the fence.
- Delay of the camera callbacks.
- Number of dropped viewfinder and raw images.
- energy of the CPU clusters separately (small, medium, big cores).

**Effort:** 2–3 days, together with phase 3 (§6), because both rebuild the frame cadence. **Risk:** medium. The lifetime of the camera buffers and teardown on camera switch or close must be clean. The existing device tests for viewfinder, roll and double exposure cover this.

## 8. Control: battery first

The quality levels (QualityGovernor) are extended by the new levers.

**Base setting "Akku" (battery)** (default):
- 0.75 surface, preview LUT, halation at ¼ resolution every second frame, no adjacency effects.
- raw ring throttled, display rate equal to frame rate.

**Stepping down:** At thermal MODERATE, halation goes off and the surface to 0.5. At SEVERE additionally ring off, 15 fps and faces SIMPLE, plus a hint in the viewfinder.

**Stepping up:** only up to the base setting. More only with the setting "Sucher: beste Vorschau" (viewfinder: best preview) (developer options or later in the settings) or while charging.

**Adjacency effects and full surface** stay reserved for the Factory alone. There one judges the look, briefly more power for it is fine.

## 9. Order and effort

| Phase | Content | Effort | Risk |
|---|---|---|---|
| 0 | Measurement, stats with GPU timestamps, Perfetto profile | 1 day | low |
| 1 | Display rate, metering 10 Hz, surface 0.75, power quantity, halation reduced, rest deeper | 1–2 days | low |
| 2 | Preview LUT with shaper curve, baking via the film shader, parity test | 3–4 days | medium (parity for graduated filter, halation) |
| 3 + 7a | Two frames in flight, pacing, readback without stall. Own threads for render, ring and metering | 3–4 days | medium (buffer lifetime, camera) |
| 4 | Throttle or switch off ring, statistics less often, faces SIMPLE | 2 days | medium (shutter lag, HDR series) |
| — | Control "battery first", setting "best preview" | 1 day | low |

**Measure after every phase:** Repeat the phase 0 matrix and enter it into this file. Remove again what brings nothing.

## 10. Tests

- **Engine:**
  - Parity preview LUT against full shader, per output type (scan, projection, print copy, paper, with strength 50%).
  - Shaper curve over −12 … +4 EV monotonic and without steps.
- **Device:**
  - Pan test with frame timeline: p95 and dropped frames, S/W neutral and Kinokopie (print copy).
  - `PowerMeasurement` phases before and after every phase.
  - Shutter lag and HDR series with throttled ring.
- **Photo:** `CaptureEndToEndTest` unchanged green. Development bit-identical (the path stays untouched).

## 11. HDR merge faster (7.11.2026, implemented)

- **Frames:** read once and simultaneously.
- **Allocations:** none per tile.
- **Search:** fast path in the image interior, early termination.
- **Cores:** work distributed over all, with the same calculation order per pixel. The parity tests against the lab remain unchanged.
- **In the app on the Pixel** (`MergeSpeedProbe`, app in the foreground): series of 5 frames at 12 MP in about 1.5 s, before 2–3 s.
- **From the adb shell** threads do not scale on the Pixel. Measurements there are not suitable for multithreading.

## 12. Phase 0 measurement and halation in the viewfinder (7.11.2026, implemented)

`ViewfinderCostProbe` (`-e probe cost`): time per viewfinder frame on the Pixel (CPU call until GPU done), mean over 3 s while operating, fluctuation about ±2 ms.

| Film | full | without halation | without adjacency effects | halation, edges, grain off |
|---|---|---|---|---|
| Warm 400 | 14.8 | 7.6 | 12.5 | 6.0 |
| Kino Nacht 400 | 12.5 | 7.0 | 11.8 | 7.5 |
| S/W neutral 400 | 13.1 | 7.4 | 14.4 | 7.5 |

**Finding:** Halation cost 5.5–7 ms per frame, about half. Reason: `halo_src` computed the full exposure per screen pixel (up to 4 × 4 per small pixel). Adjacency effects 0–2 ms, within the noise.

**Halation in the viewfinder** (§4.5, `Halation::set_viewfinder`, only the viewfinder sets it):
- **Smaller halo image:** half the edge length compared to the photo, i.e. ¼ of the pixels.
- **Fewer exposures:** 2 × 2 per small pixel instead of f × f. The linear filtering of the camera image averages in between.
- **Recomputed every second frame:** in between the old halo image. Immediately new after a size change, new σ or switching back on.
- **Photo:** unchanged. Film parity against the lab the same.

| Film | full before | full after | halation before | halation after |
|---|---|---|---|---|
| Warm 400 | 14.8 | 8.6 | 7.2 | 1.8 |
| Kino Nacht 400 | 12.5 | 7.8 | 5.5 | 0.6 |
| S/W neutral 400 | 13.1 | 8.0 | 5.7 | 0.8 |

**Face detection** (§7.3, partly): Default now only on the front camera (docs/18 §2.4).

## 13. Bokeh in the viewfinder (10.11.2026)

Measurement on the Pixel 11 Pro (cool), details of the setup in docs/35 §5.2.

| State | Time per viewfinder image |
|---|---|
| without bokeh | 17–20 ms |
| Bokeh "Weich" (soft), first setup | 50–65 ms |
| Bokeh "Weich" (soft), after the rebuild | 25 ms at 30 fps |

- **Finding:** The bottleneck was forming the layers. Each layer read the full scene light (together about 33 ms).
- **Rebuild:** Scene light and position in the layers once at ¼ (`vfbokeh_prep`). Layers, convolution and sums at ¼ or smaller. Only the last pass computes at full resolution. New depth is copied without waiting in the image's command buffer.
- **Bokeh on the GPU, after the rebuild:** about 9 ms (layers 3, convolution 2.5, sums 1, final pass 3).
- **Heat:** At thermal level 3 everything rises (without bokeh then 25 ms), the frame rate control switches to 15 fps.
- **Depth model:** runs on the CPU (about 550 ms per estimate), not on the GPU. The GPU delegate needed over 5 minutes on the first start.

## 14. Development faster (11.11.2026)

Nothing was measured on the Pixel, the device was not reachable via WLAN debugging. Measurements were taken on the emulator (arm64, 4 cores, on the MacBook) and with small measurement programs directly on the Mac. The development (photo) was changed. Only the time measurement was added to the viewfinder.

| Place | Before | After | Same result? |
|---|---|---|---|
| Demosaicing (`demosaic_mhc`, raw.cpp) | per pixel a general 5×5 kernel with edge mirroring and check for zeros | in the image interior fixed tap lists without mirroring. Edges (2 px) as before | bit-identical (test `demosaic_fast_path_is_bit_exact`) |
| Normalizing the raw image when reading (`read_dng_memory`) | one core | all cores | bit-identical (independent per pixel) |
| XYZ conversion (`develop_scene`) | one core | all cores: first convert in place, then shift rows | bit-identical |
| Quantile of the exposure metering (`meter_scale`) | copy of the brightness (4 bytes per pixel) + `nth_element` on one core | two histogram passes on all cores, without copy (`develop/select.h`) | same values (test `select2_matches_nth_element`) |
| Center-weighted measurement (`meter_scale`) | one core, one logarithm per pixel | row sums on all cores, added in row order | independent of the thread count. Compared with before only different in the last digits of the sum (parity with the lab passed unchanged) |
| Meter grid as in the viewfinder (`luma_grid`) | one core | cells in parallel | bit-identical |
| Scaling the scene to the measurement | one core | all cores | bit-identical |
| Parallel helper (`util/parallel.h`) | every parallel section starts its own threads (about 70 sections per photo) | fixed threads that sleep between the sections. With a busy pool as before | bit-identical. For the effect see classification |
| Uploading the scene (fp16, `upload_xyz`) | function call per value, even split across threads | the processor's conversion instruction (arm64, four values at once), small blocks over the fixed threads | bit-identical except NaN (test `xyz_to_half_rgba_matches_scalar`) |
| Encoding to 8 bit with dither (`encode_rgba8`, `encode_output`) | coarse noise: four hash values per pixel | grid values once per image row (`DitherRow`) | bit-identical (test `dither_row_matches_per_pixel`) |
| Output stage without downscaling (`encode_output`) | linear intermediate image (12 bytes per pixel, at 12 MP 144 MB) | directly from the film pass's result | bit-identical (comparison run old/new over 4 orientations, 3 formats, 4 variants) |
| JPEG (`encode_jpeg`) | DCT parallel, Huffman coding on one core | Huffman per MCU row in parallel, bit sequences concatenated afterwards | file identical byte for byte (comparison run old/new, 28 cases) |

Emulator (arm64, 4 cores), test `develop_memory_12mp` started individually, synthetic DNG 4000 × 3000, in ms:

| Part | before | after |
|---|---|---|
| Reading | 150 | ≈ 90 |
| Demosaicing | 501 | ≈ 125 |
| Highlights | 9 | 8 |
| Denoising | 934 | ≈ 890 (unchanged) |
| XYZ and metering | 420 | ≈ 103 |
| Raw stage in `develop()` total | 1929 | ≈ 1205 |
| Film total | 637 | ≈ 435 |
| of which uploading | 156 | ≈ 65 |
| of which GPU with readback | 87 | ≈ 86 |
| of which rest (allocating, encoding) | 393 | ≈ 285 |

Directly on the Mac (all cores, 12 MP), in ms:

| Part | before | after |
|---|---|---|
| JPEG 4:4:4, quality 95 | 184 | 32 |
| JPEG 4:2:0, quality 82 | 45 | 12 |
| Output stage up to RGBA 8 bit | 52 | 39 |
| Output stage up to JPEG 95 (with new JPEG) | 91 | 82 |
| Dither, one core | 66 | 47 |
| Denoising | 83 | 83 |

**Classification:**
- **Emulator:** It computes the denoising about ten times slower than the Mac directly (≈ 890 ms versus 83 ms). It is suitable for before/after, not for absolute times.
- **Thread pool:** In a direct comparison on the emulator (pool on/off, two runs each) no measurable difference, likewise on the Mac. A gain is expected on the Pixel (fast and slow cores, new threads start there without load history on slow cores). **This is a conjecture. It has to be measured on the Pixel. If it brings nothing there, the pool gets removed again** (rule from §9). User's decision (11.11.2026): The pool stays in until measured on the Pixel.

**Tests:** All 93 native tests on the emulator passed (parity raw, development, darkroom, merge, bokeh, output unchanged). The engine module builds via Gradle for debug and release (arm64-v8a, x86_64).

**Viewfinder: measurement prepared, otherwise nothing changed:**
- **Time measurement per viewfinder image (built in 11.11.2026, phase 0 from §3):** `Viewfinder::frame` writes four Vulkan timestamps per image and measures the wait times on the CPU. Every 5 s the log (`nlg.viewfinder`) contains the line "Time per frame: CPU …, waiting for frame …, waiting for GPU …; GPU meter grid …, prepasses …, film …" (means in ms). Checked on the emulator: it runs without Vulkan errors. There the values are about CPU 1.3–2.0 ms, waiting for frame 0.5–0.7 ms, waiting for GPU 12–15 ms, GPU meter grid 0.3–0.4 ms, prepasses 0.1 ms, film 1.1–1.2 ms. These values say nothing about the Pixel (the emulator computes on the Mac's GPU). Already conspicuous here: The waiting for the GPU is much longer than the measured GPU work. The first measurement on the Pixel will show whether this is also so there.
- **CPU side:** The frame path (`Viewfinder::frame`) is lean: one UBO update, meter grid 64 × 48, no allocations on a large scale. Nothing to gain there without measurement.
- **GPU:** The time per viewfinder image sits in the GPU (film shader at full surface size, prepasses) and in waiting for the fence. On the emulator GPU time is not meaningful. Without the Pixel nothing was deliberately changed in the viewfinder (rule from docs/38 §9: measure before every change).
- **Open and still the biggest levers:**
  - Preview LUT (§5, phase 2).
  - Surface 0.75 as base setting (§4.3 and §8, today L0 = 1.0).
  - GPU time per section via Vulkan timestamps: built in (see above), to be measured on the Pixel.
  - Two frames at the same time (docs/38 stage 2, put on hold by the user).
- **Conspicuous, to be clarified on the Pixel:** §12 states ≈ 8 ms per viewfinder image (7.11.), §13 states 17–20 ms without bokeh (10.11.). Whether these are different measurement points or a regression is open.
- **User's decision (11.11.2026):** Tackle viewfinder optimization as soon as the Pixel is connected again. First measure, then the preview LUT (§5).

**Still possible in the development (not done):**
- **Demosaicing:** `demosaic_mhc` first fills the target image (12 bytes per pixel) with zeros on one core. On the emulator this costs most of the remaining ≈ 125 ms. It could only be avoided with a different buffer type for `Scene.xyz` (affects many places).
- **Denoising:** remains the largest item of the raw stage.
