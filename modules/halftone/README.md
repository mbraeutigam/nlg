# Module "halftone": Halftone print (Rasterdruck)

A printing press can only print ink or no ink. Halftone printing makes grey and colour tones from small dots of
different size on a regular screen (amplitude modulation, clustered dots). Each ink has its own screen, rotated to a
fixed angle so that the screens do not beat into a coarse moiré; together they form the small rosettes of colour print.
The ink spreads into the paper and the dots grow (dot gain), and the plates are never in perfect register. Hook
`aging.color`, order 150: the print is made from the finished image, after `aging` (100) and before `paper_texture`
(200) and `dust` (300) (ink first, then the paper surface, then dust).

## Method

1. Kind (`kind` 0 … 5, rounded): screen, inks, paper and the typical ruling.
2. Cell size: the print is 7 times the film frame (35 mm: 252 mm long side, a magazine page). One screen cell on the
   film is 25.4 mm / lpi / 7 (150 lpi: 24.2 µm). `lpi` 0 takes the ruling of the kind, otherwise at least 40.
3. Ink area shares a per slot C, M, Y, K from the output c (linear sRGB) relative to the paper, r = clamp(c / paper):
   - magazine: CMY = 1 − r (ideal inks, Murray-Davies), grey component replacement k = 0.8 · min(CMY),
     CMY' = (CMY − k) / (1 − k) (multiplicative overprint model), K = k;
   - comic: CMY = 1 − r quantised into the flat tints 0, 25 %, 50 %, 100 % (soft steps of width 0.12, so the same tint
     fills a whole area), solid black (no screen) where min(CMY) > 0.8 … 0.9;
   - newspaper, mezzotint, line screen: one black ink, a = 1 − Y / Y_paper;
   - duotone: warm grey ink a = t^0.8 over the whole scale and black a = t^2.2 in the shadows, t = 1 − Y / Y_paper.
4. Dot gain: a' = a + g · 4a(1 − a) (largest at 50 %, the shape of mechanical dot gain). The ink spreads at the dot
   edge, so the gain grows with the edge length per area, i.e. with the ruling: g = dot_gain · lpi / lpi of the kind
   (at most 0.5).
5. Screen: the pixel centre is turned into screen cells, q = R(angle) · (px / cpx + offset), cpx = cell in pixels.
   - round dot (magazine, newspaper, duotone, comic): a black disc of area a around the cell centre for small a, a
     white disc of area 1 − a around the cell corner for large a, blended over a = 0.4 … 0.6 (the dots join near
     50 %, without a jump in the pattern);
   - line screen: a band of width a (or a white band of width 1 − a);
   - mezzotint: ink where a smooth random grain n (two octaves of the core value noise, integer hash) is below a
     threshold t(a); t from a logistic approximation of the distribution of n (σ = 0.155, measured), so the mean
     coverage follows a. This is a random contact screen, not a blue-noise mask and not error diffusion.
   The edge is anti-aliased with a ramp of 1.5 px; the cell size in pixels is known, so no `fwidth` is needed.
   The mezzotint threshold stops at a = 0.03 and 0.97 (steep logit), below and above the coverage fades linearly.
6. Overprint: transparent inks multiply, print = paper · Π (1 − k_i (1 − ink_i)), k_i = pixel coverage of ink i.
7. A screen finer than 3 px per cell cannot be shown (moiré, then only an average tone). It is enlarged to 3 px per
   cell, so the dots stay visible in the viewfinder and in small images (a 12 MP photo at 150 lpi has 2.7 px per
   cell). Result mixed with `amount`.

## Kinds and constants

| kind | Name | Inks (angle) | lpi | Paper (linear sRGB) |
|---|---|---|---|---|
| 0 | magazine (Illustrierte) | C 15°, M 75°, Y 0°, K 45° | 150 | 0.90, 0.90, 0.88 (coated) |
| 1 | newspaper (Zeitung) | K 45° | 85 | 0.80, 0.78, 0.70 (newsprint, grey-yellow) |
| 2 | duotone (Duplex) | warm grey 75°, K 45° | 133 | 0.90, 0.89, 0.85 |
| 3 | mezzotint | K, random grain | 120 | 0.88, 0.87, 0.83 |
| 4 | line screen (Linienraster) | K 45° | 65 | 0.88, 0.87, 0.83 |
| 5 | comic | C 15°, M 75°, Y 0° flat tints, K solid | 50 | 0.84, 0.80, 0.68 (newsprint) |

The angles are the classic screen angles of four-colour printing (yellow, the least visible ink, on the 0° screen that
would show most moiré; black on 45°, the angle the eye notices least). Ink densities of a full layer per channel
(linear sRGB R, G, B), reflectance = 10^−D. Own choices from the textbook description of process inks: each ink
absorbs its complementary band strongly and has unwanted absorptions in the other bands (cyan and magenta most):

| Ink | D_R | D_G | D_B |
|---|---|---|---|
| cyan | 1.40 | 0.40 | 0.15 |
| magenta | 0.12 | 1.30 | 0.50 |
| yellow | 0.03 | 0.10 | 1.00 |
| black (magazine, duotone) | 1.60 | 1.60 | 1.60 |
| black (newspaper; mezzotint and lines; comic) | 1.00; 1.40; 1.10 | | |
| warm grey (duotone) | 0.35 | 0.45 | 0.60 |

Register error: the ink screens are shifted by `register_um` (µm on the print) in a fixed direction per ink (C right,
M down, Y up-left; black is the reference).

| Control | Default | Meaning |
|---|---|---|
| `halftone.amount` | 0 | Share of the print (0 = off) |
| `halftone.kind` | 0 | 0 magazine … 5 comic (table above) |
| `halftone.lpi` | 0 | Screen ruling on the print, 40 … 200 lines per inch (0 = typical of the kind) |
| `halftone.dot_gain` | 0.15 | Growth of the dot area at 50 % |
| `halftone.register_um` | 40 | Offset of the ink screens in µm on the print |

- Viewfinder: same computation (`viewfinder: same`). Its pixels are larger, so the 3 px minimum of step 7 applies
  there: the screen looks coarser than in a large photo.
- Tests: `test_halftone.py`, exact parity cases `halftone` (magazine), `halftone_comic`, `halftone_mezzotint`,
  `halftone_lines`, all at the 3 px minimum (parity chart 454 px). Hard edges amplify the small input differences
  between GPU and lab: at 5 … 9 µm per pixel the dot edges gave local errors up to ΔE 10.
- Limits: the register error moves the screens (the dot pattern and the colour of the rosettes), not the image of the
  separations: a hook sees one image point only, so there are no colour fringes at the edges (the module
  `misregister` gives those). No ink trapping, no paper show-through. The screen does not rotate with the rotated
  viewfinder.

## Source and License

Halftone screening, screen angles, Murray-Davies tone, dot gain and grey component replacement: textbook knowledge of
printing technology (for example R. W. G. Hunt, "The Reproduction of Colour", 6th ed. 2004; J. A. C. Yule,
"Principles of Color Reproduction", 1967). Only the classic clustered-dot and line screens and a random contact screen
(mezzotint) are used; blue-noise masks and error diffusion are not used (patents on variants, docs/50 §5). Ink densities
and paper colours are own choices, no measured or manufacturer data. Integer hash lowbias32 (Chris Wellons,
hash-prospector, Unlicense) through `value_noise` of the core. Own implementation based on general expertise. Method
implemented independently, no code or text taken over. The code of the module is the project's own code and is under
the repository's license.
