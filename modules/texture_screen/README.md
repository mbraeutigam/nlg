# Module "texture_screen": Texture screen (Strukturraster)

Texture screens were thin films with a printed structure (canvas, linen, an etching) that lay in contact with the
paper, or in the negative carrier, during the enlargement. The structure takes away a little exposure where its threads
or lines are: on the paper those places print lighter, and the image carries the texture of a canvas or an etching in
its tones, strongest in the middle tones and shadows. Hook `print.ev` (EV onto the print, `film_out`), order 200 (after
`dodge` 100).

- Density structure t (mean about 0) at x, y in µm on the film (35 mm scale; the screen lies on the enlarged print, the
  scale follows the image). P = `pitch_mm`, s(v) = sin(π v), argument reduced with `fract` so lab and GPU agree.
- **canvas (kind 0):** plain weave. Thread profile w(v) = s(v)²; which thread lies on top changes from cell to cell like a
  checkerboard, o = ½ + ½ s(x/P) s(y/P) (smooth, no hard edge). The upper thread holds full weight, the lower one half:
  t = w(x/P) (½ + ½ o) + w(y/P) (1 − ½ o) − ¾.
- **linen (kind 1):** the same weave at 0.6 P with uneven threads: each thread is thicker or thinner along its length,
  weights 0.6 + 0.8 n with value noise n in cells of 1 × 6 threads (slubs of the yarn).
- **etching (kind 2):** two sets of lines at ±45°, u = (x ± y) / (√2 P) + ½ n with value noise n on 4 P (the lines run
  a little wavy, like lines drawn into the ground of an etching plate), t = s(u₁)⁴ + s(u₂)⁴ − ¾.
- A fractional `kind` mixes the two neighbouring structures (live controls are numbers).
- EV onto the print: ev − amount · att · t. amount 1 gives about ± 0.75 EV (a screen density of about ± 0.2). The mean
  of t is about 0: the printer compensates the exposure loss of the screen, so the mean brightness stays.
- att = smoothstep(1.5, 3, P / µm per pixel): below about 2 pixels per thread the structure is not resolved and averages
  to its mean (no aliasing in the viewfinder and in small previews).
- The gray reference of the strength (MOD-05) gets no structure. On slide and "Standard" outputs there is no print
  stage, so the hook does not act there (like `dodge`).
- Deterministic (integer hash lowbias32 of the core value noise), exact parity.

| Control | Default | Meaning |
|---|---|---|
| `texture_screen.amount` | 0 | Density of the structure (0 = off) |
| `texture_screen.kind` | 0 | 0 canvas, 1 linen, 2 etching |
| `texture_screen.pitch_mm` | 0.3 | Thread or line spacing in mm on the film, 0.1 … 1 |

- Viewfinder: same computation (`viewfinder: same`); at viewfinder resolution fine structures fade out (att).
- Tests: `test_texture_screen.py`, parity cases `texture_screen` (canvas), `texture_screen_linen` and
  `texture_screen_etching` (kind 1.6, a mix).
- Limits: the screen is in perfect contact (no blur of the structure), no relief of the paper surface (that is
  `paper_texture`).

## Source and License

Texture screens in contact printing and enlarging: public-domain darkroom technique of the 20th century, described in
general photographic textbooks. Plain weave structure: textbook knowledge of textiles. Exposure as the product of the
light and the transmission of the screen: textbook knowledge of sensitometry. The structures, the amplitude and the
scales are own analytic choices, no measured data, no scanned textures. Integer hash lowbias32 (Chris Wellons,
hash-prospector, Unlicense), as in the core. Own implementation based on general expertise. Method implemented
independently, no code or text taken over. The code of the module is the project's own code and is under the
repository's license.
