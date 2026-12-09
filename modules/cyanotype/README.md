# Module "cyanotype": Cyanotype

Cyanotype (iron blueprint): paper coated with ferric ammonium citrate and potassium ferricyanide is contact-printed
under a negative. Where light reaches it, the iron is reduced and forms insoluble Prussian blue; the unexposed salts
wash out and leave paper white. The result is a monochrome print in a cyan-blue with a long, soft tone scale and a
limited maximum density. Hook `print.color`, order 450 (after `lith` 400, before `autochrome` 500), on the output
(linear sRGB), so the image becomes a blue print of the developed scene.

- Y = luminance of the output, x = max(−log10 Y, 0): the density of the positive that the print reproduces.
- Contact-print curve with a shoulder: s = 1 − exp(−k · x), k = contrast / 1.4. s is the fraction of the Prussian blue
  at Dmax; for contrast 1 the print follows the density of the positive in the highlights and saturates in the
  shadows (s ≈ 0.94 at Y = 10⁻⁴). White and brighter stay bare paper.
- Color by Beer-Lambert per channel: print = paper · (blue / paper)^s. The ratio of the channel densities stays the
  same, so the hue stays in the cyan-blue (about 205° … 226° HSV) and the saturation falls toward the paper.
- Tea toning (`tea`): paper and Dmax color mix toward a cream paper and a purple-brown black (tannin toning).
- The result is mixed with `amount`. Only the luminance of the input counts. Deterministic, exact parity.

Colors (linear sRGB, own choices from the general appearance of such prints, no measured or manufacturer data):

| Color | Linear sRGB | Note |
|---|---|---|
| Paper white | 0.94, 0.93, 0.89 | slightly warm |
| Prussian blue at Dmax | 0.007, 0.038, 0.141 | sRGB ≈ (20, 55, 105), luminance density ≈ 1.38 over the paper |
| Tea-toned paper | 0.85, 0.76, 0.58 | cream |
| Tea-toned Dmax | 0.045, 0.028, 0.042 | purple-brown black |

| Control | Default | Meaning |
|---|---|---|
| `cyanotype.amount` | 0 | Share of the cyanotype (0 = off) |
| `cyanotype.contrast` | 1 | Slope of the print curve (0.5 … 2) |
| `cyanotype.tea` | 0 | Tea toning: purple-brown image, cream paper (0 … 1) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_cyanotype.py`, parity cases `cyanotype` and `cyanotype_tea` on the color chart.
- Limits: no paper or brush texture at the coated edge, no bleeding of the blue. The curve and the colors are an own
  analytic model; real prints vary with paper, coating and exposure.

## Source and License

Cyanotype process of Sir John Herschel, "On the action of the rays of the solar spectrum on vegetable colours, and on
some new photographic processes", Phil. Trans. R. Soc. 132 (1842); public-domain history and chemistry of photography.
Beer-Lambert law (absorbance proportional to the amount of pigment), textbook knowledge. The print curve and the colors
are an own analytic model, no measured data. Own implementation based on general expertise. Method implemented
independently, no code or text taken over. The code of the module is the project's own code and is under the
repository's license.
