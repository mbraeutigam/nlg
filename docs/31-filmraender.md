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
| Slide mount | 50 × 50 | 34 × 23 | plastic, film name and number at the bottom |
| 120 · 6×6 / 6×7 | (56 or 70 + 4) × 61 | 56 × 56 / 70 × 56 | border 2.5 mm, no perforation, color by film type |
| Instant photo | 92 × 96 | 80 × 80 | almost even border, at the bottom at most 1.67 times as wide as at the top |
| Instant photo mini | 58 × 77 | 48 × 64 | portrait |
| Instant photo wide | 106 × 77 | 96 × 64 | |
| Sheet film 4×5 | 100 × 125 | 94 × 119 | notches V, U and square at the top right, color by film type |

- **Sources:**
  - Dimensions: ISO 1007 / SMPTE 139 (perforation), Wikipedia (120 film, DX code).
  - Instant photo: The dimensions are own proportions (since 23.11.2026). They are not dimensions of commercially available cards.
  - Empirical values from forums: notches on sheet film, spacing between the frames.
- **Edge code:** It is only drawn in the style of the DX code, with clock and data track. The app generates the bars from the film name. It is not a real DX code.
- **Orientation:**
  - A photo in the other orientation rotates the whole border. With a portrait 35 mm frame, the film then runs vertically.
  - The square instant photo always stays portrait.
  - If the aspect ratio of the photo does not match the window, the app crops it in the center.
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
- `FilmBorderRenderTest` (device) draws all types from the newest developed photo into `files/borders`.
  - Start it only with `am instrument`. Do not use `connectedAndroidTest`, because it uninstalls the app.
  - **Open:** The visual check on the Pixel is still pending. After the loss of the app data on 7.11.2026, no developed photo was available.
