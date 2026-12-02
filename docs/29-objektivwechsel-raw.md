# 29 – Lens Switching with Raw

## 1. Finding (7.11.2026, Pixel 11 Pro)

- The zoom levels come from the modules of logical camera 0: wide angle (module 3) at 0.508×, main (2) at 1×, telephoto (4) at 4.29×.
- The app sets `CONTROL_ZOOM_RATIO` correctly. With a raw stream of the logical camera, however, the Pixel stays on the main module.
  - 0.5× silently becomes 1.0× (result `CONTROL_ZOOM_RATIO` = 1.0, active module 2, full crop).
  - Above that it is a crop of the main sensor, even at 4.3×.
- Each module delivers raw itself (`dumpsys media.camera`: raw capability, wide angle raw 4032 × 3024).

## 2. Solution

- **Raw stream per module:** The app binds the raw output of the session with `OutputConfiguration.setPhysicalCameraId` to the module that matches the zoom. This is the largest module with module zoom ≤ zoom. For the main module it stays the logical raw stream as before.
- **Viewfinder:** The viewfinder stream stays logical. With the bound raw stream, the camera switches to the module at `CONTROL_ZOOM_RATIO`.
- **Switching:** If the zoom enters the range of another module, the camera rebuilds the session. The rebuild creates a new raw reader at the size of the module, an empty ring buffer and a new request. This takes a brief moment, like switching the camera.
- **Fallback:** If the camera rejects the session with bound raw, it stays with the logical raw (as before). The app resets the zoom, as before, to what the camera delivers.
- **DNG and measured values per module:**
  - `DngCreator` gets characteristics and capture data of the module (`getPhysicalCameraResults`).
  - Black and white level, color matrices (scene light) and the statistics of the ring buffer also come from the module.
- **Recipe:** `Shot.moduleId` is the bound module. The crop during development stays zoom ÷ module zoom (Capture). The lens correction remembers the GainMap per size and color matrix anyway (`DngShading`).

## 3. Attempts on the Pixel (7.11.2026)

State lay in the git stash "Versuch docs/29" (attempt docs/29) (with diagnostic logs `nlg.zoomdbg`). The stash was deleted on 29.11.2026.

| Setup | Raw / photo | Viewfinder |
|---|---|---|
| Viewfinder logical, raw bound to module 3, logical zoom 0.508 | correct: DNG from module 3, 4032 × 3024, result zoom 0.508, active 3. The photo is truly wide-angle | mostly stays at the image field of the module that appears first (sometimes narrow at 0.5×, sometimes wide at 1×) |
| Viewfinder and raw bound to module 3, main module logical (start logical) | correct | 0.5× wide (correct). Back to 1× (logical) stays wide (wrong) |
| All modules bound, also main (start at module 2) | module 3 active | 0.5× narrow (wrong). Result logical zoom 1.0 despite request 0.508 |
| plus zoom on the module (`setPhysicalCameraKey`, range of modules 1 … 8) | – | 0.5× narrow |
| plus camera completely reopened on switching | – | 0.5× narrow |

- **Caveat:** During the attempts, the tester also zoomed by hand on the phone. The "Viewfinder" column is therefore uncertain and must be repeated with the phone lying still. The log values (active module, raw size, zoom in the result) are not affected.
- The viewfinder frames arrive after every switch, and the engine shows them without errors (no freezing).
- A new reader for the viewfinder stream on switching changes nothing.
- Open: why the viewfinder stream with a bound module shows the image field of another module or of 1×.
- The next step would be a small probe program (like `MaxResProbe`, docs/21). The program binds only a viewfinder stream to module 3 and copies an image of it to the computer, without the engine in between.

## 4. Tests

- **Device (Pixel):** 0.5× delivers a DNG from module 3 at 4032 × 3024, the recipe has `crop` ≈ 1. 4.3× delivers a DNG from module 4. 1× unchanged.
- **Viewfinder:** At 0.5× the camera reports `CONTROL_ZOOM_RATIO` < 1.

## 5. Solution: multi-resolution raw (7.11.2026, implemented)

The project discards the path from §2 and §3 (binding raw to a module, rebuilding the session). It lay in the git stash "Versuch docs/29". The stash was deleted on 29.11.2026.

- **Finding (`MultiResProbe`, `-e probe multires`):**
  - The logical camera 0 offers RAW_SENSOR in multi-resolution form (`SCALER_MULTI_RESOLUTION_STREAM_CONFIGURATION_MAP`): module 2 with 4080 × 3064, modules 3 and 4 with 4032 × 3024 each.
  - With a `MultiResolutionImageReader` the camera switches freely between the modules. The raw comes from the active module.
  - The logical viewfinder stream follows `CONTROL_ZOOM_RATIO` with the correct image field.
- **Cause of the bug:** A single raw stream at the size of the main sensor kept the Pixel on the main module.
- **Implementation:**
  - `RawOutput` takes the multi-resolution reader where possible (API 31), otherwise the single one as before.
  - Every raw image reports its module (`getStreamInfoForImageReader`). `ViewfinderCamera` remembers it per timestamp.
  - DngCreator gets characteristics and capture data of this module.
  - Black and white level of the raw statistics also come from the module.
  - No session rebuild when zooming.
- **Series:** The app takes from the ring buffer only frames from the module of the shutter-release frame.
- **Close-up:** The Pixel chooses the module itself, even at 1×. For near subjects it takes the wide angle and crops, like the Pixel camera.
  - The recipe then crops with zoom ÷ module zoom (≈ 2), even at 1×. Earlier, at 1× "no crop" always applied.
  - Likewise at 4.3× without telephoto (near or dark): crop from the main module.
- **Pixel, 7.11.2026:**

  | Zoom | Raw from module | Size | Crop |
  |---|---|---|---|
  | 0.5× | wide angle | 4032 × 3024 | 1.0 |
  | 1×, near | wide angle | 4032 × 3024 | 1.97 |
  | 4.3× | main | 4080 × 3064 | 4.3 |
  | 1× | main | 4080 × 3064 | – |

  - At every level the viewfinder has the correct image field.
  - The photos show the same image field as the viewfinder.
