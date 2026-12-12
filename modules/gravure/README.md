# Module "gravure": Photogravure (Heliogravüre), collotype and rotogravure

Three photomechanical printing processes with ink, from the fine art print to the magazine. Hook `print.color`, order
470 (after `gum_print` 460, before `daguerreotype` 480).

- **Photogravure (`kind` 0):** a copper plate is dusted with resin (aquatint grain) and etched through a gelatin
  relief exposed under a positive. Ink sits in the etched wells between the resin particles and is printed on soft,
  damp paper in a press. A long tonal scale with deep, velvety shadows, a fine irregular grain and the plate mark: the
  edge of the plate is pressed into the paper.
- **Collotype (`kind` 1, docs/50 §11 #28):** a glass plate with dichromated gelatin. On drying the gelatin
  reticulates into a fine network of wrinkles that takes the greasy ink in proportion to the exposure. Continuous tone
  with a soft, worm-like grain (postcards around 1900).
- **Rotogravure (`kind` 2, docs/50 §11 #29):** gravure on a cylinder for magazines of the 1930s. A square cross-line
  screen divides the image into cells of equal size and variable depth; the walls between the cells carry the doctor
  blade. In the highlights the walls show as a fine white grid, in the shadows the ink flows over them. Often printed
  in sepia or green.

## Method

1. Luminance density of the output x = max(−log10 Y, 0). Ink density with a soft shoulder
   D = Dmax · tanh(x / Dmax): slope 1 in the highlights, the shadows run softly but early into Dmax (deep,
   velvety shadows).
2. Dmax of the process at a grain of 20 µm: 1.9 (photogravure), 1.6 (collotype), 1.7 (rotogravure), scaled with the
   grain size g: Dmax · (1 − exp(−g / 10 µm)) / (1 − exp(−2)). The wells are etched about as deep as they are wide, so a
   coarser grain holds a thicker ink film (0.73 … 1.13 × the value at 20 µm).
3. Grain in cells of `grain_um` µm on the film (35 mm scale; on a print 7 times the frame 70 … 280 µm, a coarse
   aquatint), amplitude A = 0.6 · smoothstep(0.75, 2, cell in px): finer cells than about one pixel average out.
   - photogravure: D · (1 + A (1 − 2n)), n = value noise of the core (the resin particles keep the copper free);
   - collotype, cells 0.6 · `grain_um`: D · (1 + 1.4 A (0.357 − |2n − 1|)), ink on the ridges of the network (0.357 is
     the mean of |2n − 1|, so the mean tone stays);
   - rotogravure: square cells at 45°, walls of 0.24 cell width (anti-aliased over 1 px) carry the ink factor
     mix(1, (D / Dmax)², A): bare in the highlights, filled in the shadows.
4. Plate mark (`plate_mark` m): the plate edge lies 1.5 mm · m (on the film) inside the edge of the frame. Outside it
   the paper is bare; inside it gets a plate tone of density 0.05 m (ink left by wiping the plate); at the edge a
   shadow line of density 0.3 m, exp(−(d / w)²) with w = max(60 µm, 1 px).
5. Ink by Beer–Lambert: o = paper · 10^(−D_total · s), s = relative ink density per channel, scaled to luminance
   weight 1. Result mixed with `amount`.

Ink colours s (red, green, blue), cool and warm end mixed with `warmth`: photogravure (1.02, 1.0, 0.98) neutral black
to (0.82, 1.0, 1.25) brown-black; collotype (1, 1, 1) to (0.75, 1.0, 1.40) sepia; rotogravure (1.25, 0.90, 1.15) green
to (0.70, 1.0, 1.45) sepia. A warm ink absorbs more blue than red. Paper 0.88, 0.86, 0.80 (soft printing paper without
optical brightener). Own choices, no measured or manufacturer data.

| Control | Default | Meaning |
|---|---|---|
| `gravure.amount` | 0 | Share of the print (0 = off) |
| `gravure.kind` | 0 | 0 photogravure, 1 collotype, 2 rotogravure (rounded) |
| `gravure.grain_um` | 20 | Grain size in µm on the film; also the depth of the shadows |
| `gravure.warmth` | 0.5 | Colour of the ink, cool (black, green) to warm (brown-black, sepia) |
| `gravure.plate_mark` | 0.5 | Width of the paper margin, plate tone and shadow line of the plate edge |

- Viewfinder: same computation (`viewfinder: same`); the grain fades with the pixel size.
- Tests: `test_gravure.py`, exact parity cases `gravure`, `gravure_grain` (8 µm per pixel, narrow plate margin), `gravure_collotype` and
  `gravure_roto` (10 µm per pixel, crop 0.8 × 1).
- Limits: no relief of the plate mark (only the shadow line), no wiping marks; the grain amplitude does not depend on
  the tone.

## Source and License

Photogravure, aquatint, collotype and rotogravure (etching of the wells, reticulation of dichromated gelatin, cell
screen and doctor blade, plate mark): textbook knowledge of printing technology and printmaking. Beer–Lambert law:
general physics. Integer hash lowbias32 (Chris Wellons, hash-prospector, Unlicense) through `value_noise` of the core.
Ink and paper colours are own choices. Own implementation based on general expertise. Method implemented
independently, no code or text taken over. The code of the module is the project's own code and is under the
repository's license.
