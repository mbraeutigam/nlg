# Module "photocopy": Photocopy (Fotokopie)

An electrostatic copy (xerography) of the print, as from an office copier. A photoconductor drum is charged evenly in
the dark and then exposed with the image of the original: where light from the light parts of the print falls on it,
the charge flows away; the dark parts leave the charge in place. Charged toner sticks to the charge that stays, is
transferred to plain paper and fused. A bias voltage on the developer keeps toner off the drum where only a little
charge is left, so light greys become white. The copy has hard contrast, white light tones, black shadows, uneven toner
grain and grey streaks along the feed direction where the drum is scratched or the cleaning blade is worn. Hook
`aging.color`, order 170 (after `screen_print` 160, before `paper_texture` 200 and `dust` 300: the copy paper can still
get a texture and dust).

- Y = luminance of the output = reflectance of the original.
- Photo-discharge: the charge that stays is V = exp(−6 Y) of the full charge (white paper Y = 0.88 leaves 0.5 %).
- Developer bias b = 0.15: toner mass m = max(V − b, 0) / (1 − b). Everything lighter than Y ≈ 0.32 stays white.
- Streaks along the feed direction (vertical in the image, constant in y): m += streaks · (0.15 · smoothstep(0.78, 0.92,
  n₁) + 0.03 · n₂), value noise n₁ on 150 µm (single scratches) and n₂ on 3 mm (broad, faint bands) across x.
- Toner coverage with grain: a = 1 − exp(−3 · contrast · m · (1 + g · (2 n₃ − 1))), value noise n₃ on 20 µm. A toner
  layer covers the paper like a random deposit (Poisson), so the coverage saturates. g = 0.5 · min(1, 20 µm / µm per
  pixel): in a large pixel the grains average out.
- Copy = paper 0.88 + (toner 0.025 − 0.88) · a, neutral; mixed with `amount`. Positions in µm on the film (35 mm scale,
  `frame.geo`).
- Deterministic (integer hash lowbias32 of the core value noise), exact parity.

| Control | Default | Meaning |
|---|---|---|
| `photocopy.amount` | 0 | Share of the copy (0 = off) |
| `photocopy.contrast` | 2 | Toner per charge, 1 … 4: higher gives harder copies with black midtones |
| `photocopy.streaks` | 0.3 | Strength of the drum streaks (0 = none) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_photocopy.py`, parity cases `photocopy` and `photocopy_hard`.
- Limits: no edge effect of large solid areas (the field of a copier develops the edges of a dark area more strongly
  than its middle; that needs the neighbours of a point), no screen of a later copier, no misfeed or skew. The
  constants are own choices, no measured data.

## Source and License

Electrophotography (C. F. Carlson, 1938; patents long expired) and the photo-discharge of a charged photoconductor,
development bias and toner coverage: textbook knowledge of reprography. The constants are own choices, no measured
data. Integer hash lowbias32 (Chris Wellons, hash-prospector, Unlicense), as in the core. Own implementation based on
general expertise. Method implemented independently, no code or text taken over. The code of the module is the
project's own code and is under the repository's license.
