# Module "posterize": Tone separation (Tontrennung)

Tone separation (isohelie, posterisation) in the darkroom: the negative is contact-copied several times onto line film,
a lith film of very high contrast that knows only clear and black. Each copy gets another exposure, so each one cuts
the tone scale of the image at another threshold. The separations are printed one after the other in register onto the
same paper: where all of them are black the paper stays white, where all are clear it gets the full exposure. The print
has n flat tones with n − 1 separations; with two tones it is a pure line print. Hook `print.color`, order 410 (after
`lith` 400, before `two_color` 430), on the output (linear sRGB).

- Density of the positive per channel: x = max(−log10 c, 0). A colour output has three records (red, green, blue);
  each one is separated on its own, as in the printing of posters from tone-separated colour separations. A
  black-and-white output has three equal records and gives flat greys.
- Separation k (k = 0 … n − 2) has its threshold at t_k = x0 + (k + 1) · (x1 − x0) / n with x0 = 0.15 and x1 = 1.35.
  The middle grey (x = 0.74) is the edge of the pure line print (n = 2). Its characteristic curve is a steep sigmoid in
  density, s_k = 1 / (1 + exp(−(x − t_k) / σ)): line film has a gamma of about 10 and more, a finite slope that a
  developer and the spread of the light in the contact copy soften (`soft`).
- Print density D = L · Σ s_k, L = 1.8 / (n − 1): equal density steps from paper white (D = 0) to the darkest tone
  (D = 1.8, a glossy print). Print = 10^−D, mixed with `amount`.
- σ = 0.06 + 0.2 · soft · L (in density). The curve is continuous and never steeper than σ = 0.06, so lab and engine
  agree exactly (a hard threshold would flip single pixels between the two).
- Deterministic, exact parity.

| Control | Default | Meaning |
|---|---|---|
| `posterize.amount` | 0 | Share of the tone separation (0 = off) |
| `posterize.tones` | 3 | Number of flat tones, 2 … 4 (rounded to a whole number; 2 = pure line film) |
| `posterize.soft` | 0.3 | Width of the transitions (0 = hard edge of the line film) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_posterize.py`, parity cases `posterize`, `posterize_line` (two tones, hard edge) and `posterize_four`.
- Limits: the separations are in perfect register (no shift between the copies), no grain of the line film, no
  fringes from the spread of light. The thresholds are fixed in density; the exposure of the film (`core.ev`) moves
  the image across them.

## Source and License

Tone separation with line film (isohelie, posterisation): public-domain darkroom technique of the 20th century, as
described in general photographic textbooks. Characteristic curve of a high-contrast film as a steep S-curve in
density: textbook knowledge of sensitometry (Hurter and Driffield, 1890). The thresholds, the density range and the
softness are own choices, no measured data. Own implementation based on general expertise. Method implemented
independently, no code or text taken over. The code of the module is the project's own code and is under the
repository's license.
