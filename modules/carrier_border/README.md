# Module "carrier_border": Filed negative carrier (Gefeilter Negativhalter)

A filed negative carrier: the photographer files the window of the enlarger's negative carrier larger than the frame.
Around the image the clear film between the frames gets light, so it prints black, and the print gets a black border:
on the inside the straight edge of the camera's film gate, on the outside the rough edge of the filed metal. Outside
that edge the easel covered the paper, which stays white. The black border showed that the picture was printed full
frame, without cropping. Hook `aging.color`, order 90 (before `aging` 100, so a yellowed or faded print yellows and
fades the border as well).

- Geometry: q = position in µm on the film from the centre of the image crop (35 mm scale, `frame.geo`; crop fractions
  `frame_w`, `frame_h`, swapped when the scene and the output are oriented differently, as in `projector`).
  e = distance from the edge of the crop inwards. W = `width_mm`.
- Edge of the film gate at e = W (straight). Filed edge at e_f = W · (0.35 + 0.3 · r · (2 n₁ − 1)) + 0.12 · W · r ·
  (2 n₂ − 1): value noise n₁ on 2 mm (the line of the file wanders) and n₂ on 0.25 mm (single file marks),
  r = `rough`. At r = 0 the filed edge is straight at 0.35 W.
- Between e_f and W: black, the clear film base printed to the maximum density of a glossy paper (D 1.9, linear 0.0126).
  Outside e_f: paper white 0.88. Edges smoothed over ± 0.7 px (no aliasing, exact parity).
- Mixed with `amount`.
- The border covers the outer W of the image crop: a module on the output cannot shrink the image (a real print with a
  filed carrier shows the whole frame plus the border).
- Deterministic (integer hash lowbias32 of the core value noise), exact parity.

| Control | Default | Meaning |
|---|---|---|
| `carrier_border.amount` | 0 | Coverage of the border (0 = off) |
| `carrier_border.width_mm` | 1.2 | Width of the border from the edge of the crop inwards, 0.3 … 3 mm on the film |
| `carrier_border.rough` | 0.5 | Irregularity of the filed edge (0 = straight) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_carrier_border.py`, parity cases `carrier_border` (with a crop) and `carrier_border_straight`.
- Limits: black and paper white are fixed values, not the density range of the chosen output (on a slide output the
  border is drawn the same way); no rounded corners of the film gate, no edge lettering or frame numbers of the film.

## Source and License

Filed-out negative carrier and full-frame printing with a black border: public-domain darkroom practice of the 20th
century, described in general photographic literature. Densities of a glossy print: textbook knowledge of
sensitometry. The shape of the edge and the values are own choices, no measured data, no scanned edges. Integer hash
lowbias32 (Chris Wellons, hash-prospector, Unlicense), as in the core. Own implementation based on general expertise.
Method implemented independently, no code or text taken over. The code of the module is the project's own code and is
under the repository's license.
