# Module "image_transfer": Instant image transfer (Sofortbild-Transfer)

A peel-apart instant film is opened too early and its negative is rolled onto damp watercolour paper instead of the
instant positive. The dyes that are still on their way move into the paper: soft, muted colours that run into each
other, and pale patches where the negative had no contact. Hooks `scene.light` (order 930) and `aging.color` (order
510, after `instant_chem` 500, before `scanner` 620).

- Bleeding: in the damp paper the dyes spread sideways along the fibres. Every dye point becomes a small spot, so the
  image is the average around each point. A hook of `aging.color` sees one point only; `scene.light` averages the scene
  on the point and 12 points of the disk with the radius R = 0.6 mm · `bleed` on the film (35 mm scale; two rings of 6,
  radius and angle varied per pixel by the integer R2 dither, so the edge of the spot is as uneven as the fibres) and
  hands on the ratio ρ per channel. The share w = 0.7 · `bleed` of the dye spreads: c' = c · (1 − w + w · ρ). This takes the
  slope between scene and print as 1 (as in `opalotype` and `screen_print`).
- Transfer rate: part of the dye has already gone or stays in the negative, so the densities reach 0.78 (cyan), 0.74
  (magenta) and 0.60 (yellow) of the original. Blacks stay open and shadows turn cool.
- Fibres: the dye load varies by ± 20 % on 120 µm (value noise), less in large pixels.
- Bare patches: the rough paper and the roller give uneven contact n = 0.65 · value noise on 1.8 mm + 0.35 · value noise
  on 220 µm. No dye arrives where n lies above 1 − 0.6 · `dropout`; the fine octave makes the patches ragged.
- Print = paper (0.90, 0.88, 0.82) · 10^−D (Beer-Lambert).
- Why not a kind of `instant_chem`: that module shows faults of the reagent inside an instant picture (front, roller
  bands, cast); here the dyes move into another paper, with different physics and controls.
- Deterministic (integer hash), exact parity.

| Control | Default | Meaning |
|---|---|---|
| `image_transfer.amount` | 0 | Share of the transfer (0 = off) |
| `image_transfer.bleed` | 0.5 | How far the dyes spread (0 = sharp) |
| `image_transfer.dropout` | 0.3 | Share of bare patches (0 = none) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_image_transfer.py`, parity cases `image_transfer` and `image_transfer_strong`.
- Limits: no torn or irregular image border (module `carrier_border`), no relief of the paper (module `paper_texture`,
  kind watercolour paper). The process reverses the image left to right; the app does not (a mirrored image must be an
  output orientation, not a module).

## Source and License

Image transfer with peel-apart instant film onto watercolour paper: general knowledge of alternative photographic
techniques since the 1960s. Sideways diffusion of dyes in a fibre layer and Beer-Lambert: textbook physics. Transfer
rates, radii, patch sizes and the paper colour are own choices, no measured data. Own implementation based on general
expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own
code and is under the repository's license.
