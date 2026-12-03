# 23 – Film Roll Mode

Basis: docs/04 §5 (idea), docs/09 §2 (group "Film & Entwicklung" (film and development)), docs/13 §5.4 (light leak at the start of the film needs a roll).

## 1. Idea

A roll has one film and 24 or 36 exposures. Until it is full or "rewound", no photos are visible. Afterwards the app develops the roll, and all images appear at once, with a contact sheet (docs/24).

The mode is optional. Without a roll the app stays as it is.

## 2. Flow

1. **Loading:** In the viewfinder choose "Rolle einlegen" (load roll). A sheet (bottom sheet) shows:
   - Film (carousel as in the viewfinder)
   - Length: 12, 24 or 36
   - Push/pull: −1, 0, +1, +2 EV
   - Output (scan/print)
2. **Shooting:**
   - The film stays fixed, and the carousel is hidden.
   - Exposure, shadows, zoom and HDR remain selectable.
   - At the top is the frame counter "7 / 36".
   - After the shutter release there is no preview image. The gallery field shows a film canister with the counter.
3. **Full or rewind:**
   - After the last frame "Rolle voll – entwickeln?" (roll full – develop?) appears.
   - Rewinding ends the roll early. There is a confirmation prompt for this, because it cannot be undone.
4. **Developing:**
   - The roll appears in the gallery as a stack "Im Labor" (in the lab), with progress (n of N developed).
   - The development runs in the background as today (DevelopService).
   - When all images are finished, the contact sheet opens. Only then does the app put the photos into the system gallery (MediaStore).
5. **Afterwards:**
   - The images are normal photos, the darkroom is open.
   - The roll stays in the gallery as a group, with contact sheet and the export "Kontaktbogen teilen" (share contact sheet).

## 3. Rules

- **Push/pull** applies to all images of the roll: It is in the recipe as `settings.push`, the roll locks the "Push" control.
- **No preview:**
  - No preview image, no tapping on the last photo.
  - The captures nevertheless run through merge and recipe immediately so that nothing is lost. Developing happens only at the development step.
- **Exclusion:** Multiple exposure counts as one frame of the roll. Long exposure (docs/25) too.
- **Abort:** Quitting the app or switching cameras changes nothing. The app saves the roll, and the roll continues the next time the user opens it.
- **Deleting:** Individual images of an undeveloped roll cannot be deleted. As with film, that is only possible after developing. Discarding a whole roll works with a confirmation prompt.
- **Light leak at the start of the film** (docs/13 §5.4, later): The first 1–2 frames get the block with a seed per roll.

## 4. Data model

New file `filesDir/rolls/<id>.json`, format `nlg.roll/1`:

```json
{ "format": "nlg.roll/1", "id": "ROLL_20261107_101500", "film": "orange400", "output": "neutral",
  "length": 36, "push": 1.0, "loadedAt": "…", "state": "LOADED|IN_LAB|DEVELOPED",
  "shots": ["NLG_…_097.dng", …], "rewoundAt": null, "developedAt": null }
```

- The recipe of every image contains `roll` (id) and `frame` (frame number, from 1).
- `AppSettings` gets no field. The active roll is the one with `state = LOADED` (at most one).
- `RollStore` (core/media) reads and writes the rolls. `PhotoStore.shots()` stays the same, the gallery groups via `recipe.roll`.

## 5. Holding back the development

- In a roll, `Capture.processFrames` does not call `develop(dng)` but only stores DNG and recipe.
- `RollService.develop(roll)` develops one after the other with `DevelopService.develop`. The states are `IN_LAB` and afterwards `DEVELOPED`. A `StateFlow` delivers the progress.

## 6. UI

- **Viewfinder:**
  - Instead of the preset bar, the roll's film canister with the counter "7 / 36" appears.
  - The gallery field shows the canister.
  - A menu on the canister offers "Zurückspulen" (rewind) and "Rolle verwerfen" (discard roll).
- **Entry point:** In the header line of the viewfinder, next to format and HDR, the roll appears as a chip ("Rolle" or "7/36").
- **Gallery:**
  - Rolls appear at the top as their own row: canister, film, date, state.
  - A tap on a developed roll opens the contact sheet, a tap on a roll in the lab shows the progress.

## 7. Tests

- `RollStoreTest` (JVM):
  - Creating, counting, full, rewinding.
  - At most one loaded roll.
  - Reading and writing the JSON.
- `RecipeTest`: the test reads and writes `roll` and `frame`.
- Device:
  - The test creates a roll with 3 frames (test length), and the roll becomes full.
  - Developing writes three photos and the contact sheet.
- **Status (7.11.2026):** `DoubleRollLongTest.rollOfThreeIsDevelopedWithContactSheet` runs through on the emulator: roll with 3 frames, push +1, developed, contact sheet published. Also passed on the Pixel 11 Pro.
