# 24 – Contact Sheet and Film Border

## 1. Idea

Two outputs in the style of the lab:
- **Contact sheet:** one sheet with all images of a roll (docs/23) or a selection from the gallery. The strips have film border, perforation, frame numbers and the film name.
- **Film border for one photo:** a single photo with a visible film border, like on a scan of a negative or slide. It is a separate export next to the photo.

The app creates both from the fully developed photos. The development itself does not change.

## 2. Design of the border

The design is our own and film inspires it. It does not replicate real manufacturer borders, lettering or DX codes.

- **35 mm (3:2):**
  - Strip with perforation at top and bottom (8 holes per frame, rounded rectangles).
  - In the border area: the frame number ("7", "7A" in between) and the film name of the app (e.g. "ORANGE 400").
  - Small arrows next to the frame numbers.
- **Medium format (6×6, 6×7):** no perforation. Wide border with frame number and film name.
- **Large format (4×5):** narrow border with a notch at the top right (notch code as a simple shape, not a real code).
- **Color:**
  - Negative film (scan): orange mask as the border, the lettering exposed.
  - Slide and black-and-white: black border, the lettering bright.
  - The film type in the pack (`film.kind`) decides the choice.

## 3. Contact sheet

- **Layout:**
  - Paper in portrait orientation, aspect ratio 4:5, output 4000 × 5000 px.
  - 35 mm strips have 6 frames. 6×6 strips have 3. 6×7 strips have 3.
  - Slight rotation per strip (±0.4°) and uneven spacing, as if a person laid them on by hand.
- **Sheet:**
  - Slightly warm paper white.
  - At the bottom the line "Rolle ROLL_… · Orange 400 · 7.11.2026 · Push +1" (roll ROLL_… · Orange 400 · 7.11.2026 · push +1).
- **Format:** JPEG with sRGB, in Bilder/NLG under the name of the roll. Sharing works directly from the gallery.
- **Selection:** Mark several photos in the gallery and choose "Kontaktbogen" (contact sheet). The app lays them in capture order. The frame numbers then run 1 … n.

## 4. Implementation

- **Kotlin, Canvas/Bitmap** in `core/media/ContactSheet.kt` (no GPU path needed). Input is the photos (MediaStore URIs). The app decodes them reduced to the target size.
- `FilmEdge.draw(canvas, rect, edge, frameNumber, filmName)` draws a border. Contact sheet and single photo use the same function.
- **Font:** the app font from core/design (monospace for numbers). The app draws with `Paint`, without new font files.
- **Single photo with border:** Export in the photo view ("Mit Filmrand teilen" (share with film border)). The photo does not change. The copy goes into the cache and the app shares it. "Speichern" (save) stores it under Bilder/NLG.
- **Memory:**
  - When it draws, the app decodes at most one photo at target size (≈ 600 px wide) at a time.
  - The sheet itself needs, as ARGB_8888, 4000 × 5000 × 4 B ≈ 80 MB. On devices with little memory (`ActivityManager.isLowRamDevice`) the app creates it at half size.

## 5. Tests

- `ContactSheetLayoutTest` (JVM, pure geometry):
  - Number of strips.
  - Frame positions within the paper.
  - Numbers 1 … n.
  - Nothing overlaps.
- Device: contact sheet from 3 test photos. File present, size 4000 × 5000.
