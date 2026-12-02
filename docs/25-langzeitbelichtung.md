# 25 – Long Exposure (ND Simulation)

Basis: docs/13 §4.2 (block `stack`, present in the lab), docs/16 (merge in Bayer space).

## 1. Idea

The app combines many short frames into one long image, without an ND filter and without a tripod requirement. In this way the app can depict flowing water, drifting clouds, light trails and empty squares (moving people disappear).

## 2. Operation

- **Mode "Lang"** (long) in the viewfinder, as a chip in the header line like HDR. One tap opens the choice of duration: ½ s, 1 s, 2 s, 4 s, 8 s.
- **Type:**
  - **Weich** (soft) (mean): water and clouds. Brightness like a single image.
  - **Lichtspuren** (light trails) (mean plus highlights): Bright movements stay visible as a trail instead of smeared and gray.
- **On shutter release:** A ring around the shutter button shows the time, the viewfinder keeps running. If the phone moves too much (gyroscope), the hint "Ruhig halten" (hold still) appears. There is no abort.
- **On a tripod** (gyroscope steady for over 1 s) 15 s and 30 s are also selectable.

## 3. Capture

- **Frames:**
  - Repeated raw requests with fixed exposure (MANUAL_SENSOR). The time per frame comes from the auto mode, at most 1/30 s so that it stays sharp handheld.
  - Number N = duration / time per frame, at most 240.
- **No ring buffer:** The app creates the frames after the shutter release. The ring buffer holds only 6 images.
- **Without intermediate DNGs:** Every frame goes directly into a sum buffer in Bayer space (16 bit → float, one buffer ≈ 50 MB at 12 MP). Only the result becomes a DNG.
- **Alignment:**
  - Handheld, every frame is globally aligned to the first (shift from `merge.cpp`, pyramid on gray quads), without tile weights. Weighting would suppress the motion that the user wants here.
  - On a tripod the app does no alignment.
- **Light trails:** Alongside the sum, a maximum per pixel runs along. Result = mean + max(0, maximum − mean) · s, with s = 0.6.
- **Noise:** The mean of N frames has N times less variance. The engine divides the NoiseProfile in the DNG by N, as in the merge.

## 4. Film and recipe

- **Virtual time:** The recipe contains `long: {duration, frames, mode}`. The film's reciprocity effect (Schwarzschild) calculates with the total duration instead of the time per frame (docs/13 §4.2). With a long duration the sensitivity thereby drops slightly. Color films get the typical color cast.
- **Exposure:** The brightness of the mean corresponds to one frame. `viewMeter` comes from the viewfinder as usual.
- **Combinations:**
  - HDR is off in the mode, because the exposure cannot be mixed.
  - Multiple exposure remains possible.
  - In the film roll (docs/23) a long exposure counts as one frame.

## 5. Implementation

- **Engine:** `engine/src/develop/stack.cpp`, the API `nlg_stack_begin(w, h, cfa, mode)`, `nlg_stack_add(raw16, exposure)` and `nlg_stack_finish(out_dng)`. Global alignment uses the functions from `merge.cpp`, `write_merged` writes the DNG.
- **Camera:** `ViewfinderCamera.captureLong(frameTime, iso, count, onFrame)` makes a repeating request to the raw target. Every image goes to the engine without a file (`Image.planes[0]` → direct buffer).
- **Controller and capture:** For the mode `LongExposure` there is its own path in `Capture.captureFrames`. After that everything runs as usual: recipe, development, roll.

## 6. Limits

- **Camera:** only with `canBracket` (MANUAL_SENSOR) and raw. Otherwise the chip is hidden.
- **Runtime:** With 240 frames it depends on the camera's frame rate (≈ 30 fps), that is about 8 s. Alignment costs ≈ 10 ms per frame on the CPU.
- **Heat and battery:** The duration has a limit of 30 s.
- **Dropped frames:** Processing a frame means normalizing, aligning and adding up. If this is not yet finished when the next frame arrives, the app drops the next frame instead of letting frames pile up (`ViewfinderCamera.captureLong`). With the mean this is hardly noticeable. Light trails may then look dashed. The recipe states under `long.frames` how many frames actually go in.
- **Active area:** The stack assumes that the camera's raw image starts at (0, 0), as on the Pixel.

## 7. Tests

- **Engine:** `stack_mean` (N equal frames yield one frame, noise ∝ 1/√N), `stack_trails` (a moving bright point becomes a line), `stack_align` (the engine shifts a shifted frame back).
- **Device:** 1 s on the table yields a DNG with `long.frames` ≥ 20 in the recipe, and the app develops the photo.
- **Status (7.11.2026):** `DoubleRollLongTest.longExposureOneSecond` runs through on the Pixel 11 Pro: 1.1 s, 22 frames, photo developed. On the emulator it is skipped (no MANUAL_SENSOR).
- **Runtime per frame (Pixel 11 Pro, 12 MP):** initially 120–160 ms, now mostly 17–28 ms, warm up to ≈ 50 ms. For this:
  - Subsequent frames no longer wait for their capture result (up to 100 ms), they take the newest. Black and white level are the same with fixed exposure.
  - One pass over the raw image (normalize, shift, add up), without a normalized intermediate image.
  - Own alignment `stack_shift` in float:
    - Level 0 only in the central field (512 × 512 quads, with margin for the new frame).
    - Level 1 directly from the raw image.
    - At most ≈ 16k measurement points per level, candidates in parallel.
    - The coarsest search reaches ±8 instead of ±4 points, i.e. up to ≈ 140 raw pixels of camera shake.
    - The burst merge stays with `global_shift`.
- **First frame:** Writing the reference DNG costs ≈ 190 ms, during which ≈ 6 frames are lost.
- **Engine tests (§7):** `engine/tests/test_stack.cpp` with `stack_mean`, `stack_trails` and `stack_align` runs through on the Pixel 11 Pro. The test uses a real DNG: the lab reference or a camera DNG under `/data/local/tmp/nlg_data/stack/input.dng`. Results: noise 0.020 → 0.0048 with 9 frames, trail share 0.60, shifts up to 122 raw pixels recovered exactly.
