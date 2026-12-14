# 15 · Presets Factory

Plan of 03.11.2026, at the user's request: The app starts in the viewfinder (implemented, 56a1bb5). Today the full view has many settings, as rows of chips and controls over the image (process, output, light, filter, aging, creative blocks, controls). They move into a dialog of their own for creating and editing presets: the **Presets Factory**. The viewfinder thereby stays tidy. Anyone who wants to build a look does so in a place made for it.

## 1. Goals

- **One place for all look settings.** Everything that makes up a preset is in the factory. It is not scattered across viewfinder and darkroom.
- **See live what you do.** The viewfinder image keeps running at the top and shows every change immediately (film preview as today, ≈ 150 ms cross-fade when rebaking).
- **Few decisions at once.** Five areas one after another instead of ten chip rows at once. Each area first shows the usual choices. Finer points appear only on request.
- **Nothing gets lost.** Cancel asks only if the user changed something. The user can undo every change. A double tap returns every control to the value of the film.
- **Operable with one hand.** Operation in the lower half of the screen, buttons at least 48 dp, text not smaller than 14 sp.

## 2. How to Get In

| From | How | What opens |
|---|---|---|
| Simple view | controls button at the bottom right (today: switch to the full view) | factory with the chosen film or preset as starting point, mode "Ausprobieren" (try out) |
| Preset bar | long press on an entry | own preset: "Bearbeiten" (edit). Film: "Neues Preset aus Warm 400" (new preset from Warm 400) |
| Preset bar | last entry "+ Neu" (+ new) | factory, mode "Neu" (new), starting point: chosen film |
| Menu (gear) | "Meine Presets" (my presets) | list of own presets (§6) |
| Darkroom | "Als Preset speichern" (save as preset) (exists) | factory with the look of the photo. The preview is the photo instead of the viewfinder |

The **full view is dropped** as a view of its own. Its look settings go into the factory. Its measurements (fps, buffer, quality level) go into the camera report under "Entwickler" (developer). The setting "Ansicht beim Start" (view at start) (docs/14 §3) thereby becomes superfluous and is dropped.

## 3. Structure

The factory is a sheet that slides up from below over the viewfinder. The viewfinder image moves up and becomes smaller, but keeps running. It is the same surface, with no newly opened camera (as with the view switch, docs/14 §3).

```
┌──────────────────────────────────┐
│  ✕ Abbrechen   Neues Preset  Speichern│  header: mode as title, save lit as soon as something is changed
│ ┌──────────────────────────────┐ │
│ │                              │ │
│ │     Viewfinder image (live)  │ │  ≈ 40 % of the height, film preview
│ │                              │ │
│ │                  [A|B] [↶]   │ │  comparison with the starting point, undo
│ └──────────────────────────────┘ │
│  Film   Entwicklung  Licht  Effekte  Feinschliff │  areas as tabs, swipeable
│  ━━━━                            │
│ ┌──────┐┌──────┐┌──────┐┌──────┐ │
│ │ ▓▓▓▓ ││ ▓▓▓▓ ││ ▓▓▓▓ ││ ▓▓▓▓ │ │  area "Film": cards with preview image
│ │ Warm ││ Warm ││ Grün ││ Kino │ │  (small image of the current viewfinder in the look),
│ │ 400 ✓││ 800  ││ 200  ││ 400  │ │  name, group (color negative, slide, B/W, cinema)
│ └──────┘└──────┘└──────┘└──────┘ │
│  Farbnegativ · Dia · SW · Kino   │  filter by group
│                                  │
│  Warm 400: soft colors, fine grain; for daylight.  │  one sentence about the film
└──────────────────────────────────┘
```

**Viewfinder image fill or whole (8.11.2026):** The default is "fitted": The format fills the width of the image area and stands vertically in its middle. What protrudes at the top and bottom lies under header and sheet or outside the screen. The button at the bottom left of the image switches to "Ganzes Bild" (whole image) and back ("Füllen" (fill)). "Ganzes Bild" shows the whole camera image in the sensor's aspect ratio, with borders left and right. The app remembers the choice (`nlg_ui` → `factory_image_full`). A|B and undo always lie in the visible image area.

### 3.1 The Five Areas

Each area shows the usual choice large at the top. Below it, "Mehr" (more) shows rarities. What differs from the starting point carries a dot on the tab ("Licht •"), so that you can see where you changed something.

1. **Film** – Cards with a small preview image per film (from the running viewfinder, downscaled, baked once per visible card when opening, otherwise the color swatch of the film). Filter by group. One sentence of description for the chosen film.
2. **Development ("Entwicklung")** – Process (normal / cross, only if the film can do it). Output as cards with name and kind (scan, print, Abzug Glanz, Abzug Seidenmatt, baryta, light table). Incompatible items do not appear at all instead of being grayed out. Below that, push/pull as a step control (−2 … +3, whole and half steps, labeled "Pull 1", "Normal", "Push 2").
3. **Light ("Licht")** – Scene light: automatic (with measured color temperature next to it), daylight, shade, tungsten, fluorescent … as chips with symbol. Color temperature fine control (mired) only for scan and print. Attachment filters as round color swatches (blue, yellow, dark red …), "no filter" first.
4. **Effects ("Effekte")** – Creative blocks by kind in expandable groups: aging, light sources, graduated filter, light leak, multiple exposure, darkroom. One choice per group, "none" first. The chosen group shows its name in the group header ("Leuchten: Flou 1"). Collapsed groups without a choice take only one row. Blocks that only work with B/W paper appear only then.
5. **Fine-tuning ("Feinschliff")** – Controls with value, unit and a small mark at the value of the film: brightness (EV), shadows, contrast, grain. "Mehr Regler" (more controls) opens the remaining values of the plugin schema (level "basic", as in the darkroom, `SchemaControls`). "Experte" (expert) also shows the level "expert". The user can take over groups from other films ("grain from S/W neutral 400"), with origin display as in the darkroom (`OriginLabel`).

### 3.2 Operating Rules

- **Live:** Every choice takes effect immediately in the viewfinder image. When the app must rebake (film, output, filter, light, blocks), a thin progress bar shows under the image while baking. Controls act without baking.
- **Comparison A|B:** Holding pressed shows the starting point (film or preset at opening). Releasing shows the new look. The comparison needs no second baking: both tables stay in memory (like the A/B comparison of the darkroom, M5).
- **Undo:** Button ↶ under the image, history of the last 30 changes. Dragging a control counts as one change.
- **Reset:** Double-tapping a control sets the value of the film. "Bereich zurücksetzen" (reset area) is at the end of each area.
- **Help:** An "i" next to terms that not everyone knows (push/pull, cross processing, halation, reciprocity) opens two sentences of explanation. No technical terms without explanation.
- **Cancel:** Closes immediately without changes. With changes, a short question appears: "Änderungen verwerfen?" (discard changes?) (Verwerfen (discard) / Weiter bearbeiten (keep editing)).

### 3.3 Saving

```
┌──────────────────────────────────┐
│  Preset speichern                │
│  Name  [ Warm wärmer           ] │  suggestion from film and main change
│  ┌────┐                          │
│  │ ▓▓ │  preview image: current viewfinder image in the look
│  └────┘                          │
│  ( ) In die Preset-Leiste vorn   │  order: new presets first
│  [ Speichern ]   [ Nur ausprobieren ] │
└──────────────────────────────────┘
```

- **Name suggestion:** Film plus the most striking change ("Warm 400 · Push 1", "Kino Nacht 400 · Cross", "S/W neutral 400 · Rotfilter"). The user can edit it freely. Duplicate names get "(2)".
- **Saving** creates a `UserPreset` (existing format, `core/presets/UserPresets.kt`) and selects it in the viewfinder. When the user edits an own preset, the dialog offers two choices:
  - **"… überschreiben" (overwrite)** (default) keeps name and place.
  - **"Als neues Preset mit eigenem Namen" (as a new preset with its own name)** creates a new preset. It has a name suggestion (for example "Name 2") and the choice "Vorn in der Preset-Leiste" (at the front of the preset bar).
  - If the user types a different name in the name field, this automatically chooses "new". The original then stays unchanged.
  - The button is accordingly called "Speichern" (save) or "Als neues speichern" (save as new). "Abbrechen" (cancel) is always there.
- **"Nur ausprobieren" (only try out)** adopts the look in the viewfinder without saving it (as the full view does today). The header of the simple view then shows "+ Anpassungen" (docs/14 §3). Tapping it opens the factory again with this state.

## 4. Content of a Preset

The current `UserPreset` stays unchanged: film, output, filter, aging, cross, scene light, controls (`settings`), adjustments (`adjustments`: groups from other films, baked values, blocks), time. New in addition:

- `thumbnail`: small JPEG (≈ 160 × 120) of the viewfinder image at saving, for preset bar and list.
- `order`: place in the preset bar.
- `basedOn`: origin (film or preset), for "reset to starting point" and the display "from Warm 400".

The format stays readable for old presets (missing fields = no preview, order by time).

**Factory and own presets (8.11.2026):**
- **Factory presets** (the films) never change. Saving always creates a copy as an own preset.
- **Symbol before the name:** lock = factory preset, person = own preset (`PresetKindIcon`). It appears in the carousel, in the darkroom (preset chips) and under "Meine Presets". In the carousel the symbol counts toward the width of the entry so that the pill stays centered.
- **Same name:** If an own preset with this name already exists (case does not matter), the app asks ""Name" überschreiben?" (overwrite "Name"?). After confirmation the new preset replaces the old one. ID, place and date remain. Before, the name silently got "(2)". This applies in the factory and in the darkroom. Renaming and duplicating under "Meine Presets" continue to assign unique names.
- Tests: `PresetFactoryLogicTest.clashFindsOwnPresetWithSameNameOnly` (JVM), `PresetFactoryTest.sameNameAsksAndOverwrites` (device).

## 5. What Changes in the Viewfinder

- The controls button of the simple view opens the factory ("try out" with the current look).
- The preset bar gets "+ Neu" at the end and reacts to a long press (§2).
- Brightness and shadows stay in the viewfinder (quick correction per capture). In the factory they are part of the preset. When the user chooses a preset, the viewfinder adopts its values.
- The full view and its button "Einfach" (simple) are dropped. `FilmControls` in `ViewfinderScreen.kt` becomes the factory. The code is not maintained twice.

## 6. My Presets (List)

From the menu: list with preview image, name, "aus Warm 400" (from Warm 400). Per entry: edit (factory), rename, duplicate, delete (with undo as a notice at the bottom, 5 s), order by dragging.

Since 14.12.2026 the list has two tabs: "Looks" (this list) and "Effekte" with the own effect recipes (rename, share, delete with undo; docs/51 §9.4, §9.5).

### Sharing and Importing (10.11.2026)

Decided: only in the paid version, without server and community area, direct exchange from phone to phone. Built (code: `PresetShare.kt` in `core/presets`, `PresetSharing.kt` and `MyPresetsScreen.kt` in `feature/viewfinder`).

- **Flow:**
  - Per entry in the menu: "Als Datei teilen" (share as file) (file `<name>.nlgpreset.json` via the Android share menu, FileProvider) and "QR-Code zeigen" (show QR code).
  - At the top the action "Importieren" (import) with "Aus Datei" (from file) (file picker) and "QR-Code scannen" (scan QR code). The scanner is full-screen with CameraX and ZXing, uses the rear camera and asks for the camera permission.
  - Import creates a new preset with a new ID. The name stays. If the name is the same, the app makes it unique as when duplicating. The preset stands at the front of the bar. On an error a notice dialog appears.
- **Format:** JSON `nlg.preset-share/1` with `name`, `film`, `output`, `filters`, `aging`, `cross`, `cctK`, `settings`, `adjust`. No internal fields (`id`, `order`, `createdAt`).
- **Check on import:**
  - Format recognized, film present, output matches the film, filter, aging and blocks known.
  - Only known controls with allowed value count (`lens`: 12, 24, 25 or 27). Values finite and |v| ≤ 1e5. `cctK` between 1000 and 20000 K.
  - Keys of the baked values with a dot, at most 500 baked values.
  - The app trims the name and shortens it to 60 characters (trademark rules: user names are free, docs/06 §1).
  - File at most 256 KB, unpacked QR content at most 256 KB.
- **QR code:** content `NLGP1:` + Base45 (RFC 9285) of raw deflate of the JSON. Alphanumeric QR mode, error correction M. Since 14.12.2026 the code leaves out controls at their general default (docs/51 §9.5): a look has 260 to 670 characters instead of about 3000 (limit 3391), so it fits into one code. The app needs no several codes or deviations from the film.
- **Effect recipes** (since 14.12.2026, docs/51 §9.5): same ways and checks, format `nlg.effects-share/1`, file `<name>.nlgeffects.json`. "Importieren" reads both kinds and changes to the tab of the kind.
- **Unlocking:** via `Pro.unlocked` (`core/presets/src/debug|release`): always `true` in the debug build, `false` in release until the in-app purchase (Google Play Billing, one-time purchase) is connected. Sharing and import exist only with Pro.
- **Libraries:** ZXing core 3.5.3 and CameraX 1.4.2, both Apache-2.0, in the app's license list.

## 7. Implementation

- **`feature/presets`** (new module): `PresetFactory` (sheet with header, image-area control, tabs), one composable per area (`FilmSection`, `DevelopSection`, `LightSection`, `EffectsSection`, `TuneSection`), `SavePresetDialog`, `MyPresetsScreen`.
- **State:** `FactoryState` with starting point (`basedOn`), current look (today `FilmState` in the viewfinder, docs/14 §4.2), history for undo and comparison A|B. Changes go through the same functions as today (`selectFilm`, `selectUserPreset`, `setFilmSettings`).
- **Shared building blocks with the darkroom:** Schema controls, groups from other films, origin display and A/B comparison move from `feature/darkroom` into a shared package (`core/design` or `feature/presets`). Do not copy them.
- **Preview images of the film cards:** capture one downscaled viewfinder image (≈ 256 × 192) once at opening and bake it with the film per visible card (baking ≈ 70–210 ms on the Pixel, docs/12 M3, one after another, visible cards first). Without a finished preview: color swatch from the pack.
- **Texts:** all descriptions and help texts as string resources (en, de), film descriptions from the pack if present.

## 8. Tests

- **JVM:** Name suggestion. History (undo, merging when dragging). Read and write `UserPreset` with `thumbnail`, `order`, `basedOn`, and old presets without these fields. "Reset area".
- **Instrumented (emulator):** Open factory, choose film (preview bakes), choose output and blocks, change controls. A|B shows the starting point. Save → preset in the preset bar and selected in the viewfinder. Cancel with changes asks. The viewfinder keeps running during the factory (frame counter), with no reopening of the camera.
- **Usability test:** with the 3–5 analog photographers from M5 (docs/12 §9, blocked): task "Build yourself a warm look with push 1 and save it", time and stumbling points.

## 9. Steps and Effort

1. Skeleton: module, sheet over the viewfinder, tabs, areas "Film" and "Development" with the functions of today's full view. The controls button opens the factory – medium.
2. Areas "Light", "Effects", "Fine-tuning" (share the schema controls from the darkroom) – medium.
3. Saving, editing, "try out only", undo, A|B – medium.
4. Preview images of the film cards and preset preview – small to medium.
5. "My presets" and preset bar with "+ New" and long press. Remove the full view and the setting "view at start" – small.
6. Tests, measurement on the Pixel (baking of the preview images, frame rate of the viewfinder during the factory) – small.

## 10. Implementation Status

**03.11.2026: Steps 1–5 implemented, step 6 in the emulator.**

- **Implemented:**
  - Sheet over the continuing viewfinder with header (cancel, title by mode, save), the five tabs with a dot for changes, A|B (hold pressed), undo (30 steps, one control drag counts once) and "reset area".
  - "More controls" and "Expert" use the schema controls of the darkroom (`SchemaControls`, now public) including "group from another film".
  - Saving with name suggestion (`PresetNames`) and preview image from the viewfinder (PixelCopy), "at the front of the preset bar", "try out only", when editing "save as new".
  - Preset bar with "+ New" and long press. "My presets" in the menu.
  - The app no longer has the full view and the setting "view at start". The measurements of the viewfinder are in the menu.
- **Deviations from the plan:**
  - No separate module `feature/presets`: The factory needs viewfinder and film state and therefore lives in `feature/viewfinder`. The schema controls come from `feature/darkroom`.
  - The preview image is a JPEG next to the preset file (`UserPresets.thumbnail`), not a field in the preset.
  - Film cards show name and kind without a preview image of their own (baking per card would be ≈ 0.1–0.2 s per film on the Pixel, open).
  - A|B rebakes the starting point instead of keeping both tables in memory.
  - Controls are reset with the "Back" button, not by double-tapping.
  - Push/pull is a step control in half steps instead of six chips. The chips did not fit into the width.
  - The order in "My presets" is changed via "Move up"/"Move down" in the entry's menu instead of by dragging.
  - The darkroom continues to save with its own dialog.
- **Bugs that the UI test found and that are fixed:**
  - A control moved while a new film was baking was overwritten by the finished baking.
  - The origin of a preset showed the start film instead of the chosen film.
  - The arc of the shutter ran as an endless animation even without development and made the UI redraw constantly.
- **Tests:**
  - JVM `PresetFactoryLogicTest`: history, names, preset format with `order` and `basedOn`, sorting, preview image.
  - Instrumented `PresetFactoryTest` (Compose test with Espresso 3.7, older versions do not run under Android 17): choose film and push, save, preset with push 1 and preview image, viewfinder keeps running, cancel and discard restore the look. Edit an own preset (long press in the preset bar), save under a new name: new preset, original unchanged.
- **Decided (03.11.2026): no preview images on the film cards.** For that the engine would have to capture a scene-linear crop of the viewfinder. It would have to bake and render the crop once per film (on the Pixel ≈ 0.1–0.2 s per film, 19 films). The running viewfinder image above shows the selected result anyway. The cards give name and kind, and below them is the tuning of the film. If the usability test shows that images on the cards are missing, they will come as a step of their own.
- **Open:** Usability test with photographers (docs/12 §9, blocked). Measurement on the Pixel.

**10.11.2026: Sharing and import of own presets built (§6).**

- **Status:** File and QR code, import from file and scanner, check on import, unlocking via `Pro.unlocked`.
- **Tests:** JVM `PresetShareTest` (5 tests: JSON round trip, QR round trip including size, rejections, name shortening, Base45 vectors from the RFC) and `PresetQrTest` (generate a full preset as a QR image and read it back with ZXing), all green. Tested in the emulator: menus, QR dialog, scanner opens with camera image.
- **Open:**
  - Real scanning and import from file are not yet tested live (Pixel test pending).
  - Connect the in-app purchase (Google Play Billing). Until then the release is blocked.
  - Block creating and saving own presets in the free version.

## 11. Dice (8.11.2026)

- **Buttons:**
  - Dice symbol "Alles würfeln" (roll everything) in the header next to the title (simple and full mode): film, development, light, effects, fine-tuning and blocks.
  - "Würfeln" (roll) per tab next to "Bereich zurücksetzen": only the values of this tab.
- **Flow of "roll everything":** first the app bakes film (always a different one), output, light and effects. Then it sets push, fine-tuning and blocks to the default values of the new film.
- **Undo** takes back a roll as one step.
- **Tame** (chosen by the user), values in `FactoryDice`:
  - **Development:** push −0.5 … +1, normal most often (push brightens, the exposure stays). Cross in 10 % of the rolls.
  - **Light:** scene light arbitrary, attachment filter in 30 % of the rolls. With "roll everything" the light changes only in 30 % of the rolls, because wrong light gives strong casts.
  - **Effects:** aging in 25 % of the rolls, at most one creative block. The roll does not use multiple exposure. It uses paper blocks only on paper.
  - **Fine-tuning:**
    - strength 70 … 150 %
    - contrast ×0.8 … 1.3
    - shadows ±0.3
    - grain ×0.6 … 1.6
    - color: scan ±15 CC, print ±5 printing-light points
  - **Blocks:** Each block is on in 30 % of the rolls, with medium strength. Halation and adjacency effects flip the state of the film in 30 % of the rolls. The roll never changes grain (since 26.11.2026), not even in the dice of the look card (there only Wenig … Stark (little … strong)).
  - The exposure always stays as it is.
- **Inserted roll:** The film stays fixed (button "Würfeln" in the tab Film hidden).
- **Tests:** `FactoryDiceTest` (JVM, fixed randomness): ranges, only the chosen tab changes, exposure stays. Tested on the Pixel: roll changes the viewfinder image, undo restores the starting point.
