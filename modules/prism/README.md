# Module "prism": Prism filter

A glass prism or a faceted filter in front of the lens deflects part of the light. Behind the facet a displaced copy of
the scene lies over the direct image; the glass disperses, so the copy gets rainbow edges (blue deflected more than red).
Hook `scene.light`, order 40, on the light after the lens.

- Deflection of a thin prism: δ = (n(λ) − 1) · α. The refractive index follows Cauchy's equation n = A + B/λ², so short
  wavelengths are deflected more. The module samples five wavelengths from violet to red and linearizes the dispersion:
  offset_i = offset · (1 − 0.25 · dispersion · t_i), t from −1 (violet) to +1 (red).
- The five samples are mapped to linear sRGB with fixed weights; each channel sums to 1, so a white scene stays white.
- Facet: the part of the image crop from the edge in the direction of deflection (`coverage`), soft edge. There the direct
  image keeps half its light and the copy adds `amount` · ½.

| Control | Default | Meaning |
|---|---|---|
| `prism.amount` | 0 | Share of the deflected light (0 = off) |
| `prism.offset` | 0.08 | Deflection as a fraction of the long side |
| `prism.angle` | 0° | Direction of the deflection (0 = right, 90 = down) |
| `prism.coverage` | 0.5 | Share of the frame behind the facet |
| `prism.dispersion` | 0.5 | Rainbow: spread of the deflection over the wavelengths |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_prism.py`, parity case `prism`.

## Source and License

Physics of the thin prism (deviation δ = (n − 1)·α) and Cauchy's dispersion formula (A. L. Cauchy, 1836), textbook
knowledge in the public domain. Own implementation based on general expertise. Method implemented independently, no code
or text taken over. The code of the module is the project's own code and is under the repository's license.
