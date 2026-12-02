# 16 · HDR Capture: Calculation Methods

Plan dated 03.11.2026. It supplements docs/10 §2, where the capture modes are only listed. It describes the calculation in detail, the automatic choice and the interplay with the film. The **dynamic mapping** (local adjustment during scan or print, docs/10 §3) is not part of this plan. HDR capture delivers more real light in `scene.linear`. The dynamic mapping decides later how it reaches the paper.

## 1. Principle

- **The film is the tonemapper.** A negative film holds 10–14 stops. Its characteristic curve (toe and shoulder) brings them onto paper or scan by itself. The camera should therefore not render "prettily". It should deliver as much correct scene light as possible: unclipped highlights, low-noise shadows, linear (01 §3, `scene.linear` may be > 1).
- **The film's exposure stays as the user expects it.** Every method normalizes its result to the reference exposure (exposure meter, docs/04 §3). The methods therefore do not "make underexposed frames brighter". They calculate the frames onto the same light scale. The film's virtual exposure (the "Helligkeit" (brightness) control, push/pull) applies afterwards.
- **Same result in lab and engine.** The team builds every method first in the lab (Python, reference). Then it builds the method in the engine with a parity test, like merge and the raw stage (docs/12 M3).

## 2. Starting point

- **Existing:**
  - Single frame with highlight reconstruction (raw stage, rule 5).
  - ZSL ring buffer with 6 frames of equal exposure (stage A).
  - Burst merge in Bayer space. It aligns via a pyramid of gray-value quads. It merges robustly per tile with weight from the NoiseProfile. The output is a 16-bit DNG (docs/12 M3, `develop/merge`).
- **Pixel 11 Pro** (devices/): raw 4080 × 3064 at 30 fps, MANUAL_SENSOR, ISO 24–6023, exposure 41 µs–16 s, white level 4095 (12 bit), NoiseProfile present. Exposure brackets with fixed times per frame are therefore possible.
- **Limit today:** The series runs at the exposure of the auto mode. Highlights that already clip in the single frame stay clipped. The series only lowers the noise.

## 3. Methods

Five methods, from simple to elaborate. All deliver a DNG (Bayer, linear). The existing raw stage and development process this DNG unchanged.

### 3.1 M0 · Single frame (existing)

One raw frame, highlight reconstruction from the intact channels. It serves devices without a fast raw series (stage B), strong motion and the fallback on errors.

### 3.2 M1 · Series, underexposed to protect highlights (HDR+ principle)

All frames have equal exposure, but **k EV tighter** than the auto mode, so that the highlights do not clip. The number of frames recovers the shadows (noise drops with √N, Hasinoff et al. 2016).

- **Choice of k:** from the statistics of the running viewfinder (§4). Take k such that at most 0.1% of the pixels in the brightest channel are above 90% of the white level, with 0 ≤ k ≤ 3.
- **Noise limit for k (18.11.2026):**
  - The limit for k is the largest k in ⅓ EV steps for which √N · SNR(m₀ · 2^−k) ≥ 0.95 · SNR(m₀) holds.
  - Here SNR(m) = m / √(S·m + O) with the camera's noise profile (S, O), N = N(k) as below, and m₀ the median, converted back to the exposure without correction. The 0.95 compensates for the rounded frame counts.
  - With pure photon noise 3 EV are free. With pure read noise at most 1⅔ EV are free (12 frames only compensate 4^k ≤ 12).
  - Example: hall with red stage light (front camera). The red LED screens drove k to 3 EV at ISO 58. After +7.8 EV of gain the photo was noisier than a single frame. The limit there is 2 EV.
  - Without median or noise profile no limit applies (`HdrPolicy.noiseLimitEv`).
- **Choice of N:** The same shadow signal-to-noise ratios as without underexposure need N = 4^k. In practice N ≤ 12 (memory, time, motion). At k = 1 → 4 frames, k = 1.5 → 8, k ≥ 2 → 12. The shadows are then somewhat noisier than without underexposure, but the highlights stay.
- **Camera:** `CONTROL_AE_EXPOSURE_COMPENSATION` = −k (in camera steps) on the repeating request while the method is active. The ring buffer therefore already contains underexposed frames, and ZSL stays.
- **Viewfinder:** The viewfinder image would be k EV too dark. The engine compensates this with a gain of +k EV before the film, so that the viewfinder shows the later exposure. For this, the camera reports the real exposure and the correction separately. A change of k stays invisible in the viewfinder (docs/22 §6).
- **Merge:** the existing one. Afterwards the merge scales ×2^k to the reference exposure. The DNG gets `BaselineExposure = +k`. The values themselves stay unamplified (no clipping in the 16-bit range).
- **Strengths:** no shutter lag, robust against motion (same exposure = simple alignment).
- **Weaknesses:** shadows noisier than with M2 at large k. Many frames cost time.

### 3.3 M2 · Exposure bracket with radiance merge

Frames with **different exposures** (e.g. −2, 0, +2 EV around the reference exposure or −3 … 0 EV "highlight-protecting"). The method combines them into a radiance map (Debevec & Malik 1997, Robertson et al. 2003). In raw space the response curve is not needed, because the sensor is linear.

- **Capture:**
  - After the shutter release as a series with fixed values per request (MANUAL_SENSOR: `SENSOR_EXPOSURE_TIME`, `SENSOR_SENSITIVITY`, `SENSOR_FRAME_DURATION`).
  - Exposure differences preferably via time, not via ISO (same noise per photon).
  - Order short → long, so that the highlight frames are closest to the shutter release.
  - The requests have only the raw target, not the viewfinder. The viewfinder keeps the last image meanwhile (since 21.11.2026, docs/22 §6, also applies to the short frames of M3).
- **Normalizing:** The method brings every frame i to the reference exposure with s_i = (t_ref · g_ref)/(t_i · g_i) (t time, g gain).
- **Aligning:** as before. But the method first normalizes the gray-value quads of each frame and restricts them to the common valid range (not clipped, above the noise). The reference is the frame at the reference exposure.
- **Weight per pixel:** inverse noise according to the NoiseProfile, w_i = 1 / Var(s_i · x_i) = 1 / (s_i² · (S·x_i + O)). Clipped pixels (x_i ≥ 0.95 · white level in any channel of the quad) and pixels near the black level get w = 0. This is the estimator with the lowest noise (Granados et al. 2010). It replaces the triangular weights of the classical methods.
- **Ghost suppression:** If a normalized frame deviates from the reference frame by more than 3 σ in a tile, its weight drops as in the existing robust merge (same formula, σ from the noise model of both frames). Where the reference is clipped and no comparison exists, only the shortest unclipped frame applies.
- **Result:** sum Σ w_i s_i x_i / Σ w_i in Bayer space, as a DNG.
  - The range can exceed 16 bit (e.g. −3 … +2 EV gives ≈ 17 stops). The method scales the values so that the brightest valid value lies just below 65535. It stores the factor as `BaselineExposure`.
  - Later optionally a 32-bit floating-point DNG (DNG 1.4). Then the own DNG reader must also read floating point.
- **Strengths:** largest range, lowest-noise shadows.
- **Weaknesses:** shutter lag (≈ 0.1–0.5 s). Motion between frames of different brightness is harder to detect. Best with a tripod or a steady hand.

### 3.4 M3 · Series plus short highlight frames (hybrid)

As with M1, the ring buffer delivers the series at **normal** exposure (no delay). After the shutter release the camera adds 1–3 **short** frames (−2 … −4 EV) only for the highlights (model: "HDR+ with bracketing", Google 2021).

- **Merge in two steps:**
  1. Series as today → image L (low noise, highlights partly clipped).
  2. Short frames among themselves like M2 → image K.
  3. Together: Where L is valid, only L applies. Where L is close to the white level, a smooth transition to the normalized K applies (transition between 80 and 95% of the white level, per quad, so that no color edges appear).
- **Ghosts:** K counts only in the highlights. Motion between the series and the short frames therefore has an effect only there. There the 3 σ comparison against L also applies, where L is not yet fully clipped.
- **Validity α at the location of the reference (21.11.2026):** The factor α (0 at BLEND_LO = 0.80, 1 at SAT = 0.95 of the series' quad maximum) applies where the short frame flows in. That is the location in the series (reference) onto which the frame, shifted by the camera shake, falls. It is not the unshifted location of the same quad.
- **Bug and fix (21.11.2026):** The code first determined α at the unshifted location, but the short frame flows in shifted. At edges (dark leaf in front of a bright window) α dropped to 0 there. No frame was valid at the edge, so the code wrote the pixel as clipped (1.0). The demosaicing turned that into colored fringes around leaves and window frames. The fix is identical in lab (`lab/nlglab/sources/hdr.py`) and engine (`engine/src/develop/merge.cpp`). **Test:** `test_short_frames_shifted_leave_no_clipped_seam_at_edges` (`lab/tests/test_hdr.py`).
- **Strengths:** midtones and shadows like M1 without underexposure, highlights like M2. Little delay (only the short frames, each ≤ 1/250 s).
- **Intended as the default** on stage A once measured.

### 3.5 M4 · Night series

M1 without underexposure, but with longer times and more frames (up to 15). Motion (gyro) limits the time per frame (≤ 1/15 s handheld, longer with a steady device). Same merge. Only the choice of N and t differs. Only after M1–M3.

**Implemented (13.11.2026):** M1 at night with up to 6 trailing frames.
- The night weight (0 … 1) depends only on this formula (not on denoising): SNR = m/√(S·m+O) at the median of the raw frame with the camera's noise profile, smoothstep in log SNR between 8 and 2.
- Trailing frames = round(6 · night weight), in addition to the 6 of the ring buffer (up to 12 frames).
- With more than 6 frames the merge reads each frame twice from disk (aligning, assembling). It keeps only the reference, two frames and the sums in memory. The result is bit-identical to the merge in memory.
- Measured values on the Pixel (12 MP): 5 frames in memory 1213 ms, 12 frames frame by frame 3099 ms. Device test `nightSeriesWithTrailingFrames`: 10 frames, N_eff 9.97, 3.6 s until saved.
- In room light (median 0.025) the app plans no trailing frames.

**Night series with "HDR aus" (HDR off) (24.11.2026):**
- Even with "HDR aus" the app records a series without underexposure at night against the noise, from night weight 0.1 (`HdrPolicy.NIGHT_SERIES_MIN`, `nightSeries`).
- When panning, the weight sat exactly at this threshold. The display jumped between night series and single frame almost every second.
- Therefore there is a hysteresis. A running night series ends only below 0.05 (`NIGHT_SERIES_OFF`). It also ends only when the weight has been too small for 1.5 s (`SWITCH_MS`, `nightLowSince` in the `HdrPlanner`), because the median briefly jumped by a factor of three when panning across a lamp.
- Checked on the Pixel: before, a switch almost every second. Afterwards two switches in 20 s of panning, which follow the real brightness changes. This is calm enough.
- Test: `HdrPolicyTest` (hysteresis in `nightSeries`).

**Open:** longer times per frame by gyro (≤ 1/15 s handheld) and up to 15 frames.

### 3.6 Not planned

- **Sensor HDR (staggered, DOL, dual gain):** Camera2 does not output such frames for raw. The dynamic profiles of Android 13+ concern 10-bit video. In the future the device report will check the keys in case this changes.
- **HDR from JPEG/YUV** (classical response curve estimation): The app works from raw. For stage C (no raw) it stays with the single frame.
- **Exposure fusion (Mertens) as capture:** It is a rendering, not a light measurement. It stays part of the dynamic mapping (docs/10 §3).

## 4. Automatic choice

Setting "HDR" (Speichern (saving), 09) has these values: **Automatisch** (automatic) (default), series (M1), series + highlights (M3), exposure bracket (M2), off (M0). "Automatisch" decides per capture from values that the viewfinder has anyway:

| Measured quantity | Source |
|---|---|
| Share of clipped highlights | newest raw frame in the ring buffer, histogram of the brightest channel at ¼ resolution (≈ 1 ms on the CPU, every 0.5 s) |
| Scene range | 0.1% and 99.9% quantile of the luminance from the same histogram |
| Device motion | gyro (like the horizon), mean of the last 0.5 s |
| Motion in the image | residual alignment error of the last series (from the merge) |
| Light | ISO and time of the auto mode |

Rules (starting values, to be checked on the Pixel):

1. No raw or no fast series → M0.
2. Strong device motion → M1 with k = 0 (noise reduction only, short times).
3. Clipped highlights < 0.1% → M1 with k = 0.
4. Clipped highlights ≥ 0.1% and scene range ≤ sensor range + 2 EV → M1 with suitable k.
5. Larger range, device steady → M3. On a tripod (gyro almost still for 2 s) → M2.
6. Little light (auto mode at ISO ≥ 1600 or time ≥ 1/30 s) → M4, once available.

The viewfinder shows the choice small in the header line ("HDR ×8", "HDR +Lichter" (highlights)) so that the user can see that the camera records more frames.

### 4.1 Choice in the header line

The display in the header line of the simple view is always visible. With "Automatisch" and nothing special it reads "HDR Auto". Tapping it opens a menu with the modes of the "HDR" setting.

- **Offered:** only what the current camera can execute (`ViewfinderController.hdrModes`):
  - Series, if the raw ring buffer is running
  - Exposure bracket, if fixed times per request are possible
  - Series + highlights, if both work
  - Automatic and Off always
  - without raw only Off
- **Storage:** The choice is the setting itself. It also applies after the user leaves the viewfinder. It also appears in the settings.
- **Display of the choice:**
  - Chosen by hand: The display has a bright background.
  - With "Automatisch": The display has only an outline.
- **Text:** It shows what the next capture will do, for example "HDR ×6" or "HDR aus" (HDR off).
- **Test:** `HdrChipTest`.

### 4.2 Calm choice (hysteresis)

Without hysteresis the automatic mode constantly flipped as soon as a value was close to a threshold. This was mainly the case with the front camera: face in front of a bright window, device handheld. The display and the exposure of the viewfinder went back and forth.

- **Shaking:** The automatic mode switches to "moving" from 0.35 rad/s. It switches back only below 0.25 rad/s (`HdrPolicy.shaking`).
- **Underexposure:**
  - More underexposure comes immediately, to protect the highlights.
  - Less underexposure comes only at a difference of at least ⅔ EV (`HdrPolicy.settle`).
  - Display ("HDR ×N") and capture use the calmed value.
  - The camera correction still changes at most once per second.
  - **Decrease limited (24.11.2026, `HdrPolicy.limitDown`):**
    - This limit works against oscillation between 0 and 3 EV in a calm scene.
    - After an increase of the underexposure there is no decrease for 30 s (`STILL_HOLD_MS`). Afterwards the decrease is at most 1 EV (`MAX_DOWN_EV`) per change.
    - If the device moves (shaking detected), the hold time does not apply. The decrease then also happens only in steps of at most 1 EV (in practice every 1.5 s because of `SWITCH_MS`).
    - Before, the underexposure dropped from 3 to 0 EV immediately on motion. The viewfinder flickered when panning across a lamp (0, immediately 3 EV again).
    - Increasing still applies immediately.
    - Checked on the Pixel: okay so far when panning.
    - **Test:** `HdrPolicyTest`.
  - **Longer lock (24.11.2026, `HdrPolicy.STILL_HOLD_MS`):** With a steady device there is no decrease for 30 s after an increase (before: 5 s). Even brief brightness jumps in the scene raise k. With 5 s the viewfinder pumped every 10–20 s.
  - **Lower bound from experience (24.11.2026, `UnderFloor`):**
    - If a decrease leads to an increase again within 5 s (`FAIL_MS`), the level before the decrease counts as the lower bound.
    - The lower bound expires on device motion or after 60 s (`HOLD_MS`).
    - Background: On the Pixel the headroom of the highlights from the statistics underestimates the need. The automatic mode lowered 3 → 2 → 1 → 0. At 0 a lamp clipped and k jumped to 3. This repeated every 10 s.
    - **Test:** `UnderFloorTest`.
  - **Headroom from the 99.9% quantile (24.11.2026, `RawStats.peak`):** The headroom until clipping now comes from the 99.9% quantile of the brightest channel instead of the channel mean (fallback `high` if `peak` is missing). With a warm lamp, red lies far above the mean. Before, HDR oscillated between 3 and 0. **Test:** `RawStatsCalcTest`, `HdrPolicyTest`.
  - **Brightening only without underexposure (24.11.2026):** The positive correction of dark scenes (docs/22 §6) applies only without HDR underexposure. It applies only 5 s after the last underexposure. During a capture (`ViewfinderCamera.ringPaused`) the `HdrPlanner` does not change the correction.
- **Back-calculation to the measured effect (24.11.2026):** `appliedEv` is not the requested or reported correction. It is the effect that the code determines from the measured exposure (`AppliedComp`, docs/22 §6). The camera follows the correction only over about 0.5–1 s and not 1:1.
- **Back-calculation to the applied correction (8.11.2026):** On the Pixel the choice jumped every second between "Serie −3 EV" (series −3 EV) and exposure bracket or highlight series. The reason: With tighter exposure the shadows look darker. The measured range grew from 11 to almost 16 EV. The bracket withdrew the underexposure, and the game started over. Now `HdrPolicy.choose(…, appliedEv)` converts the measurement back to the underexposure already applied:
  - Scene range (`sceneRange`): darkest point × 2^correction.
  - Need for underexposure (`underEv(stats, appliedEv)`): correction + log2(share clipped / 0.1%), at most 4 EV less per measurement.
- **Noise limit of the underexposure (18.11.2026):**
  - In the hall with red stage light (front camera), the red LED screens made the series expose 3 EV tighter (ISO 58).
  - 12 frames do not compensate 3 EV at read noise (4^k = 64 would be needed). After +7.8 EV of gain the photo was noisier than a single frame.
  - Now `HdrPolicy.noiseLimitEv` limits the underexposure (`underEv(stats, appliedEv, noise)`, noise profile `cam.noiseProfile`, rule in §3.2). In the hall example it is 2 EV.
  - **Test:** `HdrPolicyTest.noiseLimitsTheUnderexposure`.
- **Statistics only after settling (21.11.2026):** After a change of the correction, the automatic mode evaluated the raw statistics before the camera had applied the new correction and its AE had settled. The statistics then came from frames with the old exposure, but the code calculated them with the new correction (`statsOf`, `appliedEv`). k could oscillate. Now (`CompSettle`):
  - The correction has settled when a result carries it and the AE reports CONVERGED, LOCKED or FLASH_REQUIRED, after 1.5 s at the latest.
  - Until then the code produces no new statistics. Afterwards it produces statistics only from frames from the settled one on. The first statistics come immediately instead of only after up to 15 frames.
  - The controller does not change k for the series as long as no statistics with the new correction are available (`ViewfinderCamera.hdrStatsFresh`).
  - **Test:** `CompSettleTest`. Whether k stays calmer on the Pixel remains to be checked.
- **Low at the histogram floor (21.11.2026):** If the series pushes the shadows below the
  measurement range with its underexposure k, `low` lies in the lowest class (≤ `RawStatsCalc.LOW_FLOOR`). The range
  converted back with 2^k is then not a measured value and jumps by more than 13 EV. The automatic mode switched to the bracket, then the correction fell to 0, then
  it switched to the series again. The exposure oscillated about every 2.5 s.
  - New rule: `appliedEv > 0` and `low` below `LOW_FLOOR` → stay with the series (rule 4).
  - Without underexposure or with `low` above the floor the choice applies as before. Bracket and highlight series run without
    underexposure. Their behavior does not change.
  - **Test:** `HdrPolicyTest.lowAtTheHistogramFloorDoesNotSwitchToBracket` and `floorMatchesTheLowestHistogramBin`.
    Confirmed in the emulator (front camera, HDR Auto, 45 s: one auto_ev jump, the series stays at −1.67 EV). The diagnostic line no longer exists since 24.11.2026. On the Pixel
    it remains to be checked.
- **Thresholds with a gap for the method:**
  - Large range (highlight series, exposure bracket): from 13 EV. Back to the series only below 12 EV.
  - Tripod (exposure bracket): below 0.02 rad/s. Back to handheld only above 0.04 rad/s.
- **Smoothing:** The viewfinder adopts another method only when the policy has wanted it for 1.5 s (`HdrPolicy.SWITCH_MS`). Until then the previous method stays. This applies only in the automatic mode between series, highlight series and bracket.
- Checked on the Pixel: the same scene stable at "Serie −3 EV" for 30 s (before, a switch about every second).
- **Tests:** `HdrPolicyTest.hysteresisKeepsTheChoiceSteady`, `underexposureDoesNotFeedBackIntoTheChoice` (measured values from the Pixel), `underEvCountsFromTheAppliedCorrection`, `methodSwitchesWithAGap`.

## 5. Interplay with film and exposure

- **Exposure meter** measures on the result after normalizing, that is, at the reference exposure. HDR therefore does not change the image brightness. Only highlights and shadows get better.
- **Negative film** takes up the gained range well (shoulder). **Slide film** has little latitude. More highlight detail helps little, and clipped slide highlights are intended. For slide outputs "Automatisch" may therefore stay at M1 with a small k.
- **Push/pull and reciprocity** apply to `scene.linear` and stay unchanged.
- **Creative blocks** with highlights (light sources, halation, light leak) benefit directly: specular highlights have their real value instead of 1.0 (docs/03 §84).

## 6. Implementation

### 6.1 Lab (`lab/nlglab/sources/hdr.py`)

- Synthetic scenes with known radiance (window with sky and sun, dark interior, 20 stops), sensor model from the Pixel's NoiseProfile (shot and read noise, 12 bit, white level), camera shake and moving object as in the merge test.
- Reference implementation of M1, M2 and M3. Metrics: signal-to-noise ratio per stop, error in the highlights (against the known radiance), ghost share (pixels with error > 5% at moving locations).
- Parity vectors for the engine (like `make_raw_vectors.py`).

### 6.2 Engine (`develop/merge`, `develop/hdr`)

- Extend the merge by an exposure factor per frame, saturation mask and weights according to §3.3. Sums in float, memory as today (reference + one frame + sums).
- Two-step merge for M3.
- Histogram for the automatic choice on the raw frame of the ring buffer (C API `nlg_raw_stats`).
- DNG writer: `BaselineExposure`, scaling, later floating point.

### 6.3 Camera and app

- `ViewfinderCamera`: exposure correction of the repeating request (M1). Series with fixed values per request after the shutter release (M2, M3) via `captureBurst` lists with its own assignment of the capture data.
- `Capture`: choose method, collect frames, call merge. Recipe field `hdr` with method, frames, exposures (EV per frame), N_eff, reference frame and ghost share. The app deletes the single frames after the merge (option "Einzelframes behalten" (keep single frames) only in the debug build).
- Viewfinder: gain for M1, display of the choice, statistics every 0.5 s.
- Setting "HDR" in 09 (group Speichern (saving)), with a short description per method.

**Processing survives the viewfinder:**

- Merge, recipe and development of a capture run in an app-wide background scope (`Capture.processScope`), one capture after the other, also across several viewfinders.
- If the user leaves the viewfinder during development, for example into the gallery, only the waiting ends. The app still finishes the photo, and the gallery shows it as soon as it is developed.
- **Test:** `CaptureEndToEndTest.developmentSurvivesLeavingTheViewfinder`.

### 6.4 Performance and memory (targets, to be measured on the Pixel)

| Method | Frames | Extra merge time (12 MP) | Shutter lag |
|---|---|---|---|
| M1 | 4–12 | ≈ 0.15 s per frame | none (ZSL) |
| M3 | 6 + 1–3 | ≈ 0.2 s per short frame | ≤ 0.1 s |
| M2 | 3–5 | ≈ 0.25 s per frame | 0.1–0.5 s |

Memory stays at reference + one frame + sums (≈ 3 × 24 MB at 12 MP, 16 bit). The development time budgets (04 §8) apply in addition to the merge. HDR runs in the background like the development.

## 7. Tests

- **Lab:** signal-to-noise ratio per stop better than a single frame (M1: +10·log₁₀ N dB in the shadows). Highlight error < 2% up to 4 EV above the white level (M2, M3). Ghost share < 0.5%.
- **Native:** parity of engine against lab per method (like `burst_merge_matches_lab`), normalization (same image at different exposures without noise → same values), saturation mask.
- **Instrumented (emulator):** capture with M1 from the ring buffer, recipe with `hdr`. M2 with fixed exposures (the emulator does not know MANUAL_SENSOR, so there check only the fallback to M0).
- **Pixel:** window scene inside/outside, backlight, night street. Comparison M0/M1/M3/M2 as an image series in the report, times and shutter lag.

## 8. Steps and effort

1. Lab: sensor model, scenes, M1 and M2 with metrics – medium.
2. Engine: merge with exposure factor, saturation mask, weights (M2), parity – medium.
3. Camera: exposure correction in the ring buffer (M1), gain in the viewfinder, recipe `hdr` – small to medium.
4. Camera: series with fixed values after the shutter release (M2), then hybrid M3 – medium.
5. Automatic choice with raw histogram and gyro, display in the viewfinder, setting "HDR" – medium.
6. Measurement on the Pixel, adjust starting values of the rules – small.
7. M4 (night) and floating-point DNG – later.

## 9. Literature

- Hasinoff, Sharlet, Geiss, Adams, Barron, Kainz, Chen, Levoy (2016): Burst photography for high dynamic range and low-light imaging on mobile cameras. ACM TOG 35(6).
- Debevec, Malik (1997): Recovering high dynamic range radiance maps from photographs. SIGGRAPH.
- Robertson, Borman, Stevenson (2003): Estimation-theoretic approach to dynamic range enhancement using multiple exposures. J. Electronic Imaging 12(2).
- Granados, Ajdin, Wand, Theobalt, Seidel, Lensch (2010): Optimal HDR reconstruction with linear digital cameras. CVPR.
- Google Research (2021): HDR+ with Bracketing on Pixel phones (blog post).

## 10. Implementation status

**03.11.2026: Steps 1–5 implemented. Step 6 (measurement on the Pixel) open, step 7 later.**

- **Lab** (`lab/nlglab/sources/hdr.py`, tests `tests/test_hdr.py`, 7 tests): M1 (`series_underexposed`), M2 (`bracket_merge`) and M3 (`series_plus_short`, as M2 with the rule "remaining frames only near the white level of the reference"), sensor model and metrics. `bracket_merge_dngs` writes the result as a DNG with BaselineExposure. Test results:
  - Highlights up to 7× above the white level recovered with < 3% error.
  - Shadow noise with a +2 EV frame below 60% of the single frame.
  - No ghost image with motion in the long frame.
  - The alignment corrects camera shake between different exposures.
- **Two additions to the alignment that the tests demanded:**
  - Tiles in which the reference is clipped take the global shift.
  - A tile keeps its own shift only if the shift lowers the squared difference by more than half the expected variance. In noisy shadows of a short frame the minimum was otherwise chance.
- **Engine** (`develop/merge`: `merge_bracket_dngs`, C API `nlg_merge_bracket_dngs`, Kotlin `Developer.mergeBracket`): parity against the lab at most one rounding step (16 bit), 23 and 11 pixels deviating respectively (`bracket_merge_matches_lab`, cases `bracket_3` and `bracket_short`). Deviating from §6.2, all frames of the bracket are in memory at the same time (image as float, weights per quad). With 3 frames at 12 MP this is ≈ 0.3 GB.
- **Camera** (`ViewfinderCamera`):
  - Exposure correction of the repeating request (M1).
  - Raw statistics of the ring buffer every 15 frames, converted to the exposure without correction (otherwise the choice would oscillate).
  - `captureBracket` with fixed times per request (MANUAL_SENSOR). The ring buffer pauses meanwhile.
- **Choice** (`HdrPolicy`, JVM test `HdrPolicyTest`) according to §4.
- **App:**
  - Setting "HDR" (saving).
  - The viewfinder compensates the underexposure of M1 and shows "HDR ×N", "HDR + Lichter" (highlights) or "HDR-Reihe" (HDR bracket).
  - Recipe field `hdr`.
  - Motion from the gyroscope.
- **Emulator** (`HdrCaptureTest`): The window scene triggers M1 with 3 EV underexposure. The photo comes from 4 frames (N_eff 3.75). The recipe names method and underexposure. Without MANUAL_SENSOR "Belichtungsreihe" (exposure bracket) falls back to the series.
- **Pixel 11 Pro (03.11.2026):**
  - The team extended `HdrCaptureTest` by two photos per method with locked focus (`bracketPhoto`, `seriesWithHighlightFramesPhoto`). Both run on the Pixel. M2 records EV 0/−2/+2, M3 the series and one frame at −2 EV.
  - Found and fixed: With M3 (series + short frame), for the last frame of the bracket only the capture data arrived, never the raw image. The result was a timeout after 10 s and a lost photo.
    - Cause: The raw output had only ring + 2 buffers. When switching, four frames of the ring are still in flight, and the last frame of the bracket no longer got a buffer.
    - Now there are three buffers of reserve (`BRACKET_RAW_EXTRA`, ≈ 75 MB).
    - The automatic mode chooses M3 in bright light. The bug was therefore first noticed in `SimpleViewfinderTest`, but only in daylight.
  - If a bracket does not run through completely, `nlg.camera` now writes which images and capture data were there.
  - Two photos in quick succession: The app locked the shutter button while the capture was running, and the merge (2–3 s on the Pixel) was part of that. A second tap was lost. Now `Capture` has two phases:
    1. The camera fetches all frames (with M3 the short frames right after the series instead of after the merge, which also gives less time for ghosts).
    2. Then the shutter button is free. Merge, recipe and development run one after the other in the order of the captures.

    Test `HdrCaptureTest.secondPhotoWhileTheFirstIsProcessed`.
- **Open:**
  - Check M2 and M3 on the Pixel with real scenes (times, shutter lag, ghosts).
  - The ring buffer limits the series to 6 frames (§3.2 provides up to 12).
  - Adjust the starting values of the rules on the Pixel.
  - M4 (night): frames up to 12 and night weight implemented (13.11.2026, §3.5). Longer times per frame by gyro open.
  - Floating-point DNG follows later.
