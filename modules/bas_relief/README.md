# Module "bas_relief": Bas-relief (Bas-Relief)

Bas-relief in the darkroom: a contact positive of the negative is made on black-and-white film, laid onto the negative
emulsion to emulsion and shifted a little against it; the sandwich is printed. Where the image is even, the density of
the positive cancels that of the negative and the print gets a flat middle tone. At every edge the shift leaves a
strip where the negative is dense and the positive clear (light line) and a strip with the opposite (dark line): the
picture looks like a relief lit from the side. Hook `scene.light`, order 50 (after `prism` 40, before `misregister`
100).

- Sandwich: the print of the sandwich equals the light of the negative times the transmission of the positive. The
  positive of contrast w (relative to the negative) at the shifted place p + d transmits ∝ Y(p + d)^−w, so
  xyz' = xyz · ((M + ε) / (Y(p + d) + ε))^w with M = 0.18 (middle grey of the scene light, white Y = 1).
- w = `amount`: 1 = positive and negative of equal contrast (relief only, even areas at middle grey), below 1 the image
  stays partly visible (the positive was developed softer). 0 = off.
- ε = 0.01: toe of the positive, it cannot become clearer than its base (no division by dark parts of the scene).
- The positive is a black-and-white film (luminance Y), so the colours of a colour negative stay; on black-and-white
  film the relief is grey.
- d: `shift_mm` in mm on the film (35 mm scale, long side 36 mm) in the direction `angle` (0 = right, 90 = down). The
  default 225° reads the positive up and to the left: light edges on the upper left, dark on the lower right, which the
  eye sees as a raised relief lit from the upper left.
- Order 50: the later lens modules (misregister, fringes, ghosts, coma, anamorphic streaks, distortion) act on the relief
  image, as they would on a real print of the sandwich photographed through that lens. The positive is read from the
  scene before the hooks (`scene_xyz`); haze, ground fog, motion blur, zoom burst and prism (orders 10 to 40) are not in
  it.
- Deterministic, exact parity.

| Control | Default | Meaning |
|---|---|---|
| `bas_relief.amount` | 0 | Contrast of the positive against the negative (0 = off, 1 = relief only) |
| `bas_relief.shift_mm` | 0.15 | Offset of negative and positive on the film, 0 … 0.6 mm (35 mm scale) |
| `bas_relief.angle` | 225 | Direction of the offset in degrees |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_bas_relief.py`, parity cases `bas_relief` and `bas_relief_soft` (with an image crop).
- Limits: no spread of the light between the two films (the edges are as sharp as the scene), no grain of the positive.

## Source and License

Bas-relief (sandwich of negative and positive out of register): public-domain darkroom technique, described in general
photographic textbooks of the 20th century. Transmission of a film as a power of the exposure (gamma), Beer-Lambert
for the stacked films: textbook knowledge of sensitometry. The middle grey, the toe and the ranges are own choices, no
measured data. Own implementation based on general expertise. Method implemented independently, no code or text taken
over. The code of the module is the project's own code and is under the repository's license.
