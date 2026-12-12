# Module "mordancage": Mordançage

Mordançage treats a finished silver gelatin print with a bleach-etch bath (copper chloride, acetic acid, hydrogen
peroxide). The bath softens the gelatin and loosens it from the paper, most where much silver sits: in the dark parts.
There it lifts off as thin veils that drift on the wet print. Redeveloped and dried, the veils are dark and lie beside
their old place, and where they left, bare paper shows as light, ragged lines. Hooks `scene.light` (order 925) and
`print.color` (order 490, after `opalotype` 485, before `autochrome` 500).

- Density of the print x = −log10 Y (0 … 2). Share of the gelatin that lifts: l(x) = m · smoothstep(x0, x0 + 0.6, x)
  with x0 = 1.3 − 1.1 · `lift`. m is a patch mask (value noise on 1.5 times the veil size, about a quarter of the
  surface stays attached).
- Drift of the veils: δ = `shift_mm` · value noise (−1 … 1 per axis) on the scale `veil_mm`, plus 35 % of a six times
  finer octave, which makes the tears ragged. The veil at a point comes from the point + δ.
- Result: D = x · (1 − l(x)) + 0.9 · x_v · l(x_v). The own gelatin is gone where it lifted, the veil from the other
  place lies on top (10 % thinner, because it stretches). Inside a dark area both cancel and it stays dark; at its
  border a light tear appears where the veil moved inwards, and a dark veil lies over the light part where it moved
  outwards. Light areas hold little silver and stay attached.
- A hook of `print.color` sees one image point only. `scene.light` therefore reads the scene at the drifted place and
  hands on the ratio ρ of the luminances; x_v = −log10(Y · ρ) (as in `opalotype` and `screen_print`). This takes the
  slope between scene and print as 1; a contrasty print has slightly stronger steps in truth.
- Colour: paper · 10^(−D · tone), warm black (0.93, 1, 1.10) on bare paper (0.88, 0.86, 0.81). Monochrome, because the
  process needs a silver print.
- Deterministic (integer hash), exact parity.

| Control | Default | Meaning |
|---|---|---|
| `mordancage.amount` | 0 | Share of the mordançage (0 = off) |
| `mordancage.lift` | 0.5 | How far the lifting reaches into the midtones (0 … 1) |
| `mordancage.shift_mm` | 0.6 | Largest drift of the veils on the film, mm at 35 mm scale (0 … 2) |
| `mordancage.veil_mm` | 2 | Size of the veils on the film, mm at 35 mm scale (0.5 … 6) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_mordancage.py`, parity cases `mordancage` and `mordancage_strong`.
- Limits: veils are moved, not folded or torn off completely; no colour shifts from partial oxidation.

## Source and License

Mordançage (J.-P. Sudre, 1960s, after the bleach-etch process of the late 19th century): general knowledge of alternative
darkroom processes. Density and Beer-Lambert: textbook sensitometry. All constants (lifting range, patch share, drift,
paper and image tone) are own choices, no measured data. Own implementation based on general expertise. Method
implemented independently, no code or text taken over. The code of the module is the project's own code and is under
the repository's license.
