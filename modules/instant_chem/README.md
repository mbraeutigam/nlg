# Module "instant_chem": Instant film chemistry

In an instant film the rollers of the camera burst the pod at one end of the frame and spread the reagent over the
image. Hook `aging.color`, order 500, on the output.

- Spread along the long axis of the frame from the pod at the end with the larger coordinate (right in a landscape frame,
  bottom in a portrait frame). s = 0 at the pod, 1 at the far edge; a = −1 … 1 across.
- **(a) Undeveloped patches:** the reagent front lies at 1 − amount · (0.05 + 0.15 · a⁴) + 0.04 · amount · n(a, s). The
  a⁴ term pulls the front back at the sides, so the far corners stay undeveloped. n is a fixed sum of five sines with
  fixed phases (blotchy, noisy edge). Beyond the front the image goes to a light blank (0.80, 0.80, 0.76) with weight
  0.9 · smoothstep(front ± 0.03).
- **(b) Roller marks:** uneven roller pressure leaves faint bands across the spread direction: factor
  1 + 0.04 · amount · (three sines over s with fixed phases).
- **(c) Cast:** fresh instant prints look cool (cyan-green). Gain per channel exp(cast · (−0.12, 0.02, 0.05)), normalized
  to luminance 1; cast < 0 gives a warm cast.
- Frame: crop `frame_w` × `frame_h` centered in the output image (as in modules/uneven_dev). No randomness, the parity is
  exact.

| Control | Default | Meaning |
|---|---|---|
| `instant_chem.amount` | 0 | Undeveloped patches and roller marks (0 = off) |
| `instant_chem.cast` | 0 | Color cast: −1 warm … +1 cool (0 = none) |

The module is on if amount > 0 or cast ≠ 0.

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_instant_chem.py`, parity case `instant_chem`.

## Source and License

Instant photography after E. H. Land (a new one-step photographic process, 1947) and general knowledge of how instant prints develop
and fail; the shapes and numbers are simple own approximations, no measured data. Own implementation based on general
expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own
code and is under the repository's license.
