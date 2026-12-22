# 30 – Metering Modes in the Viewfinder

> **Removed on 24.11.2026.** Reason (user): The brightness calculation in the viewfinder starts anew. The removal covers the selection chip (Pro) and all metering modes (image center, average, face, protect highlights, moving objects, animal). It also covers the animal detection including the model EfficientDet-Lite0, `AnimalDetector`, `AnimalTracker`, `MotionMeter`, the LiteRT dependency in `feature:viewfinder` and the test `AnimalProbe`. The viewfinder shows the image of the camera auto mode (docs/22 §6). The rest of this page is only history for the fresh start.

## 1. Idea

A chip at the top of the viewfinder ("Messung" (metering), next to HDR) chooses how the viewfinder determines the brightness. **The default is "Mittenbetont" (center-weighted)** (user, 10.11.2026). Before that the default was image center, and before that briefly average. With the default, the chip shows "Messung". With any other mode, the chip shows the name of the mode, with a bright background.

| Metering mode | What counts | Target |
|---|---|---|
| "Mittenbetont" (center-weighted) (`STANDARD`, default) | center-weighted geometric mean (docs/22 §3). A face controls the camera auto mode (docs/22 §6) | `AUTO_TARGET` |
| "Bildmitte" (image center) | circle in the center, radius 0.12 of the short side, arithmetic mean | `AUTO_TARGET` |
| "Durchschnitt" (average) | whole image equally weighted | `AUTO_TARGET` |
| "Gesicht" (face) | mean in the largest face (or in the face of the focus circle), without limit against the scene | `AUTO_TARGET` · 1.25 |
| "Lichter schützen" (protect highlights) | like image center, but at most so bright that the 98% quantile stays at 0.9 (linear) | – |
| "Bewegte Objekte" (moving objects) | rectangle around the cells that have just moved | `AUTO_TARGET` |
| "Tier" (animal) | mean in the detected animal (§4) | `AUTO_TARGET` |

- `AUTO_TARGET` = 0.18 (docs/22 §6), without surcharge, also not for center-weighted as the default. The user dropped the earlier surcharge of +1 EV on 7.11.2026. It stays abolished.
- In all modes, the engine limits specular highlights to the 99.5% quantile of the grid so that a lamp does not distort the mean.
- If a mode finds nothing (no face, no animal, nothing moves), image center applies. A face or animal still applies for 0.7 s after the last find (`REGION_HOLD_MS`).
- A tapped point and the lock take precedence in every mode (follow camera or hold).
- The choice applies only until the user leaves the viewfinder or the app, like the quick access (docs/22 §5). Afterwards center-weighted applies again (`DEFAULT_METER`).

## 2. Implementation

- **Engine:** `viewfinder/metering.{h,cpp}` calculates on the brightness grid of the exposure meter (64 × 48, camera image before the own exposure). The result is the gain `log2(target / measured value)`. In the "scene" mode, the viewfinder uses it as the target of its gain. Hysteresis and time constant stay as in docs/22 §6.
- **Photo:** no own metering mode. `viewMeter` stays the center-weighted measured value of the image on screen, and the development brings the raw to it (docs/22 §4). In this way the photo gets the same brightness as the viewfinder in every metering mode.
- **Camera:** The camera auto mode meters on the face only with center-weighted (`ViewfinderCamera.autoRegionExposure`). In the other modes the face controls only the focus, and the camera reports "scene" so that the viewfinder measures by itself.
- **Face:** Face detection also runs when the autofocus is on "Nur Mitte" (center only).

## 3. Moving objects

- Per frame, the engine calculates the scene brightness of every cell, log2(grid ÷ exposure). A cell counts as moved if it changes by more than 0.4 EV above the median of all cells. The median catches flicker and clouds.
- A moved cell sets its weight and that of its neighbors to 1. Afterwards it decays per frame by 0.92, until it is below 0.3 after about ½ s.
- The measurement covers the rectangle around the cells that have just moved. This includes the interior of a uniform object, but not its whole trail.
- **No object:** If more than 50% of the cells move, the camera is panning. If fewer than 0.5% move, everything stands still. In both cases image center applies.

## 4. Animal detection

- **Model:** EfficientDet-Lite0 (COCO) with built-in post-processing, `lite-model_efficientdet_lite0_detection_metadata_1.tflite` from download.tensorflow.org. It is a TensorFlow Lite example model from Google under Apache-2.0, 4.6 MB in size, SHA-256 `2e04c53b…4e0b`. The file is in `feature/viewfinder/src/main/assets/models/efficientdet_lite0.tflite`.
- **Classes:** COCO indices 15 … 24: bird, cat, dog, horse, sheep, cow, elephant, bear, zebra, giraffe. From a confidence of 0.4, the animal with the highest confidence counts.
- **Runtime:** LiteRT 1.4.2 at the time, LiteRT 2.5.0 since 22.12.2026 (`org.tensorflow.lite.Interpreter`, 2 threads) on its own thread `nlg-detect`. The library has 16 KB page alignment. The APK grows by about 4.5 MB (arm64) plus 4.6 MB model.
- **Image:** In the "Tier" metering mode the engine draws an RGB image of the camera buffer about 6× per second (long side 320). Then it reads the image back (`FrameMeter`, pass with `viewfinder.frag`). Kotlin rotates it upright and places it with a black border into 320 × 320. Then Kotlin converts the box back to the orientation of the sensor.

## 5. Tests

- **Engine** (`tests/test_metering.cpp`):
  - Image center and average, specular highlight limited.
  - Face and animal with region, without region no own value (the viewfinder then takes image center).
  - Protect highlights.
  - Moving objects: still, exposure change, moving object, pan.
- **Device (Pixel, 7.11.2026):** All seven modes switch, and the brightness of the viewfinder follows the mode. When the camera looked at the floor, image center and protect highlights were darker. Face without a face was like standard. The detection thread runs. The animal detection in the viewfinder is still unchecked, because no animal was in front of the camera.
- **Animal detection on the Pixel (7.11.2026, `AnimalProbe`):** Animal image in front of the camera. Detected as cat (class 16, confidence 0.48). One detection takes 78 ms.
