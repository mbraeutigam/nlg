# Module "lith": Lith print

Lith print: a heavily exposed print developed in a dilute hydroquinone (lith) developer with little sulfite. Development
is infectious: once it starts at a place it accelerates, so the shadows become very dense and hard while the highlights
stay soft, low in contrast and warm (fine colloidal silver, peach to salmon). Hook `print.color`, order 400, on the
output (linear sRGB).

- Y = luminance of the output, density D = −log10(Y).
- Infectious development: D' = g·D + k·max(D, 0)² with g = 1 − 0.25·contrast and k = 0.6·contrast. The quadratic
  term makes the shadows dense and hard; g < 1 lowers the contrast of the highlights. contrast 0 keeps the tones.
- Monochrome output 10^−D', tinted from peach (1.18, 0.95, 0.84) in the highlights to brownish black (1.10, 0.98, 0.90)
  in the shadows (weight 1 − smoothstep(0.2, 1.6, D')), mixed with `warmth`. Both tints have luminance ≈ 1.
- The result is mixed with `amount`. Deterministic, exact parity.

| Control | Default | Meaning |
|---|---|---|
| `lith.amount` | 0 | Share of the lith print (0 = off) |
| `lith.contrast` | 1 | Infectious development: hard shadows, soft highlights (0 … 2) |
| `lith.warmth` | 0.7 | Peach highlights and brown shadows (0 = neutral) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_lith.py`, parity case `lith`.

## Source and License

Infectious development of hydroquinone developers with low sulfite and the warm color of fine silver, as described in the
general literature on photographic chemistry and darkroom practice (e.g. C. E. K. Mees and T. H. James, The Theory of the
Photographic Process). The density curve and the tints are an own analytic model, no measured data. Own implementation
based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the
project's own code and is under the repository's license.
