# Module "gum_print": Gum print (Gummidruck)

Two painterly pigment processes of the pictorialists. Hook `print.color`, order 460 (after `alt_print` 440 and
`cyanotype` 450, before `gravure` 470).

- **Gum bichromate (`kind` 0):** pigment in gum arabic with a dichromate is coated on paper and exposed under the
  negative. Light hardens the gum; the unhardened gum is washed off in water. One coat holds only a short tonal range,
  so the printer coats, exposes and develops 1 to 3 times, each coat for another part of the scale. The gum washes off
  unevenly: brush marks of the coating and coarse, ragged edges at the tonal steps.
- **Bromoil (`kind` 1, docs/50 §11 #24):** a silver bromide print is bleached in a tanning bleach. The gelatin hardens
  where the silver was and then takes greasy ink, while the swollen gelatin of the highlights repels it. The ink is
  dabbed on with a brush: one soft, continuous ink layer with a visible ink grain.

## Method

1. Lightness of the output: Y = luminance (linear sRGB), v = L*/100 = 1.16 · Y^(1/3) − 0.16.
2. Brush noise in stroke coordinates (rotated by `angle_deg`, µm on the film = pixel centre × µm per pixel):
   - strokes s = value_noise(along / 6 mm, across / 0.6 mm) − 0.5, own stream per coat;
   - bristle streaks b = value_noise(along / 2 mm, across / 0.12 mm) − 0.5, faded out below ~2 px per streak
     (smoothstep(1.5, 3, 120 µm / µm per px)).
3. Gum bichromate, n = round(c) coats, c = `coats`: coat k = 0 … n − 1 carries pigment where
   v + 0.25 · `brush` · s < t_k = 1 − (k + 1) / (c + 1), soft step of half width 0.5 / (c + 1). The noise moves the
   edge: the gum washes off unevenly. The steps follow the unrounded c, so a fractional value moves them smoothly.
4. Bromoil: one layer, tone a = clamp(1 − v + 0.25 · `brush` · s, 0, 1). Ink grain: tone = clamp(a · (1 + 0.4 (2g − 1)), 0, 1)
   with the value noise g of 40 µm cells on the film (stag-foot brush dabbing ink on the swollen gelatin), faded in
   from 1 … 2 px per cell (smaller pixels show the grain, the viewfinder shows the tone only).
5. Pigment by Beer–Lambert on the paper: o = paper · Π T_k^(tone_k · layer_k), layer_k = max(1 + `brush` ·
   (0.6 s + 0.5 b), 0): the layer is thicker or thinner along the strokes.
6. Result mixed with `amount`.

Pigment transmission T_k: HSL with the hue `pigment` and a saturation and lightness by rank (1 coat: 0.55 / 0.25;
2 coats: 0.60 / 0.50, 0.50 / 0.36; 3 coats: 0.60 / 0.60, 0.50 / 0.46, 0.40 / 0.38; bromoil ink 0.35 / 0.12), sRGB
decoded to linear. The first coat is the lightest and covers the largest area; the later coats deepen the shadows.
Paper 0.86, 0.85, 0.80 (watercolour paper without optical brightener). Own choices, no measured or manufacturer data.

| Control | Default | Meaning |
|---|---|---|
| `gum_print.amount` | 0 | Share of the print (0 = off) |
| `gum_print.kind` | 0 | 0 gum bichromate, 1 bromoil (above 0.5) |
| `gum_print.coats` | 2 | Number of coats 1 … 3 (gum bichromate only; rounded, the steps follow the exact value) |
| `gum_print.pigment` | 20 | Hue of the pigment (20 ≈ burnt sienna) |
| `gum_print.brush` | 0.5 | Strength of the brush marks and the ragged edges |
| `gum_print.angle_deg` | 30 | Direction of the brush strokes |

- Viewfinder: same computation (`viewfinder: same`). Bristle streaks and ink grain fade out with the pixel size.
- Tests: `test_gum_print.py`, exact parity cases `gum_print`, `gum_print_bromoil` and `gum_print_three`.
- Limits: the coats are separated by the lightness of the output, not by separate exposures through the negative.
  No relief of the gum layer.

## Source and License

Gum bichromate and bromoil (dichromated colloids hardened by light, washing-off development, multiple coats; tanning
bleach and inking of bromoil): textbook knowledge of historic photographic processes. CIE L* (CIE 15, colorimetry):
public standard formula. HSL to RGB: general knowledge. Integer hash lowbias32 (Chris Wellons, hash-prospector,
Unlicense) through `value_noise` of the core. Pigment and paper colours are own choices. Own implementation based on
general expertise. Method implemented independently, no code or text taken over. The code of the module is the
project's own code and is under the repository's license.
