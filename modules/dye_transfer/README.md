# Module "dye_transfer": Dye transfer (Farbstoff-Umdruck)

Dye imbibition print: the picture is separated into a red, a green and a blue record. From each record a gelatin relief
(matrix) is made, thick where the record is dark. The matrices soak in acid dyes (cyan, magenta, yellow), take up dye in
proportion to their thickness and are rolled one after the other, in register, onto paper whose gelatin holds a mordant
that binds the dye. Known for pure, strong colours and deep blacks. Hook `print.color`, order 435 (after `two_color`
430, before `alt_print` 440).

- Records: density of the output per channel, x = −log10 c (linear sRGB, c ≥ 0.002: a separation negative records
  densities up to about 2.7).
- Matrix contrast: x' = 0.745 + `contrast` · (x − 0.745), around middle grey (Y 0.18). The contrast of the matrices is
  set freely in their development, so the shadows go deeper than on colour paper.
- Masked separations: the records are made with contrast masks that raise the differences between them,
  x'' = m + `saturation` · (x' − m) with the mean m of the three records. Dye densities are limited to 0 … 3.2.
- Dyes: each dye absorbs mainly its own band and a little of the neighbours (magenta some blue, cyan some green). The
  shares per channel sum to 1, so three equal dye amounts give a neutral grey. Print = paper (0.93, 0.93, 0.91) ·
  10^−D (Beer-Lambert).
- Why not a kind of `two_color`: that module is a film with two records and a balance between them and stands in the
  group "Film" of the look card. The dye transfer is a paper print of three records; its two controls (matrix contrast,
  separation gain) do not exist there and `balance` has no counterpart here.
- Deterministic, exact parity.

| Control | Default | Meaning |
|---|---|---|
| `dye_transfer.amount` | 0 | Share of the dye transfer (0 = off) |
| `dye_transfer.contrast` | 1.15 | Slope of the matrices around middle grey (0.8 … 1.6) |
| `dye_transfer.saturation` | 1.5 | Gain of the differences between the separations (1 … 2.5) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_dye_transfer.py`, parity cases `dye_transfer` and `dye_transfer_strong`.
- Limits: a black-and-white image stays black-and-white (only contrast and paper act); no register errors (module
  `misregister`), no spread of the dye in the paper.

## Source and License

Dye imbibition from gelatin relief matrices (E. Edwards 1875, hydrotype by C. Cros 1880; colour prints since the 1920s):
general knowledge of the history of photography. Beer-Lambert for dye layers and masking of separations: textbook
colour reproduction. Dye shares, paper white, limit and ranges are own choices, no measured data and no data sheets.
Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code
of the module is the project's own code and is under the repository's license.
