# Module "two_color": Two-colour film (Zweifarbenfilm)

Early subtractive color processes of the 1910s to 1930s recorded the scene on two black-and-white records only: one
through a red-orange filter and one through a blue-green filter (a beam splitter or two films face to face). Each record
was printed as a positive in a dye of the complementary color: the red record in a blue-green dye, the blue-green
record in a red-orange dye. With two dyes, blue and yellow cannot be reproduced: reds and skin go orange-pink, a blue
sky turns cyan-green, yellow and green look alike. Hook `print.color`, order 430 (before `alt_print` 440), on the output
(linear sRGB).

- Records: the output of the film is the positive of the three layer records (each output channel comes from one layer
  exposure). Red record r = c.r; blue-green record g = (1 − w) · c.g + w · c.b with w = 0.3, because the blue-green
  filter passes the green band and the blue-green end of the blue band.
- Print densities: D_ro = max(−log10 g + b, 0) for the red-orange dye and D_bg = max(−log10 r − b, 0) for the
  blue-green dye (positive of slope 1: the print keeps the tone scale of the film). b = 0.15 · balance shifts density
  from one dye to the other (warmer or cooler print).
- Print: Beer-Lambert per channel on a clear base, print = 10^(−D_ro · K_RO − D_bg · K_BG), mixed with `amount`.
- Deterministic, exact parity.

Why the records come from the output and not from the exposure (`exposure.sum`, log H per layer): the print needs the
middle grey of each record as its reference. A per-pixel `expose()` of grey contains the user EV as well, so EV would
cancel out of the print. The output already carries the tone of the film (push, contrast, output kind) and the
lateral chromatic aberration of each layer.

## Dyes

Absorption per channel (linear sRGB), own choices from the colors of the two dyes, no measured or manufacturer data:

| Dye | R | G | B | Why |
|---|---|---|---|---|
| red-orange (K_RO) | 0.05 | 0.80 | 0.90 | Transmits red and some orange, absorbs green and blue (broad absorption band of an organic dye) |
| blue-green (K_BG) | 0.95 | 0.20 | 0.10 | Absorbs red, a little of the green side, transmits blue-green |

K_RO + K_BG = 1 in every channel: the two dyes are complementary, so a gray scale prints neutral at balance 0.

| Control | Default | Meaning |
|---|---|---|
| `two_color.amount` | 0 | Share of the two-colour print (0 = off) |
| `two_color.balance` | 0 | −1 … 1: positive = more red-orange dye (warmer), negative = more blue-green dye (cooler) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_two_color.py`, parity cases `two_color` and `two_color_warm`.
- Limits: a black-and-white film or paper output gives gray records, so the print stays gray. No fringes from the
  parallax or registration of the two records, no grain of the records.

## Source and License

Two-color subtractive processes (two records, complementary dyes, missing blue and yellow): public-domain history of
color photography and cinematography, early 20th century; the patents of these processes have long expired, only the
physical principle is used. Beer-Lambert law: textbook knowledge. The dye absorptions are own choices, no measured
data. Own implementation based on general expertise. Method implemented independently, no code or text taken over.
The code of the module is the project's own code and is under the repository's license.
