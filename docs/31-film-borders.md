# 31 – Film Borders for a Photo

Replaces the single-photo border from docs/24 §1. The contact sheet (docs/24 §3) stays with `FilmEdge`.

## 1. Idea

- **Sharing:** In the gallery, "Mit Filmrand teilen" (share with film border) opens a sheet with a preview. In the sheet, the user chooses the border type and "Bild bis an den Rand" (image to the edge).
- **Design:** in the style of real borders, with the dimensions of real films and prints. Lettering uses the app's film name, without brands, manufacturer lettering or real DX codes (like docs/24 §2).
- **Classic:** The photo sits in the image window, the full border lies outside.
- **Image to the edge:**
  - The photo fills the whole area.
  - The border color lies outside at 75% opacity and fades to 0 toward the image window. The brown area then disappears into the image.
  - Perforation, notches and lettering lie slightly translucent on top.

## 2. Border types and dimensions (mm)

| Border type | Area | Image window | Special features |
|---|---|---|---|
| 35 mm negative | 38 × 35 (one frame) | 36 × 24 | KS perforation 2.794 × 1.981 mm, pitch 4.75 mm, radius 0.51 mm, 8 holes per frame, inner hole edges 25.4 mm apart. At the top the film name, at the bottom frame number, "▸nA" and edge code. Orange mask. |
| 35 mm slide | as above | 36 × 24 | black, yellowish lettering |
| 35 mm B/W | as above | 36 × 24 | black (inverted scan), gray lettering |
| Image over perforation | 35 × photo length | whole film | no border: film without a film gate (for example in a medium-format back), exposed from edge to edge. KS perforation as above, lies in the image. Lettering as above. |
| Slide mount | 50 × 50 | 34 × 23 | plastic, film name and number at the bottom |
| Lantern slide | 82.55 × 82.55 (3¼ × 3¼ inch) or 101.6 × 82.55 (4 × 3¼ inch) | format of the photo, at most 64.55 × 64.55 or 83.6 × 64.55 | whole photo, black paper mask, binding tape 5 mm, no lettering |
| 120 · 6×6 / 6×7 | (56 or 70 + 4) × 61 | 56 × 56 / 70 × 56 | border 2.5 mm, no perforation, color by film type |
| Instant photo | 92 × 96 | 80 × 80 | almost even border, at the bottom at most 1.67 times as wide as at the top |
| Instant photo mini | 58 × 77 | 48 × 64 | portrait |
| Instant photo wide | 106 × 77 | 96 × 64 | |
| Sheet film 4×5 | 100 × 125 | 94 × 119 | notches V, U and square at the top right, color by film type |

- **Sources:**
  - Dimensions: ISO 1007 / SMPTE 139 (perforation), Wikipedia (120 film, DX code).
  - Instant photo: The dimensions are own proportions (since 23.11.2026). They are not dimensions of commercially available cards.
  - Empirical values from forums: notches on sheet film, spacing between the frames.
- **Image over perforation (docs/50 #46):**
  - The strip is 35 mm wide and as long as the photo (3:2 → 52.5 mm, 11 holes per edge). So the output has the format of the photo, without a crop.
  - A hole lets all light through. In the positive of a negative (color and B/W) it is therefore black, on a slide it is light. The color follows the film type. The holes are opaque.
  - The edge lettering is exposed on the film, so it adds light to the image and stays light.
  - "Image to the edge" has no meaning here: the switch is hidden, both values give the same image.
- **Lantern slide (docs/50 #47, 13.12.2026):**
  - The photo is never cropped to another format. The opening of the mask has the aspect ratio of the photo and is as large as the plate allows with 9 mm of mask at the edge. The paper mask takes the rest of the plate. Only the rounding of the opening covers the tips of the four corners.
  - The app selects the plate whose largest opening is closer to the aspect ratio of the photo: the square plate up to about 1.14 : 1, otherwise the 3¼ × 4 inch plate, turned with the photo.
  - Mask width (9 mm), rounding (0.15 of half the short side of the opening), tape width (5 mm), tones (linear 0.012 and 0.035) and the tape with fibres and a hand-laid edge are the defaults of the module `lantern_slide`. The sources of the formats and the construction are in its README; widths, rounding and tones are own choices.
  - The module stays: it shows the slide in the viewfinder, but its mask covers the outer part of the photo.
  - "Image to the edge" has no meaning here, because mask and tape are opaque: the switch is hidden, both values give the same image.
- **Edge code:** It is only drawn in the style of the DX code, with clock and data track. The app generates the bars from the film name. It is not a real DX code.
- **Orientation:**
  - A photo in the other orientation rotates the whole border. With a portrait 35 mm frame, the film then runs vertically.
  - The square instant photo always stays portrait.
  - If the aspect ratio of the photo does not match the window, the app crops it in the center. "Image over perforation" and "Lantern slide" take the format of the photo, without a crop.
- **Suggestion:** The border type follows the film type in the pack: `reversal` → slide, `bw` → B/W, otherwise negative.

## 3. Implementation

- `core/media/FilmBorderLayout.kt` contains the pure geometry in mm (JVM test).
- `core/media/FilmBorders.kt` draws with Canvas. The scale follows the photo. The long side has a limit of 6000 px.
- `DevelopService.borderPreview` creates the preview with long side 900, `shareWithBorder` the full-size copy as JPEG in the cache.
- `feature/gallery/BorderSheet.kt` is the selection sheet.

## 4. Tests

- `FilmBorderLayoutTest` (JVM) checks:
  - Window sizes.
  - That everything lies within the area.
  - The perforation like KS.
  - That the bottom border of the instant photo is less than double the top one.
  - The rotation.
  - The suggestion by film type.
  - That the lantern slide shows the whole photo in six formats, portrait and landscape.
- `FilmBorderRenderTest` (device) draws all types from the newest developed photo into `files/borders`.
  - Start it only with `am instrument`. Do not use `connectedAndroidTest`, because it uninstalls the app.
  - **Open:** The visual check on the Pixel is still pending. After the loss of the app data on 7.11.2026, no developed photo was available.
