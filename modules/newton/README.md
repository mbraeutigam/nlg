# Module "newton": Newton's rings

Where the film touches the glass of a scanner, an enlarger or a glass slide mount, the thin air gap between the curved
film and the flat glass forms an interference pattern: colored rings around each contact point. Hook `aging.color`,
order 400, on the output.

- Air gap around a contact point: t(r) = r² / (2R), R = radius of curvature of the film. R follows from the patch
  radius r_p: 12 rings at 550 nm up to r_p (R = r_p² / (12 · 0.55 µm), about 5 m at 6 mm).
- Thin air film in transmission: factor 1 + V · cos(4π t / λ) per channel, λ = 610, 550, 465 nm. The contact point is
  bright; red rings lie further out than blue ones, so the rings are colored.
- Visibility V = amount · exp(−m / 6) · (1 − smoothstep(r_p / 2, r_p, r)), m = 2t / 550 nm the ring order: the colors
  wash out with higher orders (limited coherence of the light) and toward the edge of the patch.
- Up to 4 contact patches (`count`). Position (within ±0.75 of the half frame) and radius (0.6 … 1 · size) come from a
  fixed integer LCG (st · 1664525 + 1013904223 mod 2³², start 12345 + 7919 · seed) in `pack_newton`; `lab.py` uses the
  same LCG, the parity is exact.
- Position on the film: q in µm from the frame center (`px`, `f.geo`, crop `frame_w` × `frame_h`, as in
  modules/uneven_dev).

| Control | Default | Meaning |
|---|---|---|
| `newton.amount` | 0 | Visibility V at the contact point (0 = off) |
| `newton.count` | 2 | Number of contact patches (1 … 4) |
| `newton.size_mm` | 6 mm | Radius of a ring patch on the film (1 … 20 mm) |
| `newton.seed` | 0 | Placement of the patches (0 … 99) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_newton.py`, parity case `newton`.

## Source and License

Interference in thin films (I. Newton, Opticks, 1704; textbook optics of the air wedge and of Newton's rings), in the
public domain. Own implementation based on general expertise. Method implemented independently, no code or text taken
over. The multiplier 1664525 and the increment 1013904223 are the 32-bit LCG constants given in W. H. Press et al.,
"Numerical Recipes" (attributed there to Knuth and H. W. Lewis); only the two numbers are used. The code of the module
is the project's own code and is under the repository's license.
