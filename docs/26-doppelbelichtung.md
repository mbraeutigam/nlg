# 26 – Double Exposure Mode

Basis: docs/13 §4.1. The block `multi-exposure` exists: partial exposures as `*.exp` next to the DNG, sum of the exposure H in the film, ghost image in the viewfinder.

## 1. Idea and scope

Double exposure as its own mode in the viewfinder instead of as a block in the Presets Factory. Creatively it is about silhouette and landscape, face and texture, or two viewpoints of a place.

**As on film:**
- Both exposures land on the same frame of the same film. The amounts of light add up, `H = H₁ + H₂`.
- Bright areas of one image outshine the other, dark ones let it show through. This creates the typical look, entirely without masks.
- There are no layer modes as in an image editor (multiply, darken …). Anyone who wants that uses the darkroom later.

**New compared to the block:**
- quick entry in the viewfinder
- weighting of the two exposures
- shifting, rotating or mirroring the second exposure
- first exposure from the gallery
- restart-proof: The first exposure stays when you quit the app.

## 2. Flow

1. **Switching on:** Chip "2×" in the header line, next to "Lang" (long) and "Rolle" (roll). HDR remains allowed, every partial exposure can be a series.
2. **First exposure:**
   - Release the shutter normally. The shutter button gets a marking "1/2".
   - Alternatively choose "Als erste Belichtung" (as first exposure) in the gallery (§4).
3. **Composing the second:**
   - The first lies as a ghost image in the viewfinder, as before as a log-H texture.
   - At the bottom a bar appears:
     - **Weighting:** Control from "1. stärker" (1st stronger) to "2. stärker" (2nd stronger). The default is −1 EV per exposure, so 0 EV together. The sum stays at 0 EV, only the ratio changes (±2 EV).
     - **Position:** A tap toggles the gesture, then dragging moves the ghost image, two fingers rotate it. A double tap resets it.
     - **Mirroring:** horizontal.
     - **Discard:** deletes the first exposure, with a confirmation prompt.
4. **Second exposure:** release the shutter, afterwards the app develops both together. The mode stays on, the next capture is again a first exposure.
5. **More than two:** "3×" and "4×" are selectable in the chip's menu. The default is then −log2 n per exposure.

## 3. Rules

- **Film:** The film of the first exposure applies to all. The preset carousel stays locked until the image is finished. Zoom, focus, exposure and camera (front/rear) may change.
- **Film roll (docs/23):** A double exposure counts as one frame. The frame is exposed only after the last partial exposure.
- **Long exposure (docs/25):** A partial exposure may be a long exposure. The reciprocity calculates per partial exposure with its duration.
- **Aspect ratio and orientation:** They apply as for the first exposure. If you hold the phone differently in between (portrait or landscape), the app fits the second exposure rotated by 90°. A position aid indicates this.
- **Abort:** Switching cameras and leaving the viewfinder keep the first exposure, as does a restart of the app. The app discards it only with "Verwerfen" (discard) or when you switch the mode off, each with a confirmation prompt.

## 4. First exposure from the gallery

- In the photo view there is "Als erste Belichtung verwenden" (use as first exposure). This only works with DNG, i.e. with photos from the app.
- The app copies the DNG including recipe as a partial exposure into the viewfinder. Film and output come from the recipe.
- The app creates the ghost image from the DNG. It develops the image once at viewfinder resolution, linear, as a log-H texture.

## 5. Data model

`recipe.exposures` changes from a list of file names to objects. Older recipes with plain file names remain readable.

```json
"exposures": [ { "file": "NLG_…_m1.exp", "ev": -1.3, "dx": 0.04, "dy": -0.02, "rotDeg": 3.5, "mirror": false,
                 "shutterS": 0.0167, "source": "camera|gallery" } ],
"exposureEv": -0.7
```

- **dx, dy:** in fractions of the long image side, relative to the last image. The first exposure moves and the last one stays fixed, as in the viewfinder.
- **exposureEv:** Weighting of the last exposure. For recipes without these values, `evEach` from the block applies as before.
- **Pending partial exposures:** The app stores them as `pending.json` in `files/shots` with film, output, aspect ratio and the parts. In this way the state survives a restart of the app. Today it exists only in memory (`Capture.pending`).

## 6. Engine

- **Development:**
  - `OffscreenRenderer::add_exposure` gets a transformation per partial exposure: offset, rotation, mirroring, 90° rotation for a different orientation. Sampling is bilinear in linear light.
  - Borders without image count as H = 0, i.e. unexposed film.
  - EV and reciprocity apply per partial exposure. For this, `multi` gets its own values per part instead of `log10 t of the others`.
- **Viewfinder:** The ghost image texture gets the same transformation as a uniform. Gestures only change the uniform, nothing is rebaked.
- **Darkroom:** Weighting and position can be changed afterwards. The parts stay as `.exp`.

## 7. UI (within the scope of the later UX overhaul)

- **Chip "2×":** off = outlined, on = bright background. After the first exposure it shows "2× · 1/2".
- **Bar for the second exposure:** above the shutter button, like the roll's bar. In this phase it replaces the preset carousel.
- **Shutter button:** small "1" or "2" in the ring.
- **TalkBack:** The control announces "Erste Belichtung stärker, plus eine Blende" (first exposure stronger, plus one stop). Moving also works via actions ("nach links" (to the left), "nach rechts" (to the right)).

## 8. Implementation in steps

1. Data model, `pending.json` and restart-proofing, chip "2×" with weighting, without position. Weighting in the viewfinder and in the development.
   - **Implemented.** Only 2× and 3×: The pack has the blocks `doppel` and `dreifach`, a 4× would need a newly signed pack.
   - Weighting via `multiEv` in the adjustment JSON (development) and `Viewfinder.setMultiBalance` (viewfinder, uniform only).
   - After a restart the app creates the ghost image anew from the first partial exposure (see step 3).
2. Position: offset, rotation, mirroring in viewfinder and development, with gestures.
   - **Implemented.** "Lage" (position) in the bar switches on a gesture layer above the viewfinder image: dragging, rotating with two fingers, double tap resets. There are actions for TalkBack.
   - In the shader the position applies when the shader reads the sum (module `multi_exposure`, texture `multi_exposure_sum`, uniforms `mod_multi_exposure[2]`, `[3]`), identically in viewfinder, development and darkroom.
   - The recipe stores it in the orientation of the sensor. `ExposurePose.toRaw` converts it. The conversion covers: rotation of the viewfinder, front camera, zoom crop.
   - **Only for 2×:** With 3× the earlier exposures lie in a shared texture, so a separate position per exposure is not possible.
3. First exposure from the gallery.
   - **Implemented.** "Als erste Belichtung verwenden" in the photo view copies the DNG as `*_g1.exp` and creates `pending.json` (`PendingExposures`, now in core/media). Afterwards the app goes back to the viewfinder.
   - If the ghost image is missing (gallery, restart), the app creates it from the darkroom's preview (`DevelopService.ghostPreview`, without grain). It goes as an RGBA buffer via `Viewfinder.setGhost`, the same way as a camera image.
   - **Limit:** This preview already has the film look and runs through the film once more in the viewfinder. The ghost image then has somewhat higher contrast than the later development, which starts from the DNG. With zoom the image crop does not match exactly.
4. Subsequent changes in the darkroom.
   - **Implemented.** The darkroom incorporates the partial exposures (`DarkroomSession::add_exposures`, developed once, appended anew for every look).
   - Weighting and position only change uniforms (`set_multi`). Here you set the position with controls instead of gestures.
   - "Entwickeln" (develop) writes the values into the recipe.

## 9. Tests

- **Lab and engine:**
  - Twice the same scene with −1 EV each gives the same capture as 0 EV (present, docs/13 §4.1).
  - Weighting: −0.5 / −1.6 EV gives the same sum of H.
  - An offset of 10% shifts an edge by 10% of the long side.
  - Unexposed borders stay at H = 0.
- **JVM:**
  - Recipes with old and new `exposures` are read and written.
  - `pending.json` survives loading and saving.
- **Device:**
  - First exposure, quit app, restart, second exposure: one photo with two parts.
  - First exposure from the gallery, second in the viewfinder: film and output match.
- **Status (7.11.2026):** Device tests in `app/src/androidTest/.../DoubleRollLongTest.kt` run through on the emulator (API 37). They cover weighting and position in the recipe, partial exposure across a new viewfinder, and photo from the gallery as first exposure. The Pixel is not yet checked. The tests found two errors and the team fixed them. First, the mode did not reach the selection if the film was chosen only afterwards. Second, leaving the viewfinder during baking could crash (`Viewfinder.close` against a running `setFilmFromPack`, now with a read-write lock).
