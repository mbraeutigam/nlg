# 22 – Exposure for the Face, Last Look Stays

As of 05.11.2026, after two wishes from the user:
- "When I take a selfie, the exposure should be based on the face and not on the rest."
- "Remember the last chosen preset when leaving the viewfinder or the app."

## 1. Exposure for the face

### Cause

The camera already exposed for the face: The viewfinder gives it the face region as `CONTROL_AE_REGIONS` (docs/18 §7). The development, however, measures the image once more itself afterwards.

`raw.meter_scale` brings the center-weighted measurement of the whole image to middle gray 0.18. The Gaussian has σ = 0.35 of the image edges, and the highlights have a limit at the 99.5% quantile. In front of a bright window, this second measurement pushed the correctly exposed face back into the dark. With a selfie this is most noticeable, because the face there is almost always off the image center and the background is often bright.

### Rule (lab and engine identical)

- If the face detection finds a face at shutter release (automatic focus point, not tapped), the recipe contains it as `face` = [x0, y0, x1, y1]. The values lie in 0 … 1 of the viewfinder image, rotated into the orientation of the sensor. The app un-mirrors the front camera in the process.
- The development converts the face to the raw. With zoom, the viewfinder is the central crop `zoom.crop` of the raw: x_RAW = 0.5 + (x − 0.5) / crop (`meterRegion` in `DevelopService.kt`).
- The development measures the mean Y in the face (highlights limited as above). It brings the face to 0.18 · `FACE_KEY`, with `FACE_KEY = 1.25` (about ⅓ stop above middle gray, skin is usually brighter than the gray card).
- The face measurement deviates from the center-weighted one by at most `FACE_LIMIT_EV = 2` stops. A misdetection of the face detection cannot ruin the photo completely this way.
- A tapped focus point takes precedence: Then the development measures center-weighted as before.
- Older recipes without `face` develop unchanged.

### Implementation

- **Lab:** `sources/raw.py` with `meter_scale(…, region=…)` and `develop_scene(…, region=…)`.
- **Engine:**
  - `MeterRegion`, `FACE_KEY` and `FACE_LIMIT_EV` in `develop/raw.h`.
  - `DevelopRequest.meter_region`.
  - C interface `nlg_develop_request.meter_region[4]`.
  - JNI: output field 10 … 13.
- **App:**
  - `Developer.Request.meterRegion`.
  - `Recipe.face`.
  - `ViewfinderController.faceForMetering` at shutter release.

### Tests

- Lab, `tests/test_raw.py`:
  - Dark face in front of a bright window: The limit of +2 stops takes effect.
  - One stop darker: The face comes out exactly at 0.18 · 1.25.
  - An empty region has the same effect as none.
- Engine: `meter_scale_face_region`, the same cases with the same result.
- JVM, `RecipeFaceTest`: reading and writing the recipe, conversion at zoom 2.

## 2. Last look stays

- When leaving the app (`ON_STOP`) and when leaving the viewfinder, `LookMemory` saves the whole look (SharedPreferences `nlg_ui`, key `last_look`, JSON). This includes film, output, light, filter, aging, cross, adjustments, origin from an own preset and the controls.
- If the Presets Factory is open, `LookMemory` saves its starting point, not the state that the user is trying out.
- At the next start, `FilmState.ensureFilm` loads this look instead of the default film Warm 400. The loader drops parts that the user deleted in the meantime:
  - **Film or output deleted:** The default film applies.
  - **Filter or aging deleted:** Only this part is dropped.
  - **Own preset deleted:** Only the origin is dropped, the values stay.
- Test: JVM `LookMemoryTest` (everything comes back, a broken entry is skipped).

## 3. Center-weighted measurement via the geometric mean

Reason: Evening photos on the Pixel came out clearly too dark after development (market square at dusk). In the median they were about 3½ stops below middle gray.

**Cause:**
- The development measures itself and brings the center-weighted average to 0.18.
- A bright sky in the image center pulls the average up strongly, everything below becomes dark.
- In the evening photo of 03.11. (street with lanterns) the median therefore lay at 0.05, almost 2 stops below middle gray.

**New (lab and engine identical):**
- Center-weighted now uses the geometric mean with the same Gaussian weight: exp(Σ w · ln Y / Σ w). Bright areas pull it up much less than the average.
- The highlights remain limited to the 99.5% quantile p as before.
- So that black does not pull the logarithm down, every value counts as at least p · 2^−`LOG_FLOOR_EV` (12 stops).
- The geometric mean is never above the average, so the photo never becomes darker than before. It becomes brighter by at most `CENTER_BOOST_EV` = 2 stops (against night images with small lights, which would otherwise clip).
- Spot and mean stay unchanged. The face measurement (§1) refers its limit of ±2 stops to the new measurement.

**Effect on the evening photo of 03.11.:** +1.4 stops. The pavement becomes bright, and the lamps clip only slightly more. The comparison is not in the repository.

**Tests:**
- Lab and engine: the parity vectors of the raw stage (`tools/make_raw_vectors.py`), regenerated.
- The tests of the face measurement calculate with the new base measurement.

## 4. The photo becomes as bright as the viewfinder

Reason: A selfie in front of a bright window with S/W neutral 400 came out almost white. The viewfinder, however, showed the face rather dark (exposure +2, shadows +0.95 set).

**Cause:**
- The viewfinder shows the camera image as the auto-exposure of the camera exposes it, and applies the controls on top of it.
- The development, in contrast, measured the raw anew itself: center-weighted or on the face (§1, §3).
- In front of the window this second measurement already raised the face by up to 2 stops. The +2 from the viewfinder then came on top. The result was about 4 stops more than the viewfinder showed.

**New (lab, engine and viewfinder identical):**
- **Measurement in the viewfinder:** The viewfinder measures the brightness of the camera image at every frame (`viewfinder/meter.cpp`, `shaders/meter.frag`).
  - Linear Y is measured as in `scene_xyz` as a grid of 64 cells in width, per cell the box mean of 4 × 4 samples.
  - From this, `grid_meter` forms the measured value: geometric mean with Gaussian weight σ = 0.35, highlights limited to the 99.5% quantile p, floor p · 2^−12.
- **Recipe:** At shutter release this value goes into the recipe as `viewMeter`. The value already excludes the HDR underexposure of the series. The viewfinder converts back the measured effect of the correction, not the reported one (as of 24.11.2026, §6). Before that date, its own exposure compensated it.
- **Development:** The development forms the same grid from the raw, in the central crop 1/`zoom.crop`, because that is the image field of the viewfinder (`luma_grid`). It scales the raw so that `grid_meter` yields the value of the viewfinder. Exposure, shadows and all other controls then act on the same basis as in the viewfinder.
- **Camera auto mode:** Face and tapped point control the camera's exposure (`CONTROL_AE_REGIONS`, docs/18 §7) and thereby already the viewfinder. With `viewMeter` the development therefore does not measure again for face or center (§1 and §3 now apply only to captures without `viewMeter`).
- **Independent of the scale:** The scale compensates any overall gain of the raw, such as the BaselineExposure of an HDR merge.
- **Development space:** It uses the same measured value.

**Limit:**
- The viewfinder linearizes the camera image with the sRGB curve, but the tone curve of the camera ISP is steeper.
- Viewfinder and photo therefore agree in the mid brightness range. Highlights and shadows may deviate slightly.

**Tests:**
- Lab, `tests/test_raw.py`:
  - `test_meter_view_*`: The image reaches the viewfinder's value, the face does not count, the scale of the raw does not matter.
  - Fixed values for the parity.
- Engine: `meter_view_parity`, the same values.
- Device: `CaptureEndToEndTest` checks that the recipe contains `viewMeter`.

### 4.1 Limit at night

Reason (22.11.2026): A night photo in the car (16.11.2026, Neon 400, HDR series with 12 frames, no tap, no face) came out almost 3 stops too bright. The highlights went far beyond white. The bloom turned that into a pink veil.

**Cause:**
- The viewfinder measured value was 0.24.
- In the raw, a good 60% of the measurement cells lie 10 to 13 stops below the brightest cell (display). 36% lie at the measurement floor (p · 2^−12).
- The viewfinder image does not reach that deep (noise floor of the preview image, the display is already clipped). Its geometric mean lies only about 2 stops below the brightest.
- To reach the same measured value, the development amplified the raw by 8.2 stops. Its own center-weighted measurement would have needed only 5.3 stops.

**New (lab, engine and app identical):**
- **Without tap and without face:** The image becomes at most `VIEW_LIMIT_EV` = 1 stop brighter than the own measurement of the development gives (center-weighted, without face).
  - The viewfinder may still make it darker than the own measurement (backlight, HDR).
- **With tap or face:** The viewfinder applies unchanged.
  - Tap: recipe `focus.source` = "tap".
  - Eye/face: `source` = "face" or "eye" or the field `face` in the recipe.
  - In these cases the user or the face detection has deliberately steered the camera's exposure, for example onto a dark subject in backlight.
- **This photo:** 6.3 instead of 8.2 stops of gain, so about 1.9 stops darker.
- **Location:**
  - Lab: `raw.meter_scale`, `view` = (value, crop, limit), constant `VIEW_LIMIT_EV`.
  - Engine: `meter_scale` in `engine/src/develop/raw.cpp` with `ViewMeter::limit`, `nlg_develop_request.view_limit` and new parameter `view_limit` in `nlg_darkroom_open`.
  - Kotlin: `Developer.Request.viewMeterLimit` and `openDarkroom(viewMeterLimit)`.
  - `viewMeterLimit(recipe)` in `core/media` `DevelopService.kt` decides this (development, TIFF export and development space).

**Limit:**
- Older photos without a tap also become darker when the user redevelops them, if they were more than 1 stop above the own measurement.

**Tests:**
- Lab: `tests/test_raw.py::test_meter_view_limit_caps_brightening` (fixed values for the parity).
- Engine: `meter_view_parity` (the same values).
- Kotlin: `RecipeFaceTest.viewMeterLimitOnlyWithoutTapAndFace`.

## 5. Quick access applies only until leaving

Brightness, shadows and color temperature in the viewfinder are settings for the current scene. They do not belong to the look. The color temperature (control on the left, since 7.11.2026) lives in the blue of the lab filtration or printing light. For slide film it lives likewise in the lab filtration, as a light filter. The app resets it in the same way on leaving.

- **Leaving:** When the user leaves the viewfinder or the app, the app resets these values to the value of the look:
  - for an own preset: to its saved values
  - otherwise: to the default values of the film
- **Remembered look:** The app saves it without the values from the quick access (`FilmState.withoutQuick`). The next time the user opens the viewfinder, it therefore starts at the values of the look.
- **Factory:** If the Presets Factory is open on leaving, the editing state stays unchanged. As before, the app remembers its starting point.
- **Other controls:** Push, contrast, grain and all further controls stay as in §2.

## 6. Exposure in the viewfinder

### Status 24.11.2026: reset

The own exposure of the viewfinder is removed. Reason (user): The brightness calculation in the viewfinder starts anew, later from zero. The description of the previous state is below as history (6.0). The fresh start can draw on this experience.

**What applies now:**
- The viewfinder shows the image of the camera auto mode.
- Face and tapped point continue to control the camera's exposure (`CONTROL_AE_REGIONS`, docs/18 §7), long press locks it.
- The camera continues to report exposure and exposure correction per frame (early report, `ExposureLog`, `ExposureReport`). The viewfinder only converts back the correction of the auto mode (HDR underexposure, docs/16 §3.2). In this way viewfinder and photo stay equally bright. Since 24.11.2026 it converts back the measured effect instead of the reported correction. There is no smoothing and no own target.
  - Reason (Pixel test 24.11.2026): The camera reports the correction immediately. Its exposure follows only over about 0.5–1 s and not 1:1 (−1⅓ EV with no effect at all, −2⅔ EV became −2.85 EV). The viewfinder flashed at every change and was then too bright or too dark.
  - `AppliedComp` (core/camera) determines the effect from the measured exposure (time × ISO). After a change of the correction, the exposure change since the last frame before counts as the effect for 1.5 s (sensor time). The effect has a limit to the range between old effect, new correction and 0. After that the effect stays put, and later changes count as scene. Without correction, the effect after the window is exactly 0.
  - `ViewfinderCamera` reports this effect per frame (`appliedCompensationEv`). It also applies to `viewMeter`. The HDR automatic mode (`HdrPlanner`) likewise converts the raw statistics back to it. Test: `AppliedCompTest`.
  - **Known weakness:** If the user pans in the 1.5 s after a change, a brighter or darker scene may count as the effect. The viewfinder is then off by up to 3 EV for 1–2 s, until HDR goes to 0 due to the motion.
  - **Finding, missing brightening:** Even without HDR the viewfinder is almost black in high-contrast scenes (window in the image) (mean ≈ 0.4% linear). The Pixel AE exposes tightly and relies on its own tone curve for brightening. The app, however, sets a fixed curve (`TONEMAP_MODE` in `ViewfinderCamera`), because the film needs the image without this curve. This brightening has been missing since the removal of the own brightness calculation. The fresh start is below.
- `viewMeter` (§4) stays. It is the measured value of the camera image on screen without the HDR underexposure. The development brings the raw to it. The night limit (§4.1) stays.
- The camera calibration against the raw (6.1, color only) stays.
- Images for `take_detect_frame` now exist only for the depth estimation of the bokeh.

**Removed:**
- `auto_ev`, gain and target (`auto_gain`, `auto_goal`).
- The operating modes scene, follow camera and hold, `follow_goal_ev`.
- `AUTO_TARGET` (0.18) including the earlier surcharge, the limit −4 … +5 EV, `DisplaySmoother`.
- The diagnostic line "auto_ev jump", the face measurement in the viewfinder at default.
- The metering modes (docs/30) and the desaturation near black (6.2).

### Fresh start 24.11.2026: brightening via the camera and global lift

The missing brightening (see "Finding" above) returns in two stages. First the camera itself brightens, and the viewfinder raises the rest globally. There is still no own exposure, no per-scene target and no operating modes.

- **Need (`DisplayLift`, `engine/src/viewfinder/metering.*`):** The need in EV follows from the center-weighted geometric mean of the scene (§3, `grid_meter`, converted back to the camera without correction). The metering target is 0.18 (`kTarget`, middle gray like the own measurement `meter_scale` of the development). With 0.10, viewfinder and photo were about 0.85 EV too dark. The lift only brightens and never darkens. `need()` is the unsmoothed need (`nlg_viewfinder_lift_need`, JNI, `Viewfinder.liftNeedEv`).
- **Lift in the viewfinder:** The lift `ev()` is a single value for the whole image. It has smoothing with time constant 0.3 s (`kTauS`) and a limit of at most 5 EV (`kMaxEv`). The first measured value applies immediately.
- **Limit in the viewfinder (`shown()`, `kMaxShownEv`):** The viewfinder lifts the scene by at most 3 EV, plus a positive camera brightening. More than that shows the 8-bit image as red blotches and noise in the shadows. The viewfinder always converts an HDR underexposure back in full (gain up to 3 + 3 = 6 EV) so that HDR switches do not change the brightness.
  - Discarded: A limit for the gain per camera image (lift minus correction ≤ 3 EV, temporarily 5 EV). It made the viewfinder jump by 2–3 EV at every HDR switch (−3 ↔ 0 EV).
- **Photo:** `viewMeter` gets the full lift `ev()`, not the limited `shown()`. The app makes the photo from raw frames (with HDR from many averaged ones), and the limit only concerns the noise of the viewfinder image. On the Pixel, photos thereby land at the measured value ≈ 0.18.
- **Longer exposure of a plate (`PlateDim`, 14.12.2026):** The wet plate and the photo booth hardly see lamp light and expose longer in low light (`modules/collodion/README.md`). The viewfinder takes the grid of the last metered frame, with the camera calibration. It converts it to the light of the photo (without the correction of the camera, with the unsmoothed need), and smooths the value with 0.3 s. Because of the unsmoothed need, the plate does not swing while the lift still follows. This only reads the meter: the metering value, the need and the camera stay as they were.
- **Brightening via the camera (`HdrPolicy.brightEv`, `brightRoomEv`, `settleBright`):** The camera exposes dark scenes brighter by the need, because that is less noisy than a lift in the 8-bit image.
  - Positive exposure correction up to +2 EV (`MAX_BRIGHT_EV`), rounded down in ⅓ EV. It applies only as long as the highlights do not burn out: The 99.9% quantile (`RawStats.peak`) must not reach `CLIP_LEVEL` with `HEADROOM_RESERVE_EV` reserve. Without statistics 0 applies.
  - Hysteresis ⅔ EV (`SETTLE_DOWN_EV`). Less comes immediately if the highlights demand it. After a decrease there is no increase for 5 s (`REBOUND_MS`), otherwise it oscillates (on the Pixel 1 → 0 → 1 every second).
  - The brightening applies only without HDR underexposure and only `REBOUND_MS` after the last one, otherwise the just-protected highlights burn out again. It applies only for single frame and series, because highlight series and exposure bracket calculate with fixed distances to the reference exposure.
  - `AppliedComp` now permits positive correction. The measured effect is positive = brighter.
- **Ring buffer paused (`ViewfinderCamera.ringPaused`):** During a capture (series with trailing frames, exposure bracket) the app pauses the ring buffer briefly. Then the `HdrPlanner` changes nothing. Before, it set the correction to 0 in the middle of the capture and right back again, and the viewfinder flashed.
- **Checked on the Pixel (24.11.2026):** The dark room is clean (camera +2 EV, effect +1.9). The lamp scene is stable without pumping. The photo in a night scene is no longer too dark.
- **Tests:** `HdrPolicyTest` (brightening, headroom from the 99.9% quantile, colored light, hysteresis), `AppliedCompTest` (positive correction), `RawStatsCalcTest`, `test_metering` (engine, among others `display_lift_shown_limit`).
- **Done (24.11.2026, docs/11 §3.5, docs/20 §3):** The "grainy" look of bright walls in the photo demonstrably comes from the colored grain of the film `warm400` (`warm100` with grain 0: color noise 2.0 instead of 11.5). It does not come from HDR or sensor. The fix has two parts. The color layers have a common share (luminance grain instead of colored speckles). The base strength is 2 instead of 3.

### 6.0 Until 24.11.2026: own exposure (removed, history only)

The following description no longer applies. It stays for the fresh start.

Reason: In dark scenes with highlights the image was too dark overall, details in the shadows were lost, and the brightness pumped when panning.

**Cause:**
- The brightness came solely from the Pixel's auto-exposure. It deliberately exposes dark scenes tightly and otherwise only raises the shadows with its own tone curve.
- The viewfinder requests the pure sRGB curve (viewfinder and photo equal, docs/07). Therefore this raising does not occur.
- Every readjustment of the auto mode was immediately visible in the viewfinder.

**New:**
- The camera reports per frame exposure time, ISO and boost, and the exposure correction of the auto mode (`ViewfinderCamera.onExposure`, see below). The viewfinder assigns them to the frame via the sensor timestamp.
- The viewfinder holds a scene gain, log2, scene = measured value / exposure. On every frame `auto_ev` = gain − log2(exposure of this frame) applies, with a limit of −4 … +5 EV. In this way changes of the auto mode are invisible.
- Target of the gain per operating mode:
  - **Scene** (normal): The viewfinder brings the geometric mean (§3) to the target `AUTO_TARGET` = 0.18 (middle gray).
  - **Follow camera** (face or tapped point controls `CONTROL_AE_REGIONS`): The image is as bright as the camera exposes it. The same distance of the target from middle gray comes on top (currently 0).
- **Surcharge (07.11.2026):** With middle gray 0.18 as the target, photos on the Pixel came out too dark throughout (street scenes under overcast sky). First the app added +1.5 EV. That was too bright on the Pixel (clipped highlights indoors). Then it added +1 EV. With average or image center as the default metering mode (docs/30), the surcharge is no longer needed after checking on the Pixel (user). It is 0 again (`AUTO_EV_BIAS` in the controller, `kMidGray` in the engine).
  - **Hold** (exposure locked): The gain stays put.
- Against pumping, `DisplaySmoother` (`metering.h`) smooths the *displayed* brightness in three steps. When the operating mode switches, it likewise crossfades:
  1. The measured value in EV is low-pass filtered (τ = 0.45 s). Outliers and flicker disappear.
  2. Hysteresis ⅓ EV on the smoothed value. Once exceeded, the target follows the smoothed value continuously until it comes to rest (change below 0.1 EV/s). A hysteresis alone would let the target trail in steps and stand up to ⅓ EV before the final value.
  3. The gain follows the target critically damped (spring without overshoot, τ = 0.4 s, soft start) and at most at 1.25 EV/s. Tuned on the Pixel: 1.5 EV/s with 0.3 s was too harsh, and 1.0 EV/s with 0.5 s was too sluggish.
  - Reason (18.11.2026, Pixel, front camera with face measurement): The metering target jumped back and forth by up to 2 EV within a few seconds. With ⅓ EV hysteresis on the raw target and τ = 0.6 s, every jump over ⅓ EV set a new target. The viewfinder pumped (measured peak rate 3.9 EV/s), and the changes felt too harsh.
  - The photo stays unchanged: The app continues to develop it to `auto_goal` (raw target with ⅓ EV hysteresis), not to the smoothed display (see below).
- The HDR underexposure (docs/16 §3.2) compensates the gain by itself. The earlier surcharge on `ev` in the viewfinder and on `viewMeter` is dropped.
- **Real exposure and correction separate (21.11.2026):** The camera reports two values separately. One is the real exposure of the frame. The other is the exposure correction of the auto mode in this frame (`ViewfinderCamera.onExposure`, `ExposureReport`, `Viewfinder.setFrameExposure(…, compEv)`).
  - Reason: The camera reported t · ISO · boost · 2^−correction. The HDR automatic mode changed the underexposure k (up to 3 EV, at most once per second). The camera image then immediately became darker or brighter by Δk, but `auto_ev` stayed the same. Only the smoothing pulled the gain along over 1–2.5 s. The viewfinder jumped and recovered.
  - Now `auto_ev` divides by the real exposure. A change of k cancels in the same frame, and the viewfinder stays equally bright. The target of the scene also does not change.
  - **Follow camera** needs the correction. The target is the exposure that the camera would have chosen without correction, i.e. log2(exposure) − correction plus the distance of the target from middle gray (`follow_goal_ev`). Before, the viewfinder in this operating mode was too dark by k.
  - Frames with fixed exposure (long exposure) report the correction 0.
- **Report exposure earlier (21.11.2026):** The viewfinder image often arrives before its capture result (image on thread `nlg-preview`, results on `nlg-camera`). Then `auto_ev` took the exposure of an earlier frame, and every readjustment of the auto mode was visible for one frame. `frame()` does not wait for the data (no additional stutter). Instead the camera reports earlier (`EarlyExposure`):
  - Requests with fixed exposure (AE off, e.g. long exposure): The report comes already in `onCaptureStarted` from the request.
  - Otherwise the report comes from partial results (`onCaptureProgressed`) as soon as time and ISO are in them (and the boost, if the camera reports it). If necessary, the correction comes from the request.
  - The complete result replaces the early report (`ExposureLog`, same timestamp). If data is missing, the newest older exposure applies as before, and the metering target stays put.
  - Whether the Pixel delivers time and ISO in partial results has not yet been checked. The 5 s report of the viewfinder states "exposure for frame x of n" for this.
- **Single frame without ring buffer:** `captureDng` also sends its frame to the viewfinder and now reports its exposure likewise. Before, it did not report the exposure, and the viewfinder showed the frame with the exposure of an older one.
- **Diagnostics:** If `auto_ev` jumps by more than 0.5 EV between two frames, the viewfinder writes a line: "auto_ev jump" (tag `nlg.viewfinder`, level D, at most 4 per second). The line contains these items:
  - the timestamp
  - whether the exposure belongs to the frame (otherwise the timestamp of the data used)
  - the exposure and the correction
  - `auto_gain` and `auto_ev` before → after

  Check: `adb logcat -s nlg.viewfinder:D`.
- **Exposure bracket not in the viewfinder (21.11.2026):** The frames of the bracket (highlight series −2/−4 EV, bracket 0/−2/+2 EV, docs/16 M2/M3) now go only to the raw output, not to the viewfinder (`captureBracket`). Before, they were a target of the viewfinder, and the camera reported them without the factor 2^k. After the shutter release the image flashed dark or bright. The viewfinder holds the last image meanwhile. The camera no longer reports their exposure. Otherwise a following frame without its own data would take it as a fallback.
  - **Tests:** `follow_goal_ignores_hdr_correction`, `exposure_log_exact_fallback_and_replace` (engine), `ExposureReportTest`.
- `viewMeter` is the measured value with the *target* of the own exposure (`auto_goal`), not with the currently smoothed gain (`auto_gain`). The development brings the raw to it as in §4.
  - Reason (17.11.2026, Pixel): Anyone who panned shortly before the shutter release got the brightness from the middle of the adaptation (time constant 0.6 s). Measured `viewMeter` at shutter release 0.12 … 0.87 instead of about 0.18, and photos up to 2.3 stops too bright or too dark. A restaurant photo of 16.11. lay at 0.057.
  - Consequence: The photo shows the brightness that the viewfinder currently steers toward. Directly after a pan it may therefore deviate somewhat from what the viewfinder shows at that moment.
- Without film preview ("Vorschau aus" (preview off)) no own exposure takes effect.

### 6.1 Camera calibration against the raw (18.11.2026, off for now; stays after the reset of 24.11.2026)

Reason: The viewfinder takes the camera image (YUV) as sRGB/D65. The image processing of the camera, however, bends the dark tones. The viewfinder then deviates from the photo that the app develops from the raw.

**Measured values (Pixel, 18.11.2026):** In the shadows the viewfinder image lacks 30–50% green compared to the raw (magenta). In the midtones the channels deviate by ±15–20%.

**Procedure:**
- `meter.frag` additionally writes the linear RGB per cell (G, B, A of the metering target, `FrameMeter::rgb_grid()`). While the calibration runs, the viewfinder holds the grids of the last 32 frames with timestamp (`calib_store`).
- `ViewfinderCamera.calibSample` computes about 1× per second (`CALIB_EVERY_MS`) a grid in the size of the metering grid (`RawCalibGrid`). It uses a raw frame of the ring with the same timestamp as the viewfinder image. The computation covers these items:
  - quads in steps of `STRIDE`
  - black level per CFA position (`SENSOR_DYNAMIC_BLACK_LEVEL`)
  - white level
  - edge shading from the lens shading map (bilinear)
  - a cell with more than 1% clipped quads is dropped

  The computation runs on a background thread, and the app copies the needed rows under the ring lock. It runs only at zoom ≈ 1.
- The engine (`calib_raw`) turns camera RGB into linear sRGB D65 like the development (`camera_to_xyz` from the color matrices and `SENSOR_NEUTRAL_COLOR_POINT`, CAT16 to D65, `CameraCalib::camera_to_srgb`). It passes the result with the viewfinder grid of the same timestamp to `CameraCalib::add`.
- `CameraCalib::add` takes only calm cells (neighbors below `kEdgeEv` in viewfinder and raw).
  - The overall brightness k is the median of the log2 brightness ratios. It was a matter of the own exposure (removed 24.11.2026). Now it is only the overall factor of the camera auto mode.
  - Per brightness level of the viewfinder image (`kBins` levels of `kStep` EV from `kLo`), the engine forms the ratio of the *sums* raw/viewfinder per channel. It subtracts k, limits the result to ±`kMaxEv` and tracks it gradually (`kUpdate`). Levels without data take the nearest measured one.
  - Sums instead of the median of the logarithms: The median discarded noisy cells with channel ≤ 0 and raised blue too strongly by 0.3–0.5 EV in the dark (documented in the lab on the pairs).
- `step()` leads the applied correction softly with `kApplyTauS` from the identity to the target. There are no jumps.
- Shader (`scene_xyz` in `film_common.glsl`): With `cam_corr_range.w > 0.5` the shader multiplies each channel by 2^(curve over log2 Y of the linearized camera image), linear between the levels. `FilmPass::set_camera_correction` writes curve and range into the UBO (`cam_corr`, `cam_corr_range`).
- `calibReset` at camera start.

**Limits:**
- Local interventions of the camera remain. The curve depends only on the brightness.
- Only at zoom ≈ 1. Otherwise the raw does not cover the image crop.
- On a module switch it is assumed that the raw covers the viewfinder's image crop.

**Status:** `CameraCalib::kApply = false`: The calibration measures (log line "camera calibration"), but does not yet take effect in the image. It stays off until the device test after the switch to sums is available. Before that, dark tones became bluish instead of magenta. Tests: `test_camera_calib.cpp` (green deficiency in the shadows, soft start from the identity, matrix for an sRGB camera).

### 6.2 Desaturation near black (20.11.2026, removed on 24.11.2026)

Removed together with the own exposure (user: brightness calculation in the viewfinder starts anew). `vf_dark`, `vf_dark_tint`, `dark_desat`, `dark_tint` and `dark_tint_update` no longer exist. The description stays as history.

- **Cause:** In very dark scenes the camera delivers only a few 8-bit levels above black (measured: all values 0 … 7 of 255). The YCbCr→RGB conversion clips channels (e.g. green = 0 in 81% of the pixels), and the color comes in 2×2 blocks. With up to +5 EV brightening these become red-violet areas with a blotchy pattern (earlier also green speckle).
- **Rule:** Pixels just above black lose their color and take on the light color of the camera image. The brightness stays.
  - Weight by luma Y′ (sRGB-encoded, BT.601) of the pixel: fully up to 3/255, not at all from 10/255 (smoothstep).
  - Strength via the own brightening: starting at 2 EV, full from 4 EV (smoothstep).
  - Light color: mean of the metering grid (linear, normalized to Y = 1, per channel 0.2 … 3). It uses only images with mean Y ≥ 0.005 and tracks by 10% per measurement. In almost black images the last one stays.
  - Viewfinder only (camera input), photos unchanged.
- **Discarded:**
  - Box mean of the color (orange blotches, because averaging clipped values spreads the error).
  - Desaturation to gray instead of to the light color (shadows under lamp light became gray).
- **Implementation:** `film_common.glsl` (`scene_xyz`, uniforms `vf_dark`, `vf_dark_tint`), `FilmSettings::dark_desat` and `dark_tint`, `film_pass.cpp` (`kDarkDesatFull`, `kDarkDesatNone`), `viewfinder.cpp` (`kDarkDesatEv0`/`kDarkDesatEv1`, `dark_tint_update`).
- **Check:** Device test in the dark at 22:15 with and without desaturation. Without desaturation there is a red-violet veil with red blotches. With desaturation there is an evenly neutral dark brown.

## 7. Low light: white balance, color and gain

Reason (16.11.2026): Two photos of shoes in an almost dark footwell (Warm 400, HDR series with 12 images of 1/15 s each, ISO 376) had red and magenta fringes and green blotches. There was no light leak, no vignette and no Gealtert (aged). The white balance of the camera estimated 9,300 and 11,400 K. The image was very blue.

**Cause:**
- The signal was mostly only 1 to 15 levels above black (16 bit, white 65535, black 4096).
- The development brought the raw to the measured value of the viewfinder (§4) and amplified by 10.2 and 11.5 stops in the process.
- The black level is a fixed value per color channel. The actual black deviates from it at the sensor edge by fractions of a level (red left −0.6, right +1.5 levels).
- White balance (red × 2.3) and gain turn this into color gradients.
- The lens shading correction changes only 1 to 10% and is not the cause.
- With so little light, the white balance of the camera also rests on noise.

**New (lab and engine identical):**
- `low_light` in `nlglab/sources/raw.py` and in `develop/raw.cpp`, only for mosaic raw, not for LinearRaw from finished images. It runs after the opcodes, on the image crop, before the conversion to XYZ. Levels are each log2 of the signal relative to white.
- **White balance:**
  - The measured value is the center-weighted geometric mean of the green (`grid_meter`, in the viewfinder's image field).
  - Below −11.5 the white balance moves in mired toward the default 5,500 K (neutral, the user's choice over warm 3,200 K). Below −13 it moves completely. In between it transitions softly (smoothstep).
  - The neutral for 5,500 K comes from the DNG color matrices (`neutral_for_cct`).
- **Color:**
  - The local signal is the box mean of the white-balanced brightness 0.25 R + 0.5 G + 0.25 B. The radius is the long side / 512, at least 1 pixel.
  - Where it is below −10.5, the color runs toward the brightness. Below −13 it is completely gray.
- **Gain:** The scale of the measurement has a limit of at most 9.5 stops (`GAIN_LIMIT_EV`). Very dark scenes then become darker than the viewfinder.
- With enough light nothing changes.
- **Result:**
  - On the two photos there are no more red fringes and green blotches. The white balance is at 5,500 and 5,850 K, the gain at 9.5 stops.
  - Control test: The night photo of the church (gain 6.7 stops, camera white balance 2,423 K stays) stays practically unchanged. The selfie with the front camera (3.3 stops) also stays practically unchanged. With the church the deepest shadows become somewhat more neutral.
  - Good night photos need 3.5 to 7.5 stops.

**Limit:**
- The viewfinder still shows very dark scenes brighter than the photo, because it does not know the limit.
- The thresholds come from two captures from the Pixel.

**Tests:**
- Lab, `tests/test_raw.py`:
  - `test_low_light_keeps_bright_images`
  - `test_low_light_turns_noise_level_grey_and_neutral`
  - `test_low_light_blends_white_balance_in_between`
  - `test_gain_is_limited`
  - `test_low_light_parity_values` (fixed values)
- Engine, `tests/test_raw.cpp`: `low_light_parity`, the same values.
- The synthetic night vectors `night_dark` and `night_dusk` (`lab/tools/make_raw_vectors.py`) now end up at 5,498 K.

## 8. Pure highlights: hue from the neighborhood

Reason (19.11.2026): Photo from the car on the highway in fog (preset Standard, rear camera). Green highway signs became garish green, with speckled rings around white areas. Tail lights became garish red with grainy dots.

**Cause:**
- In the raw almost nothing is burned out there (0.0004% of the pixels). The white only arises because the exposure goes to the dark car interior.
- The green sign lies outside sRGB. In the scene (linear, relative to middle gray) green is around 35. Red jumps from pixel to pixel between −3.4 and +2.5 due to noise.
- The per-channel tone curve and the hue preservation of the output (`hue.py`, since 18.11.) turn this into garish, colorful speckles.
- Film grain is not the cause (practically the same without grain).
- The viewfinder does not have the problem, because its image already comes denoised from the camera.

**New (lab and engine identical):**
- `hue_smooth` in `nlglab/sources/raw.py` and in `develop/raw.cpp`, only for mosaic raw. It runs directly after `low_light`, before the conversion to XYZ.
- The computation is in linear sRGB, white-balanced: camera RGB → XYZ → CAT16 from the neutral to D65 → sRGB (`hue_smooth_matrix`). In camera RGB it was not enough. There the green sign is not "pure" enough, and the speckles only arise at the conversion to sRGB.
- Per pixel, q is the ratio of each channel to the brightest (linear, also < 0). The purity is 1 − min(q), and the weight is a smoothstep between 0.85 and 0.95 (`HUE_PURITY_LO/HI`).
- Only pure pixels change, and only pure neighbors count. The engine averages their q over a box, weighted with their purity. The radius is the long side / 1000 (`HUE_DIV`), at least 1 pixel. The brightest channel keeps its value, and the mixing uses the own purity.
- The engine computes in strips of 128 rows from top to bottom.
  - The source (q·purity and purity) of the needed rows lies in a buffer. The engine always creates it from the values before the smoothing.
  - The box sum runs vertically and horizontally as a running sum, so the effort does not depend on the radius.
  - On the 12 MP test image (emulator) it takes 83 ms. The first version with individual access to all neighbors needed 246 ms. The memory peak is unchanged.
- Discarded:
  - Smoothing of the logarithms: unusable at values near 0 and below.
  - Extending the weight to all neighbors of a pure pixel: Gray next to colored lines got a tint. The green route in the navigation display lost color. A display edge became cyan.
  - Smoothing in the output (shader): It would have needed an additional pass in `film.frag` and `FilmPass`.
  - Letting the hue preservation fade out in the highlights: Tail lights became white-yellow.

**Result:**
- On the highway photo (lab) the tail lights are smooth red instead of speckled, and the sign is clearly calmer. Navigation display and display edge stay unchanged.
- A good 0.2% of the pixels change visibly.

**Limit:**
- Pixels at the edge of a light whose purity falls below 0.85 due to the noise stay as they are. A few bright pixels thus remain at the sign.
- The thresholds come from one capture.

**Tests:**
- Lab, `tests/test_raw.py`:
  - `test_hue_smooth_maps_neutral_to_grey`
  - `test_hue_smooth_leaves_ordinary_colours`
  - `test_hue_smooth_calms_noisy_light_and_keeps_brightness`
  - `test_hue_smooth_keeps_thin_line_and_grey_next_to_it`
  - `test_hue_smooth_parity_values` (fixed values)
- Engine, `tests/test_raw.cpp`: `hue_smooth_parity`, the same values.
- The time is in `RawTimings::xyz_hue`.
