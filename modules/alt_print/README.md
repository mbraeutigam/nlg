# Module "alt_print": Alternative print (Edeldruck)

Noble-metal and iron-silver prints. Paper is coated with a light-sensitive iron(III) salt (ferric oxalate or ferric
ammonium citrate) and a metal salt and contact-printed under a negative. Light reduces the iron(III) to iron(II), and
the iron(II) reduces the metal salt to metal: platinum, palladium, gold or silver. The metal sits in the paper fibres,
not in a gelatin layer. Result: a very long tonal scale with a soft shoulder, a low maximum density (about 1.3 to 1.7)
and a matte surface. Hook `print.color`, order 440 (after `lith` 400, before `cyanotype` 450), on the output (linear
sRGB), so the image becomes a monochrome print of the developed scene.

- Y = luminance of the output, x = max(−log10 Y, 0): the density of the positive that the print reproduces.
- Contact-print curve with a soft shoulder: s = 1 − exp(−k · x), k = contrast / Dmax. s is the fraction of the metal
  at Dmax. At contrast 1 the print density D = Dmax · s follows the density of the positive in the highlights (slope 1)
  and bends slowly toward Dmax in the shadows: middle grey prints at about 0.4 · Dmax, x = 2 at about 0.7 · Dmax and
  x = 3 at about 0.85 · Dmax. Every tone stays separated, which is the long scale of these prints.
- Color by Beer-Lambert per channel: print = paper · (metal / paper)^s. The ratio of the channel densities stays the
  same, so each process keeps its hue from the shadows to the highlights, and the saturation falls toward the paper.
- `kind` 0 … 7 selects the process. A fractional value mixes paper, log2(metal / paper) and Dmax of the two neighbouring
  processes linearly (the live controls are numbers, so there is no enum; integer values are the pure processes).
- The result is mixed with `amount`. Only the luminance of the input counts. Deterministic, exact parity.

## Processes and constants

Colors in linear sRGB, own choices from the general appearance of such prints (no measured or manufacturer data). The
color at Dmax follows from what the metal particles absorb:

| kind | Process | Paper white | Metal at Dmax | Dmax (luminance) | Why this color |
|---|---|---|---|---|---|
| 0 | platinum | 0.92, 0.90, 0.84 | 0.026, 0.028, 0.034 | 1.51 | Platinum black: relatively coarse particles absorb evenly over the spectrum, neutral to slightly cool black |
| 1 | palladium | 0.92, 0.90, 0.84 | 0.050, 0.034, 0.022 | 1.39 | Palladium absorbs more in the blue than in the red: warm brown-black |
| 2 | salt (salt print) | 0.92, 0.89, 0.81 | 0.085, 0.038, 0.022 | 1.28 | Printed-out silver in very fine particles absorbs blue and green strongly: red-brown, low Dmax on plain paper |
| 3 | vandyke (Van Dyke brown) | 0.91, 0.88, 0.80 | 0.040, 0.020, 0.010 | 1.57 | Silver from ferric ammonium citrate and silver nitrate, developed in the paper: dark brown |
| 4 | kallitype | 0.92, 0.90, 0.83 | 0.026, 0.017, 0.011 | 1.69 | Silver from ferric oxalate, developed like platinum: brown-black, denser than platinum |
| 5 | chrysotype | 0.92, 0.90, 0.85 | 0.070, 0.030, 0.085 | 1.33 | Colloidal gold absorbs green (surface plasmon of small gold particles near 520 to 530 nm): purple to magenta |
| 6 | albumen (albumen print, gold-toned) | 0.90, 0.85, 0.68 | 0.022, 0.011, 0.016 | 1.79 | Printed-out silver in a layer of egg white on the paper, toned with gold: the gold replaces part of the fine red-brown silver and turns it purple-brown. The silver lies in the glossy albumen layer and not in the fibres, so Dmax is higher than in the matte prints. The albumen yellows with age and light (the highlights of nearly all surviving prints are yellow) |
| 7 | lumen (lumen print) | 0.92, 0.91, 0.89 | 0.19, 0.07, 0.10 | 0.97 | A modern gelatin silver paper laid in the sun under objects or a negative and not developed: the light alone prints out silver in very small particles. Their surface plasmons absorb green most and then blue, so the image is pink in the light tones and plum (dark purple) in the shadows; the printed-out silver is thin, so Dmax is low |

- Paper: natural paper without optical brightener, slightly warm (blue lower than red); a little warmer for the salt
  print and Van Dyke, whose coating stains the paper slightly; clearly yellow for the aged albumen layer.
- The albumen print (docs/50 §11 #22) is a kind of this module and not a module of its own: like the salt print it is
  a printing-out silver paper with a contact-printed tone scale, only with a binder layer and gold toning. Its gloss is
  not simulated (no surface reflection), only the higher Dmax that it brings.
- The lumen print (docs/50 §11 #26) is a kind of this module for the same reason: it is printed-out silver like the salt
  print, only in the gelatin of a modern developing-out paper that is used without developer. Its colors depend on the
  paper and on whether the print is fixed; the table shows an unfixed print of a neutral paper. Beer-Lambert keeps the
  hue from the highlights to the shadows, so the peach tones of some papers (a hue shift with the growing particles)
  are not simulated.
- Dmax = −log10(Y_metal / Y_paper), computed from the table (test `test_dmax_low_and_paper_warm`).

| Control | Default | Meaning |
|---|---|---|
| `alt_print.amount` | 0 | Share of the alternative print (0 = off) |
| `alt_print.kind` | 0 | Process: 0 platinum, 1 palladium, 2 salt, 3 Van Dyke, 4 kallitype, 5 chrysotype, 6 albumen, 7 lumen |
| `alt_print.contrast` | 1 | Slope of the print curve (0.5 … 2) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_alt_print.py`, parity cases `alt_print` (platinum), `alt_print_chrysotype`, `alt_print_albumen` and
  `alt_print_lumen` on the color chart.
- Limits: no paper fibre texture, no brush marks of the coating, no bleeding at the edge. The curve and the colors are
  an own analytic model; real prints vary with paper, coating, humidity and development.

## Source and License

Platinum print (W. Willis, 1873), salt print (W. H. F. Talbot, 1839), chrysotype and the iron processes (Sir John
Herschel, Phil. Trans. R. Soc. 132, 1842), kallitype (W. W. J. Nicol, 1889), Van Dyke brown print (late 19th century),
albumen print (L.-D. Blanquart-Evrard, 1850), the lumen print (printing-out of
gelatin silver paper without developer, 20th-century darkroom practice) and gold toning of printed-out silver: public-domain history and chemistry
of photography. Light absorption of colloidal gold by surface plasmons (Mie theory, G. Mie, 1908), Beer-Lambert law:
textbook knowledge. The print curve and the colors are an own analytic model, no measured data. Own implementation based
on general expertise. Method implemented independently, no code or text taken over. The code of the module is the
project's own code and is under the repository's license.
