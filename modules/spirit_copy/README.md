# Module "spirit_copy": Spirit duplicator copy (Spiritusumdruck)

A copy from a spirit duplicator, as used in schools and offices until the 1980s. The master sheet carries a layer of
violet aniline dye on its back wherever the image is dark; for a photograph the master was made by thermal copying:
the dark parts of the original absorb infrared light, warm up and take the dye over from a dye sheet. In the
duplicator every copy sheet is moistened with spirit and pressed against the master; the spirit dissolves a little of
the dye, and the sheet takes it. The copy shows violet ink on a light ground with a faint violet tint. Every copy takes
dye from the master, so the copies get paler over the run; on each sheet the dye load falls from the leading edge to
the end, and uneven moistening leaves clouds. Hook `aging.color`, order 180 (after `photocopy` 170, before
`paper_texture` 200 and `dust` 300).

- x = max(−log10 Y, 0): density of the print (Y = luminance of the output).
- Thermal master: dye layer m = smoothstep(0.3, 1.2, x) (the warming needs a certain darkness and saturates), plus a
  tint of 0.015 that the spirit spreads over the whole sheet.
- Dye load of the copy: L = (1 − 0.75 · run) · (1 − 0.6 · fade · v) · (1 + 0.25 · (1 + run) · (2 n − 1)), v = position
  from the leading edge (top of the upright photo, 0) to the end of the sheet (its bottom, 1), n = value noise on 1.5 mm
  on the film (uneven moistening, stronger late in the run when the master is dry and patchy).
- Color by Beer-Lambert: copy = paper · (dye / paper)^(L · m), paper 0.86, 0.85, 0.80, full dye layer 0.20, 0.04, 0.45
  (methyl violet absorbs yellow-green near 580 to 590 nm: blue-violet). Own choices, no measured data.
- Mixed with `amount`. Positions on the film from `frame.geo`. Deterministic (integer hash lowbias32 of the core value
  noise), exact parity.

| Control | Default | Meaning |
|---|---|---|
| `spirit_copy.amount` | 0 | Share of the copy (0 = off) |
| `spirit_copy.run` | 0.3 | Place in the run (0 = first copy, 1 = end of the master): paler and cloudier |
| `spirit_copy.fade` | 0.5 | Loss of dye from the leading edge to the end of the sheet (0 = even) |

- The film pass runs on the unrotated image. The input `orientation` (EXIF code of the photo: 1, 3, 6, 8) gives the side
  where the sheet starts: v = y, 1 − y, x, 1 − x (x, y in the image, 0 … 1). At 1 the result is the same as
  before the input existed.
- Viewfinder: same computation (`viewfinder: same`). The viewfinder turns the camera image for the screen and mirrors the
  front camera; the engine turns the axis of the sheet with it (`out_to_in` of the module frame), so the sheet starts at
  the top of the upright photo for both cameras and every hold.
- Tests: `test_spirit_copy.py`, parity cases `spirit_copy`, `spirit_copy_late` and `spirit_copy_portrait`
  (orientation 6); engine test `viewfinder_spirit_copy_starts_at_the_top` (both cameras, EXIF 1, 3, 6, 8).
- Limits: the sheet always runs from the top to the bottom of the photo. No smell. No offset of a misfed sheet,
  no creases of the master.

## Source and License

Spirit duplicator (hectograph principle with spirit-soluble aniline dyes, early 20th century) and thermal copying of
masters (mid 20th century): public-domain history of reprography. Absorption of methyl violet and the Beer-Lambert law:
textbook knowledge. The constants are own choices, no measured data. Integer hash lowbias32 (Chris Wellons,
hash-prospector, Unlicense), as in the core. Own implementation based on general expertise. Method implemented
independently, no code or text taken over. The code of the module is the project's own code and is under the
repository's license.
