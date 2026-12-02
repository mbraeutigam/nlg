# 18 · Focus Circle and Automatic Focus Point

Plan dated 03.11.2026. Supplements docs/14 §2 (focus) and §4.1. Today the focus ring appears only after a tap. Without a tap, the continuous autofocus of the camera runs invisibly. New: The focus circle is **always** visible, at rest in the center of the image. If the app chooses the focus point itself (automatic focus), **the circle jumps to that spot**.

## 1. Starting point

- **Tapping** (docs/14 §4.1, implemented): `ViewfinderController.focusAt` sets `CONTROL_AF_REGIONS`/`CONTROL_AE_REGIONS` (viewfinder point → sensor via `MeteringGeometry`), AF in AUTO mode with trigger, after 5 s back to continuous AF. Long press locks. `FocusRing` draws the ring only while `focusPoint` is set. The state comes from `CONTROL_AF_STATE`.
- **Without tapping:** `CONTROL_AF_MODE_CONTINUOUS_PICTURE` without regions. The camera decides itself, mostly center-weighted. **Android does not report where it focuses.** `CONTROL_AF_REGIONS` in the result is only the echo of the request. A circle that follows the "camera's point" is therefore not possible. The automatic point must come from the app. The app gives it to the camera as a region.
- **Face detection of the camera** (`STATISTICS_FACE_DETECT_MODE`, level SIMPLE: rectangles and confidence) runs in the image processor. It costs the app practically nothing and delivers faces with every result. The app does not use it today, and the camera report does not capture it. It is not yet in `devices/` whether the Pixel 11 Pro offers it (experience: Pixel devices offer SIMPLE, the emulator does not).

## 2. Behavior

### 2.1 Focus circle

```
  Rest (center)         Face detected           Tapped                 Locked
  ┌──────────────┐      ┌──────────────┐      ┌──────────────┐      ┌──────────────┐
  │              │      │   ◯ ← jumps  │      │        ◯     │      │        ◉     │
  │      ◌       │      │   (face)     │      │ (finger)     │      │ AF/AE locked │
  │              │      │              │      │              │      │              │
  └──────────────┘      └──────────────┘      └──────────────┘      └──────────────┘
  thin, semi-transparent  white, size ~ face    white as today        with dot
```

- **Always visible** as long as the camera has autofocus. Without autofocus there is no circle, and as today only the exposure metering works on tap.
- **Rest:** The circle is in the center of the image. It is thinner (1 dp) and semi-transparent (≈ 50% white), so it does not disturb during composition. The states are as today. Searching: the circle pulses slightly. In focus: the circle is fully white for a short time (≈ 300 ms). Not in focus: the circle is red only after a tap. In continuous AF, "out of focus" is the normal case while the camera searches, and the circle would flicker.
- **Jumping:** If the focus point changes (face, tap, return to the center), the circle glides to the new location in ≈ 150 ms (`animateOffsetAsState`, ease-out). There is no hard jump, but the circle is fast enough to follow the movement.
- **Size:** Center and tap are as today (radius 34 dp). With a face, the radius adapts to the face (half the diagonal of the rectangle). The limits are 28–90 dp.
- **Format mask:** If the point is outside the visible format (e.g. 1:1 on a 4:3 sensor), the app ignores it. Only faces inside the mask count.

### 2.2 Automatic focus point

The first applicable rule in this order applies:

1. **Locked** (long press): The point stays until you tap (as today).
2. **Tapped:** The point of the finger applies for 5 s (as today). Then continue with 3.
3. **Face:** If there are faces with confidence ≥ 50 (scale 1–100), the app chooses one (§2.3). The circle and `CONTROL_AF_REGIONS`/`CONTROL_AE_REGIONS` go to this face.
4. **Center:** Otherwise the image center applies, with continuous AF without given regions (as today).

### 2.3 Which face, and staying calm

- **Choice:** The app chooses the largest face. If two faces are within 20% of each other in size, it chooses the one closer to the image center. The chosen face keeps its priority until another face is at least 1.5 times as large. The face is identified by the ID from `Face.id` if the camera provides it, otherwise by the largest overlap with the previous rectangle.
- **Hysteresis:** The app adopts a new face only when the camera detects it for **300 ms** in a row. A lost face stays the focus point for **1 s** before the circle glides back to the center. Small movements (< 5% of the image width) change only the circle, not the request to the camera. This way the camera does not refocus with a new region every frame.
- **Exposure:** The AE region follows the face (faces are correctly exposed). The exposure correction "Helligkeit" (brightness) stays unaffected (it acts on the film, docs/14 §2).
- **Shutter release:** The photo takes the point that currently applies. The recipe stores the point with its origin (`focus.source`: `tap`, `face`, `center`) for information.

### 2.4 Setting

"Kameraansicht → Autofokus: **Gesichter bei Frontkamera, sonst Mitte** / Gesichter und Mitte (beide Kameras) / Nur Mitte" (camera view → autofocus: faces on the front camera, otherwise center / faces and center (both cameras) / center only) (09 §4).
- **Default (since 7.11.2026):** Faces only on the front camera. On the rear camera, face detection is off and saves battery (docs/32 §7). When you switch cameras, the viewfinder decides anew.
- **Both cameras:** the earlier behavior. A stored `FACES` (old default) falls back to the new default.
- **Center only:** This switches the face detection of the camera off completely.
- **Metering mode "Gesicht"** (face) (docs/30, removed on 24.11.2026, so this line no longer applies) turns the detection on for both cameras, independent of this setting.

 If the camera cannot detect faces, the setting shows "Nur Mitte (Kamera ohne Gesichtserkennung)" (center only (camera without face detection)). You cannot select it.

## 3. Implementation

### 3.1 Camera (`core/camera`)

- `CameraProbe`: `STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES` and `STATISTICS_INFO_MAX_FACE_COUNT` in `CameraCapabilities` (`faceDetect: Boolean`, SIMPLE preferred, otherwise FULL) and in the camera report (`devices/`).
- `ViewfinderCamera`: The request has `STATISTICS_FACE_DETECT_MODE` (only the viewfinder repeating request, not the raw capture). The camera sends `STATISTICS_FACES` (rectangle, confidence, ID) from every result to the controller via a callback `onFaces`. It does this only on change, at most 10 times per second.
- **Regions in continuous AF:** Today `ViewfinderCamera` sets `CONTROL_AF_REGIONS` only in AUTO mode. New: regions also in `CONTINUOUS_PICTURE` mode (the camera takes them into account there), without an AF trigger. New function `setAutoRegion(region?)`: null means no regions (center, the camera decides).
- **Back-calculation sensor → viewfinder:** `MeteringGeometry.toViewfinder(rect, …)` is the inverse of `region`. It converts a rectangle in coordinates of the active sensor area to a center (u, v) and a radius in the viewfinder. It accounts for rotation, mirroring (front camera) and the zoom crop from the result (`SCALER_CROP_REGION` or zoom ratio).

### 3.2 Selection (`feature/viewfinder`, pure logic)

- New class `AutoFocusPicker` without Android dependencies: It receives faces (in viewfinder coordinates, with timestamp) and the crop of the format mask. It delivers the point according to §2.2/§2.3 (choice, priority, 300 ms/1 s, 5% threshold). This makes the whole logic testable in the JVM test.
- `ViewfinderController`: `focusPoint` gets an origin (`FocusSource.TAP`, `FACE`, `CENTER`) and a radius. Tap and lock work as today. Without both, the point of the `AutoFocusPicker` applies. If this point changes beyond the threshold, the controller calls `setAutoRegion`.
- After the 5 s of a tap, the point goes back to the automatic point instead of "no point" (`clearFocus` sets it to CENTER or FACE).

### 3.3 UI

- `FocusRing` always draws (except without autofocus). Position and radius are animated. The style depends on the origin (center: thin, semi-transparent. Face/tap: white, 1.5 dp. Locked: with dot). Pulsing is only a slight change of opacity (center 0.35–0.6, otherwise as today).
- This applies in the simple view, full view and Presets Factory (same `FocusRing`).
- **Energy:** The animation runs only during a movement or search. At rest the circle draws once and stays (no endless animation, docs/08).

### 3.4 Recipe and settings

- `RecipeFocus` + `source` (`tap`, `face`, `center`). Older recipes without the field count as `tap`.
- `AppSettings.autoFocus` (`FRONT_FACES`, `ALWAYS_FACES`, `CENTER`), in `SettingsCatalog` under "Kameraansicht" (camera view).

## 4. Tests

- **JVM:** `AutoFocusPicker` tests: largest face, tie → closer to the center, priority with factor 1.5, 300 ms until adoption, 1 s holding after loss, 5% threshold, faces outside the format mask do not count. `MeteringGeometry.toViewfinder` tests as the inverse of `region` at all rotations, mirrored and with zoom (there and back yields the point).
- **Instrumented (emulator):** The circle is at rest in the center (`focusPoint.source == CENTER`). Tapping sets it to the finger, and after 5 s it goes back to the center. The recipe carries `source`. The emulator detects no faces. The test checks the path face → circle → region with injected faces (test access on the controller, like `burstOverride`).
- **Pixel:** Face detection is present (report). The circle follows a face calmly (no jitter, no constant refocusing). When the face leaves the image, the circle goes to the center after 1 s. The front camera is mirrored correctly. The circle is correct with 2× zoom. The frame rate is unchanged.

## 5. Steps and effort

1. **Focus circle always visible** in the center, gliding on change, return to the center after tapping – small. It is immediately visible, independent of face detection.
2. **Faces from the camera:** capability in the probe and report, `onFaces`, regions in continuous AF, `MeteringGeometry.toViewfinder` – medium.
3. **`AutoFocusPicker`** and connection in the controller, origin in the recipe, setting – medium.
4. Tests (JVM, emulator with injected faces), then check on the Pixel – small to medium.

**Status 03.11.2026:** Step 1 is implemented. `FocusRing` always draws (camera with autofocus). At rest it is in the center, 1 dp, 50% white, and briefly fully white while focusing. A tap works as before. The position glides in 150 ms (`animateOffsetAsState`). The controller now reports the AF state also without a tap, but only on change (before, it started one coroutine per frame). The emulator check showed: the circle is in the center, tapping sets it to the finger, and after 5 s it glides back. Red "not in focus" appears only after a tap.

**Steps 2–4 (03.11.2026):**
- Camera: `CameraCapabilities.faceDetectMode` (SIMPLE preferred, otherwise FULL) in the probe and report (`faceDetect`). `ViewfinderCamera.setFaceDetect` sends faces from `STATISTICS_FACES` every third frame (≈ 10× per second, also empty) to `onFaces`. `setAutoRegion` sets the AF and AE region in continuous AF as long as no point is tapped.
- Geometry: `MeteringGeometry.sensorToView` and `sensorRectToView` (inverse of `viewToSensor`/`region`, with rotation, mirroring, zoom as crop).
- Selection: `AutoFocusPicker` per §2.2/§2.3 (confidence ≥ 50, largest face, tie → closer to the center, priority up to 1.5×, 300 ms until adoption, 1 s holding, 5% threshold for the camera, only inside the format mask). The circle follows the face every time. The camera region follows only above the threshold.
- Controller: `autoPoint` (face) next to `focusPoint` (tap). Tapping discards the automatic point. Switching cameras resets it. Recipe `focus.source` (`tap`, `face`, `center`). Older recipes count as `tap`. Without tap and face, the recipe now contains the center.
- Setting "Autofokus: Gesichter und Mitte / Nur Mitte" (autofocus: faces and center / center only) (`AppSettings.autoFocus`). It is grayed out without face detection of the rear camera.
- Focus circle: on a face it is white, with a radius of half the diagonal of the face (28–90 dp).
- Tests: JVM `AutoFocusPickerTest` (9), `CameraControlsTest` (inverse, face rectangle), recipe, settings. Instrumented `AutoFocusTest` with injected faces (`injectFaces`). Afterwards the viewfinder ignores the reports of the camera, because the emulator camera reports empty lists.
- Fixed along the way (docs/16): The exposure bracket picked up frames of the running series and occupied all eight raw buffers (`maxImages (8) has already been acquired`). The app crashed on a photo when the automatic mode chose "HDR-Reihe" (HDR bracket). Now only the newest frames stay open. The bracket is complete when the image with the same timestamp is there for every capture.
- `AutoFocusTest` is green on the Pixel 11 Pro (3 tests). The screen must be unlocked, otherwise the camera does not run.
- The Pixel 11 Pro offers face detection OFF/SIMPLE/FULL, up to 10 faces, on all cameras (`dumpsys media.camera`). The app takes SIMPLE. FULL makes the eye focus (§6) possible.
- Checked by hand on the Pixel (03.11.2026, front camera, person in front of the camera): The circle sits on the face (mirroring correct). It follows when moving without jitter. With 2× zoom it is still on the face (the 90 dp limit then limits the circle). Face gone → center after ≈ 0.9 s. Back in the image → on the face after ≈ 0.4 s. The frame rate is unchanged (quality level L3, 25 ms per frame). The rear camera also found a face. Level SIMPLE delivers no face IDs (all −1), so the selection holds the face via the overlap. The log `nlg.viewfinder` states the number of faces and every jump of the circle.

## 6. Open / later

- **Subject instead of just face** (animal, object): This would need an on-device detection model (e.g. object detection with a small TFLite model or a Play services library). That costs compute time per frame and a new dependency. Decide only after faces run on the Pixel.
- **Focus peaking** (docs/07 §7) remains a separate plan.

## 7. Eye focus and calm circle (03.11.2026)

The app implements this after the check on the Pixel (which has level FULL).

- **Camera:** Face detection FULL comes before SIMPLE (`faceDetectMode`). FULL delivers eye points and fixed IDs (the face thus holds via the ID, not just via the overlap). `ViewfinderCamera.Face.eyes`, conversion with `MeteringGeometry.sensorPointToView`.
- **Which eye:** only for faces from 15% of the image height and with both eyes. If the head turns, both eyes move toward the side the face is looking at. The nearer eye is the other one. The app switches the eye only when the eye midpoint is more than 4% of the face width beside the face center. When the face is frontal, the previous eye stays.
- **Display** (wish after the check): The large circle stays on the face, plus a very small X (8 dp) on the eye.
- **Camera region:** The focus is tight on the eye (edge ≈ eye distance, 3–15% of the image). The exposure stays on the whole face (`setAutoRegion(region, exposure)`). Otherwise the metering on the small eye region would distort the exposure.
- **Recipe:** `focus.source = eye`.
- **Calm circle:** The rectangles of the camera jitter even with a still head. At rest, the app leaves deviations below 8% of the face size alone. Above that, the circle follows damped (35% per report) until it sits almost on the face again (hysteresis, no lasting offset). The size changes only from 8% change. The camera region follows the smoothed point.
- **Found on the Pixel: video stabilization.** In the preview, the Pixel switches on video stabilization on its own (`CONTROL_VIDEO_STABILIZATION_MODE` = ON, without the app setting it) and crops the image for it. On the front camera the crop is ≈ 1.6×. Consequences: The faces (coordinates of the whole sensor) lay compressed toward the center. This was barely noticeable in the center, but the circle did not hit the eye. Also, **the viewfinder showed less than the raw photo**. The app now explicitly turns the stabilization off. The optical stabilization in the lens stays. The log measures this: `adb shell setprop log.tag.nlg.viewfinder VERBOSE` (raw faces, circle, eye) and `log.tag.nlg.camera VERBOSE` (crop, zoom, stabilization).
- **Tests:** JVM `AutoFocusPickerTest` (jitter does not move the circle, nearer eye and switching, frontal keeps the eye, small face/without eyes → face center) and `CameraControlsTest` (eye point like face center under rotation, mirroring, zoom). Instrumented `AutoFocusTest.largeFaceWithEyesFocusesOnTheNearerEye` (eye, recipe `eye`).
