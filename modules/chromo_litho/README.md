# Module "chromo_litho": Chromolithograph (Farblichtdruck)

Coloured picture postcards and travel views of the 1890s: a black-and-white negative was copied onto several litho
stones coated with asphalt (bitumen), which hardens in light. Each stone was retouched for one colour by hand, from
notes about the place, and printed in its own transparent ink. The result looks like a colour photograph, but the
colours are too even and too strong. Hook `print.color`, order 475 (after `gravure` 470, before `daguerreotype` 480).

- Key stone: the tones of the black-and-white negative, density x = −log10 Y of the output times the brown-black ink
  (0.82, 0.90, 1.02 per channel). Where the colour stones already darken the print, the retoucher clears the key
  stone: the luminance density of the inks (blue 0.42, red 0.53, yellow 0.11 at full coverage) is taken off the key, so
  the colours stay clean and the tones keep their place.
- Colour stones: the module has no notes of a retoucher, so the colours of the image stand in for them. Per channel the
  demand is e = max(log10(Y / c), 0): where red is weaker than grey the blue ink prints, where green is weaker the red
  ink, where blue is weaker the yellow ink. The coverage is 1 − exp(−`saturation` · e), full ink = 1.
- Few stones: each ink has `tones` stones, so its coverage comes in steps of 1 / `tones`. The asphalt layer breaks up in
  a fine grain; at the border of two steps the grain (value noise on 25 µm, one stream per ink) decides. The asphalt
  hardens over a small range of exposure, so there is a short ramp (30 % of a step) between two steps. In large pixels (viewfinder) the grain averages out: amplitude · min(1, 25 µm / µm per px).
- Inks: blue (1.05, 0.38, 0.06), red (0.05, 0.95, 0.50), yellow (0.01, 0.10, 1.05) as density per channel r, g, b at full
  coverage. They are transparent and lie on top of each other: print = paper (0.89, 0.86, 0.78) · 10^−(sum)
  (Beer-Lambert). Pigments of the time absorb widely outside their band (a blue with much green, a red with much blue),
  which makes the mixed colours slightly unreal.
- Why not a kind of `screen_print` or `posterize`: the screen print lays flat, opaque spot inks chosen by hue for steps
  of the luminance; here transparent inks follow the colour of the subject over a continuous key. `posterize` cuts all
  tones and has no inks.
- Deterministic (integer hash), exact parity.

| Control | Default | Meaning |
|---|---|---|
| `chromo_litho.amount` | 0 | Share of the print (0 = off) |
| `chromo_litho.tones` | 2 | Stones per colour ink, whole number 1 … 4 |
| `chromo_litho.saturation` | 2 | How strongly the colours are inked (0.5 … 4) |

- Viewfinder: same computation (`viewfinder: same`), without visible grain because of the pixel size.
- Tests: `test_chromo_litho.py`, parity cases `chromo_litho` and `chromo_litho_four`.
- Limits: a black-and-white image gets only the brown key stone; no register errors (module `misregister`).

## Source and License

Photolithography with light-sensitive asphalt (after J. N. Niépce, 1820s) and chromolithography from several stones (19th
century): general knowledge of the history of printing. Beer-Lambert for transparent ink layers: textbook colour
reproduction. Ink and paper colours, grain size and ranges are own choices, no measured data. Own implementation based
on general expertise. Method implemented independently, no code or text taken over. The code of the module is the
project's own code and is under the repository's license.
