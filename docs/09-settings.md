# 09 – Settings

## 1. Structure of the Settings Page

| Group | Content |
|---|---|
| **A. Saving** | output format, compression, resolution, aspect ratio, keep raw, storage location |
| **B. Image & Color** | color space, Ultra HDR, save depth data |
| **C. Camera View** | live preview of the simulation, grid, virtual horizon, quick access, screen brightness in the viewfinder |
| **D. Film & Development** | default film, default output (scan/print), film-roll mode, development quality |
| **E. Operation** | shutter (volume keys, self-timer), shutter sound, haptics |
| **F. Energy** | preview quality in battery saver mode, background development only while charging |
| **G. Privacy** | location, remove metadata when sharing, diagnostic data |
| **H. Info** | authenticity reports, open-source licenses, version |

**Presentation (21.11.2026):** The page shows rows, not every setting individually. Every setting is still stored
under its own key (`SettingsCatalog.entries`). The rows are in `SettingsCatalog.rows`.

- **File quality** (pro only): output format, compression and photo size in one row with a summary,
  e.g. "JPEG · 95 · 12 MP". A dialog contains all three.
- **Grid:** "Diagonalen" (diagonals) is a switch in the "Gitter" (grid) dialog (pro only) instead of a row of its own. When it is on,
  the row shows "3×3 · Diagonalen".
- **"Standort beim Teilen entfernen"** (remove location when sharing) sits directly below "Standort speichern" (save location) (group "Fotos"), no longer under
  "Datenschutz" (privacy).
- The search (pro only) also finds merged rows via the names and explanations of their parts. Simple still shows
  10 rows (docs/34 §6).

**On the grouping:** Color space, Ultra HDR and depth data mainly change the saved file, so they are under "Bild & Farbe" (image & color). The same group also explains their effect on the viewfinder (e.g. HDR display). The camera view contains only what concerns the viewfinder image and operation while shooting.

**Basic rules:**
- Every setting has a sensible default. The app works without a visit to the settings page.
- The app does not hide options that the device cannot do. It shows them disabled, with a one-sentence reason (e.g. "Your display cannot show HDR").
- Every option has a line of explanation and, if needed, a "Mehr" (more) with pros and cons (file size, compatibility, battery).
- Settings are not film values. They never change the "Original" status of a film preset (01, §2). The exception is quick access, see §4.4.

## 2. Implementation (Framework)

- **Storage:** Jetpack Proto DataStore with a versioned schema (type-safe, migrations for new versions). Settings only, no photos.
- **UI:** Jetpack Compose, Material 3, a list with group headings and search. Every setting is an entry from a catalog with key, type, default, dependencies and device requirement. The app generates the page from this catalog. In this way text, default and logic stay in one place.
- **Device capabilities:** The app determines them once at first start and stores them, e.g. `Display.isWideColorGamut()`, HDR capability, raw resolutions, depth sources, free encoders.
- **Propagation:** A `SettingsRepository` provides a `StateFlow`. Camera control (04), preview graph (07), export and metadata writer react to it.
- **Recorded in the recipe:** Every photo stores the settings in effect at the time of capture (format, color space, aspect ratio …). A new development of the same photo can adopt or change them.
- **Format of the JSON files** (recipes, own and shared presets, since plan 4a, 30.11.2026):
  - All three formats have major version 3 (`nlg.recipe/3`, `nlg.userpreset/3`, `nlg.preset-share/3`).
  - **No reading backwards:** The app writes only format 3. The app reads files before format 3 (also without format information) once via a frozen migration table (`RecipeV1`). Then it writes them as format 3.
  - `settings` is a flat map name → value (number, bool, text or list). The names are `<module>.<control>` (e.g. `vignette.ev`, `scene_optics.bloom`). The file contains live controls completely. It contains baked values and module values only if they changed.
  - In addition there are `modules` (module IDs of the chosen blocks in recipe order), `variants` (module → variant) and `groups` (group → film, as before).
  - Own effect recipes (`filesDir/effects`, `nlg.effects/1`) have the same body but only the values that the recipe sets (docs/51 §2.2). The shared form is `nlg.effects-share/1`, without ID and creation time.
  - The core fields of the look have the names `core.filters` (list of filter IDs), `core.film_aging` (text or null) and `core.cross_process` (bool).
  - **Unknown names** in `settings` and unknown entries in `modules` and `variants` stay in the recipe and in own and shared presets. The app writes them back unchanged. Only the recipe keeps unknown top-level fields (`Recipe.extra`). `UserPreset` and `PresetShare` discard them. The remembered look (`LookMemory`) keeps nothing unknown. **Missing names** count as default.
  - The app does not clamp values again when it reads them (only `core.strength` to 0 … 2). Exception: When it imports a shared preset, it clamps the values to their range (R48).
  - With a higher major version the app develops with the known values anyway, with a note in the log.
  - The rules "values at the end of arrays" and "`settings` contains only number lists" no longer exist. The order of the controls does not matter for files.
  - Every change to the format gets a test that reads an older and an imagined newer file (`RecipeCompatTest`, `PresetShareTest`, `LookFileTest`, `RecipeV1Test`). The old files are under `core/media/src/test/resources/look_v1/`.

## 3. A. Saving

### 3.1 Output Format

| Format | Default | Bit depth | HDR | Chroma subsampling (lossy) | Compatibility |
|---|---|---|---|---|---|
| **JPEG** | ✓ | 8 bit | yes, as Ultra HDR (gain map) | 4:4:4 or 4:2:0 selectable | everywhere |
| **JPEG XL** | | 8–16 bit | yes, native | no subsampling needed | gallery apps and browsers inconsistent, check before launch |
| **WebP** | | 8 bit | no | always 4:2:0 when lossy | broad (web, Android) |

In addition, independent of the format: **keep raw (DNG)** with the levels *always*, *favorites only* or *never*. Without a DNG no later development with a different film is possible. The app points this out. The app always saves the recipe (XMP in the image and as a small companion file).

**Implementation:**
- **JPEG:** libjpeg-turbo via the NDK instead of `Bitmap.compress()`. Only this way can 4:4:4, ICC profile, quality and the metadata blocks be controlled.
- **JPEG XL:** libjxl (BSD license) via the NDK, because Android has no encoder of its own. The encoder encodes color space and bit depth natively and writes EXIF and XMP as boxes.
- **WebP:** The engine delivers RGBA 8 bit (upright, cropped, in the target color space), `Bitmap.compress(WEBP_LOSSY)` encodes with the quality of the compression level. The WebP limit of 16383 px per side is above all photo sizes (at most 4080 px).
- **JPEG XL:** Submodule `engine/third_party/libjxl` (v0.11.1, encoder only), effort 5, container. Color space as color encoding (sRGB or P3 primaries with sRGB curve), without ICC.
- **Metadata:** JPEG has own APP1 segments. `ImageContainers` in the app sets the metadata for WebP (VP8X with ICCP, EXIF, XMP) and JPEG XL (boxes `Exif`, `xml `). XMP contains the recipe. When you share without location, the app replaces only the EXIF part.
- All encoders run in the background after development. Until then the preview in the gallery shows the quick development.

### 3.2 Compression

Film grain is fine noise, and noise compresses poorly. Compression is therefore more important here than in ordinary camera apps: Too strong compression smears exactly the grain the app stands for.

| Level | JPEG | JPEG XL | WebP |
|---|---|---|---|
| **Grain-faithful** (default) | quality 95, 4:4:4 | distance 1.0 (visually lossless), effort 7 | lossless |
| **Balanced** | quality 90, 4:4:4 | distance 1.5 | quality 90 |
| **Small** | quality 82, 4:2:0 | distance 2.5 | quality 80 |
| **Lossless** | – | lossless | lossless |

- Next to each level is the estimated file size for a 12 MP image. The app measures the estimate once per device on test images with grain.
- **Note for lossy WebP:** The chroma subsampling (4:2:0) halves the color resolution and smooths colored grain. For color films with visible grain the app recommends JPEG 4:4:4 or JPEG XL.
- **Energy:** The JPEG XL effort stays at 7 or below. Higher levels cost a lot of time and battery on the phone for hardly smaller files.

### 3.3 Photo Resolution

| Option | Effect |
|---|---|
| **Standard (12 MP)** | binned sensor mode, best noise behavior, fast |
| **Full resolution** (e.g. 50 MP) | only on devices with `SENSOR_PIXEL_MODE` *Maximum Resolution* (Android 12+). Clearly longer development, more memory and battery |
| **Reduce output** | 8 MP, 4 MP, 2 MP (sharing/web) |

**Implementation:**
- The capture always uses the best sensible sensor mode, the output size is separate from it. Downscaling happens in linear light (Lanczos) after development.
- The app generates the grain independently of the resolution (02, §2.6). A downscaled image therefore shows the same grain as it would look on real film at this viewing size, not upscaled noise.
- At full resolution the setting shows the expected development time for the device (from the budgets in 04, §8).

### 3.4 Aspect Ratio

| Option | Corresponds to | Note |
|---|---|---|
| **3:2** (default) | 35 mm 24×36 | crop from the 4:3 sensor |
| **4:3** | full sensor area | |
| **1:1** | medium format 6×6 | |
| **5:4** | large format 4×5 | |
| **7:6** | medium format 6×7 | |
| **16:9** | | |
| **Panorama 65:24** | panorama on 35 mm film | |

**Implementation:**
- The aspect ratio belongs to the virtual film format (04, §4). It therefore also determines grain scale and depth-of-field equivalence. At 6×6 the grain is finer relative to the image than at 35 mm.
- **Non-destructive:** The DNG always contains the full sensor area. The crop is in the recipe and can be changed on a new development.
- The viewfinder shows the format as an opaque black mask (05.11.2026: semi-transparent it looked like a dark bar). Grid and horizon follow the format, not the sensor.
- Optionally under "Rahmen" (frames): image border of the format (negative border, slide mount) in our own design (06).

### 3.5 Save Location

- **Default: off.** When you switch it on, the app explains what it stores. Only then it asks for the Android permission.
- Levels: *precise* (`ACCESS_FINE_LOCATION`) or *approximate* (`ACCESS_COARSE_LOCATION`, approx. 1–3 km).
- **Implementation:** Fused Location Provider. Without Google services it uses `LocationManager`. When the camera opens, a low-priority location request starts. When you release the shutter, the app uses the last value if it is at most 2 minutes old. Releasing never waits for GPS. The app writes the EXIF GPS fields into image and DNG.
- **Related privacy option:** "Standort beim Teilen entfernen" (remove location when sharing), on by default. It sits on the page directly below "Standort speichern" (save location).

### 3.6 Storage Location

`DCIM/NLG` via the MediaStore. File name pattern selectable (date, film abbreviation, counter), e.g. `2026-10-24_warm400_0042.jpg`.

### 3.7 Look in the Metadata

Every JPEG carries the look used (`core/media/Xmp.kt`):

- **EXIF ImageDescription:** a readable short version that almost every gallery displays. It contains:
  - own preset, film, output
  - cross, filter, aging, blocks
  - scene light
  - push, exposure, contrast, grain, shadows, as far as they differ from the default

  EXIF allows only ASCII, so the app transliterates umlauts there.
- **XMP:**
  - `dc:description` with the same short version in UTF-8
  - `xmp:CreatorTool` = NLG
  - in the namespace `nlg:` (`https://nlg.app/ns/1.0/`) every value individually. The values are: film, output, preset (short name and display name), filter, aging, cross, scene light, blocks, every control as `Setting.<module>.<control>` (e.g. `nlg:Setting.core.ev`), HDR and zoom
  - `nlg:Recipe` with the complete recipe as JSON. With it you can rebuild the look exactly.
- **Privacy:** The embedded recipe contains neither location nor storage locations on the device. Only the GPS block of EXIF carries the location, and "Standort beim Teilen entfernen" removes that block (§3.5).
- **Limit:** If the packet does not fit into a JPEG segment (64 KB), only the recipe is missing. The individual values remain.
- **Without look data:** The TIFF export does not carry them.
- **Depth map (debug build only):** if a depth sidecar exists for the capture, the JPEG (not JPEG XL or WebP) also carries the depth map as GDepth XMP (`core/media/GDepth.kt`): fields in the main packet, the 16-bit PNG in extended XMP segments. A later depth estimate rewrites the published JPEG. The release build never writes it. Details: docs/37, patents: docs/39.
- **Tests:** `XmpTest` (short version, fields, recipe without location, insertion into the JPEG) and `CaptureEndToEndTest` (EXIF description and XMP in the real photo).

## 4. C. Camera View

### 4.1 Live Preview of the Film Simulation

| Option | Effect |
|---|---|
| **On** (default) | viewfinder shows film and lens live (07) |
| **Quality:** energy saving / balanced (default) / maximum | corresponds to the preview levels L0–L3 from 07, §9 |
| **Live bokeh** on/off | bokeh only in the instant view after capture. Saves the most energy |
| **Grain in the viewfinder** on/off | purely visual, the photo gets the grain anyway |
| **HQ preview in the viewfinder** on / off (default) | Simple and Pro (addendum 22.11.2026). Off: no color fringes (lateral chromatic aberration, color fringing), halation, adjacency effects, bloom and light sources in the viewfinder |
| **Off** | neutral viewfinder image without film. The simulation appears only after capture |

**Implementation:**
- Switches the preview graph (07, §4). "Off" shows the linear scene image with a neutral display curve.
- **HQ preview in the viewfinder** (`hqPreview`, addendum 22.11.2026), details in 07, §9:
  - Off only makes the viewfinder compute more simply. The photo gets all effects anyway.
  - What remains are film tables, grain, bokeh (own switch) and the Mackie lines of the Sabattier look.
  - Off takes precedence over "live preview" and the quality control. The surface still follows the level.
  - It takes effect from the next viewfinder image, without restart. Default off. Older settings files without the key: off.
  - With off, the quality control skips level L1. This level only switches off adjacency effects, and these are then missing.
- In battery saver mode (`PowerManager.isPowerSaveMode()`) the app automatically steps down to "energy saving" if the user sets group F that way.

### 4.2 Grid

| Option | Display |
|---|---|
| Off (default) | – |
| **3×3** | rule-of-thirds lines |
| **4×4** | quarter lines |
| **Golden ratio** | lines at 0.382 and 0.618 |
| **Fibonacci spiral** | golden spiral with the associated rectangles. A double tap on the grid rotates it in four directions. A long press mirrors it |
| additionally: **Diagonals** | on/off, combinable. Switch in the "Gitter" (grid) dialog (pro only) |

**Implementation:**
- The app draws the grid as a Compose `Canvas` over the viewfinder, not in the GPU image graph. This costs no image processing and never appears in the photo.
- The reference frame is the chosen aspect ratio (§3.4), not the sensor.
- **Fibonacci spiral:** The app repeatedly divides the format rectangle into a square and a remainder rectangle (ratio φ ≈ 1.618). For formats ≠ φ the app fits the spiral into the format and stretches it slightly. A quarter circle goes into each square. 8–10 divisions are enough.
- **Legibility:** 1 dp, white at 40 % opacity and a fine dark shadow so that lines stay visible on light and dark subjects. In portrait orientation the grid rotates along.

### 4.3 Virtual Horizon

| Option | Effect |
|---|---|
| Off / **On** / Only when tilted | line in the image center |
| Show tilt (forward/back) | for architecture and shots from above |
| Haptic signal when level | short tick when snapping in |
| Calibrate | set the zero point on a flat surface |

**Implementation:**
- Sensor `TYPE_GRAVITY` (gravity in the device frame, otherwise `TYPE_ACCELEROMETER`). From it the roll angle in portrait orientation. Changed on 05.11.2026: Before, the horizon ran via `TYPE_GAME_ROTATION_VECTOR`, whose reference stayed skewed after a start while lying flat. If the phone lies flat (below ≈ 11° tilt, upright again from ≈ 17°), the app hides the horizon and the recipe gets no roll angle (`HorizonFilter`).
- Smoothing with a low-pass filter (time constant ~100 ms). Hysteresis when snapping in: green and haptics (`HapticFeedbackConstants.CONFIRM`) within ±0.5°. The snap releases only from ±1°.
- The sensor runs with `SENSOR_DELAY_UI` only while the viewfinder is visible (energy).
- The app stores the roll angle at capture in the recipe, so that a later development can straighten automatically on request.

### 4.4 Quick Access

A bar in the viewfinder with up to five freely assignable controls. Default assignment:

| Control | Physical meaning in NLG | Acts on |
|---|---|---|
| **Brightness** | exposure compensation of the virtual camera in EV, i.e. a **real over- or underexposure of the film** with film-typical behavior | virtual camera (04, §4) |
| **Shadows** | detail in the shadows as with a lab scanner or print: raises or lowers the lower part of the output curve | output preset (scan/print) |
| **Color temperature** | optionally *lab filtration* (default) or *conversion filter in front of the lens*, given in Kelvin or mired | output preset or spectral modifier |

Further selectable controls: highlights, tint (green/magenta), grain, push/pull, virtual aperture, focus.

**Why this way:** NLG has no "brightness control" in the digital sense. Every quick control is a physical value from the process. This keeps the effect authentic. +2 EV on Warm 400 looks different from +2 EV on Blaugrün 100.

**Color temperature, the two modes:**
- *Lab filtration:* shifts the CC filtration of the scan or print, without exposure loss. This is how a lab would compensate a color cast.
- *Conversion filter in front of the lens:* spectral filter (01, §4), e.g. "conversion cool, −131 mired" for daylight film under incandescent light. It costs light. The virtual exposure lengthens accordingly, as in analog. For slide film this is the only authentic way.

**Implementation:**
- Every control is a change to a plugin value or to the virtual camera. It therefore uses the same mechanism as the development space (01, §2).
- Live effect in the viewfinder: Exposure and shadows are visible immediately (uniform values, 07 §6). Color temperature as filtration is also visible immediately. For a lens filter the app rebakes the exposure LUT (≤ 30 ms).
- **Status:** Exposure and output values (scan/print) do not change the "Original" status of the film. This corresponds to lab work on a real negative. A lens filter does not change it either, because it is part of the capture.
- You can adjust assignment and order of the bar by dragging. A double tap on a control resets it.

### 4.5 Viewfinder Brightness

Option "Sucher-Helligkeit erhöhen" (raise viewfinder brightness) for sunlight. It sets the window brightness (`WindowManager.LayoutParams.screenBrightness`) only while the camera is open. The battery note sits next to it.

## 5. B. Image & Color

### 5.1 Color Space

| Option | Meaning |
|---|---|
| **Display P3** | larger color space with D65 white point and sRGB tone curve. This is the space that manufacturers often call "DCI-P3" |
| **sRGB** (default) | maximum compatibility, e.g. for the web |

**On the naming:** True DCI-P3 is a cinema standard with a greenish white point (~6300 K) and gamma 2.6. It is unsuitable for photos and is not supported by Android as an image color space. The option is therefore called "Display P3 (DCI-P3 gamut)".

**Implementation:**
- **File:** Internally the pipeline computes in a wide space (`output.linear`, BT.2020 linear). The gamut mapping (02, §2.8) targets the chosen space. Then the encoder encodes with an embedded ICC profile (JPEG, WebP) or native color encoding (JPEG XL).
- **Viewfinder:** With P3 the app switches the window to wide color mode (`window.colorMode = COLOR_MODE_WIDE_COLOR`). The Vulkan swapchain outputs in `DISPLAY_P3_NONLINEAR` (07, §2).
- **Why this matters for film:** Some films (e.g. Blaugrün 100) produce saturated greens and cyans outside sRGB. In sRGB the app maps them with hue preserved. In P3 the app retains them.
- When sharing to the web the app can optionally create an sRGB copy automatically.

### 5.2 Ultra HDR

| Option | Effect |
|---|---|
| **Off** (default for negative films) | normal SDR image, like a print |
| **Slide films only** (default) | the app saves slides "like on the light table" with bright highlights |
| **All films** | negative scans also get extended highlights (limited to the film's range) |
| **HDR in the viewfinder** | viewfinder in HDR, only on HDR displays, off by default |

**Why this default:** A print is physically SDR. Paper does not glow. A slide on the light table, on the other hand, has a very large density range. HDR is therefore authentic only where the analog model had it as well.

**Implementation:**
- Only in connection with JPEG (Ultra HDR, Android 14+). With JPEG XL, the app will store HDR natively later (PQ). With WebP it is not possible. The option is then grayed out, with a reason.
- The development produces two versions. One is the SDR base image (normal path). The other is an HDR version (slide projection with higher peak white or scan without highlight compression). The gain map is `log2(HDR / SDR)` per pixel. The maximum gain is approx. 4× (2 stops).
- Encoding via the Android `Gainmap` API (API 34) or libultrahdr. On SDR devices the file stays a normal JPEG.
- **HDR in the viewfinder:** `COLOR_MODE_HDR` and `Display.getHdrSdrRatio()` (API 34). Off by default, because HDR display raises the display brightness and costs clearly more energy (see performance review, 08).

### 5.3 Save Depth Data

| Option | Effect |
|---|---|
| **Only with bokeh lenses** (default) | the app saves depth when the photo used it |
| Always | also without bokeh, for later editing |
| Never | saves memory. Subsequent focus and bokeh changes are then no longer possible |
| Format: **NLG package** (default) or additionally **Dynamic Depth** in the JPEG | Dynamic Depth makes the depth readable for other apps too |

**Implementation:**
- The app saves the result of the depth fusion (03, §3). It consists of inverse depth in 16 bit, confidence in 8 bit and, if applicable, the person matte in 8 bit. The files are lossless PNG next to DNG and recipe.
- With the depth a later development can change focus point, aperture and lens without re-estimating the depth. This makes results reproducible.
- The app writes Dynamic Depth (open Android format: JPEG with XMP container) additionally only on request.
- The app shows the memory demand (approx. +5–15 MB at 12 MP) next to the option.

## 6. Further Groups (Brief)

- **D. Film & Development:**
  - default film and default output (Neutral-Scan, Labor-Scan, Abzug)
  - film-roll mode (off / 24 / 36 shots)
  - Development quality: *full* (default) or *fast*. "Fast" uses the preview level `interactive` for immediate results and develops fully afterwards while charging.
- **E. Operation:**
  - volume keys as shutter or exposure compensation
  - self-timer 2/10 s
  - Shutter sound: shutter noise selectable. In countries with a mandatory shutter sound, e.g. Japan and South Korea, you cannot turn it off.
  - haptics on/off
- **F. Energy:**
  - preview in battery saver mode automatically to "energy saving"
  - limit the viewfinder frame rate (30/24 fps)
  - full development of large images only while charging
  - The values come from the performance review (08).
- **G. Privacy:**
  - location (see §3.5)
  - remove metadata when sharing (location on, camera data optional)
  - diagnostic data: opt-in, off by default
- **H. Info:** authenticity report per film, open-source licenses (libjpeg-turbo, libjxl, libwebp, libultrahdr …), version.

## 7. Tests

- **Encoder round trip:** The test writes every format, reads it again and compares: ICC profile, bit depth, EXIF/XMP, gain map. In CI external tools check the files (e.g. exiftool, the validators of libjxl and libultrahdr).
- **Grain fidelity:** The test saves test images with grain at every compression level. It measures the noise power spectrum against the uncompressed image, so that "grain-faithful" earns its name.
- **Grid and horizon:** Screenshot tests per aspect ratio and orientation. Angular accuracy test of the horizon against a reference position.
- **Device matrix:** Disabled options appear with the correct reason (no HDR display, no wide-gamut display, no full resolution).

## 8. Placement in the Roadmap

| Phase | Scope |
|---|---|
| 1 | framework (DataStore, catalog, page), JPEG with 4:4:4 and ICC, compression levels, resolution, aspect ratio, location, grid, horizon, quick access (exposure, shadows, color temperature as filtration), sRGB/Display P3, preview on/off/quality |
| 2 | JPEG XL, WebP, Ultra HDR (slide), depth data (NLG package), color temperature as lens filter, free assignment of quick access |
| 3 | HDR in the viewfinder, Dynamic Depth, HDR in JPEG XL, frames and format borders |
