# 28 – UX Inventory

As of 7.11.2026, Pixel 11 Pro (Android 17), font scale 1.15, light. The check used Oh My Android and covered all screens, a TalkBack check, font scale 2.0 and dark mode. This is the basis for the overhaul. These design rules already apply: Material You with system colors, the viewfinder stays dark, selected items are always `primary`.

## 1. Cross-cutting problems

| # | Problem | Where | Weight |
|---|---|---|---|
| Ü1 | **Header under the status bar:** Title and "Zurück" (back) lie over clock and battery. Content scrolls through underneath (insets missing). | Settings, gallery, photo view, My Presets, camera report | high |
| Ü2 | **"Zurück" inconsistent:** Sometimes it is on the right and outlined, sometimes on the left and filled, sometimes in the button row. It is never the usual arrow at the top left. | all subpages | high |
| Ü3 | **Button texts break mid-word:** "Lösche-n" (delete), "Entw-ickel-n" (develop), at font scale 2.0 "Entwicklungsrau-m" (development space). "Löschen" then disappears entirely. | Photo view, darkroom | high |
| Ü4 | **Film selection looks different everywhere:** The carousel orders by color and per family. Darkroom, full mode of the Factory and roll order alphabetically, with every sensitivity individually. | Darkroom, Factory, roll | medium |
| Ü5 | **Developer content visible to everyone:** Engine, Vulkan and fps lines in the menu, camera report as a raw JSON excerpt, controls "only in the lab", units like µm and "factor". | Menu, camera report, darkroom | medium |
| Ü6 | **Loading states missing:** While loading, the gallery shows "Noch keine Fotos" (no photos yet) although photos exist. | Gallery | medium |
| Ü7 | **Light/dark inconsistent:** The roll sheet is dark, the menu light (system light). The darkroom has a black image area with dark status icons that you cannot see. **Status 21.11.2026:** Everything above the viewfinder is always dark (menus, dropdowns, sheets, dialogs), because light areas over the dark viewfinder disturb the judgment of the image. Full-screen pages follow the system (docs/34 §7). | Roll, darkroom | medium |
| Ü8 | **State is lost:** Switching light/dark or font size closes the opened photo. | Photo view | low |

## 2. Per screen

### 2.1 Viewfinder
- **Header line jumps:** The chips "Lang" (long), "2×" and "Rolle" (roll) appear only when the camera is ready, and they shift the line. "Lang" temporarily disappears after camera restarts.
- **"HDR aus" (HDR off) is light blue:** A choice by hand counts as active, so "off" is also highlighted. It reads like "HDR on".
- **Zoom steps too small:** 40–43 dp wide (minimum 48 dp).
- **Scales hard to read:** The numbers on brightness and shadows are 9 sp directly on the image. TalkBack names no value.
- **Hint bubble covers the image:** "Wird entwickelt…" (being developed…) at the top center in the subject.
- **The gear is called "Einstellungen" (settings) but opens the menu.**

### 2.2 Menu
- The menu is a dialog in the center instead of a bottom sheet. Addendum 21.11.2026: The menu sheet is always dark over the viewfinder (docs/34 §7).
- Developer rows are at the bottom (Ü5). "Kamera-Bericht" (camera report) has the same rank as the gallery.

### 2.3 Settings
- Ü1, Ü2.
- Every setting has a long explanatory text. This feels like a manual and gives little overview.
- Values are blue text ("Aus" (off), "An" (on)) next to real switches, mixed.
- Two entries have almost identical names: "Absturzberichte auf dem Gerät sammeln" and "Absturzberichte auf dem Gerät" (collect crash reports on the device / crash reports on the device).

### 2.4 Gallery
- Ü1, Ü2, Ü6.
- The empty state is only a line of text at the top left, without a way back to the viewfinder.
- Grid without date or groups.

### 2.5 Photo view
- Ü1, Ü3.
- **Button wall:** There are eight text buttons (Zurück, Entwicklungsraum, Löschen, Teilen, Mit Filmrand teilen, Als erste Belichtung verwenden, DNG, TIFF 16 bit) (back, development space, delete, share, share with film border, use as first exposure, DNG, TIFF 16 bit).
- No swiping to the next photo, no zoom.
- Technical details are prominent ("Licht gemessen: 5599 K" (light measured: 5599 K), pixel dimensions).

### 2.6 Darkroom
- Ü3, Ü4, Ü5, Ü7.
- The operating concept is different from the Factory: six chip rows without a heading (film, process, output, light, filter, aging), and below them many specialist controls.
- "Zurück" and "Entwickeln" (develop) scroll away.
- The switch "Bewegtes Korn im Sucher" (moving grain in the viewfinder) is obsolete (the viewfinder no longer shows grain).
- The image is small with black borders.

### 2.7 Presets Factory
- **Simple Mode:** It is tidy, but rows do not look tappable (no arrow, value as text). "Alle Einstellungen ▸" (all settings) hangs half in the margin at the bottom.
- **Grain not assessable:** The viewfinder shows no grain, so you can no longer see the effect of the grain control.
- **Full mode:** The tab bar runs over the edge ("Fe…"). The film grid is alphabetical (Ü4). The selected card is only outlined instead of `primary`.

### 2.8 My Presets
- Ü1 (title lies directly on the clock), Ü2.
- The empty state explains only in text form and has no "Preset anlegen" (create preset) button.

### 2.9 Camera report
- The report is a raw JSON excerpt. It belongs in a developer area (Ü5).

### 2.10 Load roll
- It opens only as a narrow strip. You must pull it up first.
- It is dark despite a light system (Ü7). The film list has the problem of Ü4. Addendum 21.11.2026: Dark is now intended. Everything above the viewfinder is always dark (docs/34 §7).

## 3. Proposal for the overhaul (Material 3)

1. **Base scaffold for all subpages:** `Scaffold` with `TopAppBar` (arrow back on the left, title), correct insets, one shared component. Fixes Ü1 and Ü2.
2. **One film selection component** for carousel, Factory, darkroom and roll: by color, one card per family, sensitivity as a second level (as in Simple Mode). Fixes Ü4.
3. **New photo view:** The image is edge-to-edge with swiping between photos and zoom. At the bottom is a bar with icons (share, edit, delete, more ⋮). Under "Mehr" (more): share with film border, as first exposure, DNG, TIFF. Details about the photo are in an info sheet.
4. **Darkroom like the Factory:** the same Simple Mode with "Alle Einstellungen" and a fixed bar at the top (back, develop). Specialist controls only in full mode, without lab entries.
5. **Menu as a bottom sheet.** Developer content (engine lines, camera report, crash reports) moves into an area "Für Entwickler" (for developers) in the settings.
6. **Settings as a Material list:** title, one sentence of explanation, switch for on/off, selection as a dialog. A detailed explanation comes via an info icon.
7. **Smaller points:**
   - loading indicator in the gallery
   - empty states with a button
   - header chips with fixed width and placeholder
   - do not highlight "HDR aus"
   - zoom steps ≥ 48 dp
   - magnifier with grain in the Factory
   - sheets follow light/dark of the system (obsolete: since 21.11.2026 sheets, menus and dialogs above the viewfinder are always dark, docs/34 §7)

## 4. Order

1. **Quick and safe (P1):** base scaffold with insets and back arrow (Ü1, Ü2), button texts without breaks (Ü3), loading indicator of the gallery (Ü6), "HDR aus", zoom steps, status icons of the darkroom.
2. **Consistency (P2):** film selection component (Ü4), developer area (Ü5), sheets per system (Ü7, since 21.11.2026 always dark above the viewfinder, docs/34 §7), settings as a list.
3. **Redesign (P3):** photo view, darkroom like Factory, menu as a bottom sheet. The strength control (docs/27) also belongs here.

## 5. Status of stage 3 (7.11.2026)

- **Photo view** (`PhotoViewer`):
  - The image is edge-to-edge on black, with swiping between all photos.
  - Zoom works with two fingers or double tap. A tap hides and shows the bars.
  - At the bottom are share, edit, info, delete and more (share with film border, as first exposure, DNG, TIFF).
  - The details are in the info sheet, with the strength of the preset.
- **Darkroom:**
  - Simple mode like the Factory: film, strength, exposure, contrast, grain.
  - "Alle Einstellungen ▸" opens the previous controls. "Entwickeln" stays fixed in the header.
- **Menu:** a sheet instead of a dialog.
- **Strength control** (docs/27): in the carousel, in the Factory and in the darkroom.
- **Device (7.11.2026, `Stage3UiTest.menuGalleryViewerDarkroom`):** The test covered the menu sheet, gallery, photo view (info sheet, swiping), darkroom in simple mode and "Alle Einstellungen". Confirmed by hand: color temperature control on the left, thumbnail with the newest photo.

## 6. Small items (7.11.2026, done)

- **Submodules in Android Studio:** `.idea/vcs.xml` now contains only the project. libjxl, brotli, highway and skcms no longer appear in the commit and push dialog, and there is no more "Push failed" for google/brotli. The change to the file is local: `.gitignore` excludes `.idea/` (line 23), so the change applies only to Android Studio on this Mac. If Studio reports "Unregistered VCS root", choose "Ignore" there.
- **Animal detection:** First put on hold, then checked on the Pixel with the approval of the user (`AnimalProbe`): cat detected, class 16, confidence 0.48 (docs/30). Animal detection and probe removed on 24.11.2026.
- **Device tests UX stage 3 and strength:** `Stage3UiTest`, "OK (2 tests)" twice on the Pixel.
- **Test photos:** stay (user's decision).

## 7. Status of the UX overhaul (23.11.2026)

- **Deleting:** You can restore deleted photos for 5 s. When you leave the gallery, the deletion becomes final immediately. Gallery and photo view use the same undo bar.
- **Pro values:** The chip "Pro-Werte aktiv" (pro values active) shows deviating settings. You can undo a reset to the film.
- **Photo view:**
  - Shows the preview image immediately.
  - Sheets and dialogs are dark.
  - The info sheet names ISO and exposure time.
  - Undeveloped photos have "Jetzt entwickeln" (develop now).
- **Gallery:** A bar "Alle entwickeln" (develop all) appears when there are undeveloped photos.
- **Viewfinder:** On the first start, three hints appear (`tipsSeen`).
- **Development space and look card:**
  - "Vorher" (before) is also available in simple mode.
  - Tone and effects are initially collapsed.
  - When collapsed, the title shows "geändert" (changed) if the values deviate from the film.
- **UI in general:** uniform shapes and typography, headings for TalkBack, long page titles adapt, shorter settings texts, empty state for "Meine Presets" (My Presets).
- **Checked:** on the emulator (English and German). Not yet on the Pixel and not with a real camera image.
- **Placeholder icons of the film tiles:** Instead of random colors from a checksum, every family has a fixed gradient matching its color character (`FILM_STRIP_COLORS` in `LookCardUi.kt`). They appear only as long as no film preview is there (computation running, lock screen, no matching photo, error).
- **Deliberately open:** The film tiles now show the photo in the respective film (development space: current photo, adjust look: newest photo). They do not show the lock screen or photos from undeveloped rolls. The app caches the previews.
