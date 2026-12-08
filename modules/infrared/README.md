# Module "infrared": Infrared

Color infrared reversal film (false color in the manner of Kodak Aerochrome): three layers sensitive to green, red and
near infrared; a yellow filter blocks blue. The reversal film shows near infrared as red, red as green and green as blue.
Green foliage reflects near infrared strongly (red edge of chlorophyll) and turns red or magenta. Hook `exposure.light`,
order 300, on the light before the exposure.

- The phone sensor has an IR-cut filter and records no near infrared. The module **estimates** it from the visible light
  (linear sRGB, rgb ≥ 0): nir = 0.6·r + 0.3·g + 0.1·b + foliage · 4 · max(0, g − max(r, b)). The base follows red more
  than blue, because many materials (skin, red paint, foliage) reflect infrared like red; the second term adds the
  strong infrared of green foliage. This is a creative effect, not a measurement.
- False color: (nir, r, g) as linear sRGB, mixed with `amount`. The base weights sum to 1, so neutral gray stays gray.

| Control | Default | Meaning |
|---|---|---|
| `infrared.amount` | 0 | Share of the false colors (0 = off) |
| `infrared.foliage` | 1 | Estimated extra infrared of green foliage (0 … 2) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_infrared.py`, parity case `infrared`.

## Source and License

General description of color infrared film and its false-color mapping (Kodak Aerochrome / Ektachrome Infrared, layer
sensitivities green, red, near infrared behind a yellow filter) and the high near-infrared reflectance of green
vegetation (red edge), general knowledge of photography and remote sensing. The infrared estimate is an own heuristic.
Own implementation based on general expertise, no manufacturer data. Method implemented independently, no code or text
taken over. The code of the module is the project's own code and is under the repository's license.
