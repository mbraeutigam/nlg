# 14 – Simple View of the Viewfinder

A second view next to the existing viewfinder ("full view"). It shows only what you need to take photos with a finished look: viewfinder image, shutter, zoom, focus, brightness, shadows and the choice of the preset. Everything else stays in the full view, in the development space and in the settings.

## 1. Goal and Scope

- **For whom:** Anyone who picks a film and shoots without setting output, scene light, filters or creative blocks. The first start of the app also uses this view.
- **What stays the same:** It is the same viewfinder (the same `ViewfinderController`, the same film preview, the same capture with recipe). The simple view is just a different surface on top. A setting in one view also applies in the other view.
- **What it cannot do:** Output, scene light (always "Automatisch" (automatic), or the value of the preset), process, attachment filters, aging, creative blocks, grain, push, contrast, color temperature. If an own preset has such values, they still apply. The view does not show them.

## 2. Layout (Portrait)

The model is the usual layout of a phone camera (user's template, 2026-11-02). It has these parts:

- a black frame
- the viewfinder image in the aspect ratio at the top
- controls as narrow vertical bars at the image edge
- zoom levels as a pill at the bottom of the image
- below that, the shutter row, a bar for the choice and a footer with round buttons

```
┌──────────────────────────────────┐
│ [4:3]  [AF/AE]    [+ Anpassungen]│  header (black): format, lock indicator, notice
├──────────────────────────────────┤
│        ╭─────────────────╮       │
│        │ Fokus gesperrt  │  ┌──┐ │  notice (toast) at the top of the image
│        ╰─────────────────╯  │☀ │ │  brightness: vertical bar
│   ┆           ┆             │ 1│ │  on the right, scale −2 … +2,
│   ┆           ┆             │ ●│ │  tick = current value
│ ──┼───────────┼──────────── │-1│ │
│   ┆  Viewfinder image┆      └──┘ │
│   ┆ (film preview)          ┌──┐ │
│   ┆        ◯  ┆             │◐ │ │  shadows: second bar
│ ──┼──── focus ring ──────── │ ●│ │  below it
│   ┆           ┆             │-1│ │
│   ┆           ┆             └──┘ │
│      ╭─────────────────────╮     │
│      │ ,5  (1×)  2   5  10 │     │  zoom pill at the bottom of the image
│      ╰─────────────────────╯     │
├──────────────────────────────────┤
│    [▣]        ( ◯ )        [⟲]   │  last photo · shutter · switch camera
│                                  │
│  Mein Look  Warm 400 (Grün 200)│  preset bar, swipeable, selection as pill
│     Kino Nacht 400  S/W neutral 400 …   │
│                                  │
│   (⚙)                     (☰)    │  footer: settings · full view
└──────────────────────────────────┘
```

- **Frame:** The background is black. Controls are white or semi-transparent dark over the image. Selected elements are a light pill with dark text (like "1×" and the chosen film). The viewfinder image sits at the top under the header in the aspect ratio of the format. The free space below belongs to the controls.
- **Header:** On the left is the format as a small box (aspect ratio, tapping cycles through the available formats). Only when active, the indicator "AF/AE gesperrt" (AF/AE locked) also shows there. On the right is the notice "+ Anpassungen" (+ adjustments) (§3). It shows only when the look has values that this view does not show.
- **Viewfinder image:** as before (film preview, format mask, grid and horizon per the settings in 09 §4). Notices appear as a dark box at the top center of the image. They disappear after ≈ 1.5 s ("Fokus gesperrt" (focus locked), "Warm 400", "2,6× · 7 MP").
- **Brightness and shadows:** These are two narrow, rounded, semi-transparent bars on the right image edge, one above the other. At the top of each bar is the symbol (sun or half circle). Below it is a vertical scale with ticks and numbers. The current value is a light bar. Dragging up or down on the bar changes the value, and the value appears as a notice. Double-tapping resets to 0. Space stays free on the left edge (possibly for further controls later, not part of this plan).
  - **Brightness:** exposure compensation of the virtual camera in EV, scale −2 … +2 (the value range −3 … +3 remains, the scale shows the usual part). This is a real over- or underexposure of the film (09 §4.4).
  - **Shadows:** black point of the output, range −3 … +3, the scale shows −1 … +1 (09 §4.4).
- **Zoom:** The pill is at the bottom of the image, centered. The levels are numbers (",5", "1×", "2", "5", "10"), only those the camera has. The active level is a light circle with "×". Two fingers zoom continuously in between, and the active number then shows the value ("2,6×").
  - **Swiping (20.11.2026):** You can swipe the pill horizontally like the brightness control. Swiping left zooms in, and the scale runs with the finger. While you swipe, the levels give way to a logarithmic scale (`ZoomScale`: ticks every 0.1 up to 2×, above that every 0.5, long ticks at the levels of the camera). The scale has a fixed marker in the middle and the value above it. The whole pill width corresponds to two doublings. Near a level (±3 %) the value snaps. There is a light tick per tick mark, and a more distinct one at levels and ends. 1.2 s after release, the levels come back. Tapping a level sets it as before. Tests: `ZoomScaleTest` (5 tests).
- **Focus:** Tapping sets the focus (and the exposure metering of the camera) to the spot. A thin white ring shows the point and the state (searching: pulses. Sharp: briefly solid. Not sharp: red). A long press locks focus and exposure (notice "Fokus gesperrt", indicator in the header). Tapping again releases the lock. Without tapping, the continuous autofocus works as today.
- **Shutter row:** In the middle is the large white shutter button with ring. It is locked during capture, and the ring shows the development progress. The state ("Entwickeln …" (developing), "Gespeichert" (saved)) shows as a notice. On the left is a rounded thumbnail of the last photo (it opens the gallery). On the right is "switch camera" (front/back). The button appears only with step 4 (§6), and until then the space stays empty.
- **Preset bar:** The bar is under the shutter and you can swipe it horizontally. Names are text. The selected entry sits as a light pill in the middle (like the mode bar of a camera app). Swiping or tapping selects. The order is: first the own presets, then all films with their default output. Switching uses the existing cross-fade (≈ 150 ms), and the name appears briefly as a notice. There is no "no film" here: The simple view always has a film.
  - **Since 03.11.2026 a carousel (docs/17):** The pill stays fixed in the middle and the bar snaps. While you swipe, the viewfinder image already follows the entry in the middle. The app prebakes the neighbors.
- **Footer:** two round, dark buttons. On the left are the settings. On the right is a "controls" icon for switching to the full view. The middle stays free (no photo/video toggle, the app takes only photos).

### 2.1 The Format Fills the Viewfinder

The viewfinder shows only the crop of the chosen format, and it is as large as possible:

- **Size:** always full width, as long as the space above the control bar suffices. If the format does not fit between status bar and control bar, it extends upward under the status bar. Clock and header then lie on the image (`simpleFit` in `ViewfinderScreen.kt`).
- **Camera image:** It is larger than the surface for this. The mask covers what lies outside the format, or it lies outside the screen.
- **Controls:** Brightness, shadows and zoom sit at the visible format.
- **Touch:** Focus and gestures continue to compute in the whole camera image.
- **Factory:** It keeps the smaller surface with the whole camera image.

Before, the viewfinder always showed the whole sensor image at full width. At 3:2 in portrait, this left black borders on the left and right.

## 3. Switching Between the Views

- In the simple view, the "controls" button is on the right in the footer. In the full view, a button at the same place goes back ("Einfach" (simple)). The app remembers the last view that you used.
- Setting "Kameraansicht → Ansicht beim Start: Einfach / Voll / Zuletzt benutzt" (camera view → view at start: simple / full / last used) (09 §4, new row 4.6). The default is **Simple** at the first start, and afterwards "last used".
- When you switch, the camera and the film preview keep running (the camera does not reopen, no new baking).
- Assume that you switch from "Full" to "Simple" while a look with values that the simple view does not show is active (e.g. creative blocks). Then a small notice "+ Anpassungen" appears on the right in the header. Tapping it leads to the full view.

## 4. Implementation

### 4.1 Camera (`core/camera`, new)
- **Zoom:** `CONTROL_ZOOM_RATIO` (from Android 11) within `CONTROL_ZOOM_RATIO_RANGE`, identical on viewfinder and raw request. The optical levels come from the physical cameras of the logical camera (focal lengths → ratio to the main camera). Without data there are only 1× and 2×. The viewfinder stays one logical camera. The system switches the module.
- **Raw with zoom:** The raw image comes from the currently active module at full size. The crop to the zoom happens in development via the recipe (new field `zoom` with ratio and crop from `SCALER_CROP_REGION` or the capture result). A digital zoom beyond the optical level is thus a crop. The resolution drops visibly, and the display shows it ("2,6× · 7 MP").
- **Focus:** `CONTROL_AF_REGIONS` and `CONTROL_AE_REGIONS` come from the tapped point (viewfinder coordinates → sensor coordinates via the existing image geometry). Also `CONTROL_AF_TRIGGER_START`, and the state from `CONTROL_AF_STATE`. After 5 s without lock, the camera goes back to continuous AF. For a lock, use `CONTROL_AE_LOCK` and AF in mode AUTO without a new trigger.
- For cameras without autofocus (`LENS_INFO_MINIMUM_FOCUS_DISTANCE = 0`), tapping sets only the exposure metering.

### 4.2 UI (`feature/viewfinder`)
- New `SimpleViewfinderScreen` next to `ViewfinderScreen`, both with the same `ViewfinderController` (its lifetime is bound to the activity, so switching restarts nothing).
- Both views share the existing building blocks: viewfinder surface with overlay (format mask, grid, horizon), `LabeledSlider`, capture state. New: `ZoomPill`, `FocusRing`, `PresetStrip` (mode bar with pill), `ShutterButton` (with progress ring), `VerticalScaleSlider` (bar with symbol and scale for brightness and shadows), `HintToast`, `RoundIconButton`.
- Gestures on the viewfinder surface: tap (focus), long press (lock), two fingers (zoom), double-tap on controls (reset).
- Preset choice calls the same functions as today (`selectFilm`, `selectUserPreset`). Brightness and shadows call the same `setFilmSettings`.

### 4.3 Settings (`core/settings`)
- New value `startView` (`SIMPLE`, `FULL`, `LAST`) and `lastView`, in `SettingsCatalog` under "Kameraansicht" (camera view). Versioning as before (DataStore with JSON).

### 4.4 Recipe and Development
- Recipe: `zoom` (ratio, crop in sensor coordinates) and `focus` (point, locked yes/no, for information only).
- Development: The crop comes before the output stage (same as the crop to the aspect ratio, 09 §3.4). The grain scale from the film format stays. The grain does not become coarser when you zoom, as it does with a longer lens.

## 5. Tests

- **JVM:** Conversion viewfinder point → sensor region at all rotations. Zoom levels from focal lengths. Reading and writing a recipe with `zoom`.
- **Instrumented (emulator):** The simple view starts. Switch preset (preview bakes). Brightness and shadows act on the film values. Switch to the full view and back without reopening the camera (frame counter keeps running). Photo from the simple view with recipe. Zoom 2× gives a cropped JPEG with the expected aspect ratio.
- **Pixel:** Zoom levels and module switching, tap-to-focus with state, lock, and frame rate when zooming.

## 6. Steps and Effort

1. Setting and view switch, `SimpleViewfinderScreen` with viewfinder image, shutter, brightness, shadows, preset bar (existing functions) – small.
2. Focus: tapping, ring, lock (camera and UI) – medium.
3. Zoom: ratio on the camera, levels, gestures, recipe and crop in development – medium to large (zoom via raw and crop in the engine).
4. Switch camera (front/back): choice of the camera in the `ViewfinderController` (today fixed to the first rear camera). Mirroring exists – small to medium.
5. Tests and measurement on the Pixel.

**Status 2026-11-02:** Steps 1–4 are implemented, and step 5 is done in the emulator.
- Step 1: `SimpleViewfinder.kt`, shared state `FilmState.kt`, setting "Ansicht beim Start" (view at start).
- Step 2 (focus): Tapping sets the AF and AE region (`MeteringGeometry` converts viewfinder point → sensor at all rotations and mirrored). AF is in mode AUTO with trigger, and after 5 s it goes back to continuous AF. A long press locks focus and exposure (notice, yellow indicator "AF/AE gesperrt" in the header). Tapping the image or the indicator releases the lock. The focus ring pulses while searching, is red when "not sharp", and has a dot in the middle when locked. The focus point is in the recipe (`focus`).
- Step 3 (zoom): `CONTROL_ZOOM_RATIO` (Android 11+, otherwise `SCALER_CROP_REGION`) on viewfinder, shutter and ring-buffer requests. The levels come from the field of view of the physical modules (focal length/sensor width, `ZoomStops`), plus 2× if no level lies between 1.5× and 3×. Zoom pill and two-finger zoom, notice "2,6× · 7 MP". Recipe `zoom` with ratio and crop (ratio ÷ level of the module that delivered the raw, from `LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID`). The engine crops centered after the format (`output_crop`), and the grain scale refers to the crop.
- Step 4 (switch camera): The button is to the right of the shutter (full view: "Kamera wechseln" (switch camera)). It appears only if the opposite side delivers raw (the capture always develops from the raw). Switching closes the camera and opens the other on the same surface. Zoom and focus start anew.
- Step 5: JVM tests (`CameraControlsTest`, `RecipeZoomTest`), engine test `output_crop`, instrumented `SimpleViewfinderTest` (start with film, focus lock in the recipe, zoom 2× halves the developed photo: 853×1280 → 427×640). The emulator check covered the focus ring, the lock with indicator, and a photo with focus in the recipe.
- Open only on the Pixel: The emulator camera has no zoom (range 1–1) and no front camera, so neither the zoom pill nor the switch button appears there. To check on the Pixel: levels and module switching, crop with tele module, focus states, frame rate when zooming, and whether the front camera delivers raw.

You can complete and test step 1 (with the layout from §2) without a device. You can check steps 2 and 3 functionally in the emulator. The behavior of the real modules (levels, focus states) you can check only on the Pixel.
