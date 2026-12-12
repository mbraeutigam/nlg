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

### Kind 1: black-and-white infrared film

Black-and-white infrared film behind a deep red filter records only the near infrared: the print is a grey image of nir.
Green foliage reflects near infrared strongly and turns white (Wood effect, the same foliage term). Clear blue sky turns
dark: skylight is Rayleigh-scattered (∝ λ⁻⁴), so at about 800 nm it holds only about (450 / 800)⁴ ≈ 10 % of its blue
radiance. The color estimate has no term for this, so the black-and-white kind removes the blue excess of the sky:
bw = max(nir − 1 · max(0, b − max(r, g)), 0.1 · nir), with the 10 % as the floor. Grey stays grey (no blue excess).
`kind` between 0 and 1 mixes the false color towards vec3(bw); kind 0 computes as before (lab output digest unchanged).

- **Glow (open):** real black-and-white infrared film has no anti-halation layer that works in the infrared, so
  highlights glow. The plan (docs/50 #3) gets the glow from `halation` with the anti-halation off. The halation share
  per layer is a baked value of the film (pack), and the anti-halation exists only in the lab; a module cannot switch
  them. This needs work outside the module system and is not built. With a film that has halation, `halation.strength`
  can be raised by hand.
- No permanent parity case for `kind` (the parity cases of the modules before wave 3 are frozen); a temporary case with
  kind 1 matched the lab on the emulator and was removed.

| Control | Default | Meaning |
|---|---|---|
| `infrared.amount` | 0 | Share of the false colors (0 = off) |
| `infrared.foliage` | 1 | Estimated extra infrared of green foliage (0 … 2) |
| `infrared.kind` | 0 | 0 color infrared (false color), 1 black-and-white infrared; values in between mix |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_infrared.py`, parity case `infrared`.

## Source and License

General description of color infrared film and its false-color mapping (Kodak Aerochrome / Ektachrome Infrared, layer
sensitivities green, red, near infrared behind a yellow filter) and the high near-infrared reflectance of green
vegetation (red edge), general knowledge of photography and remote sensing. Black-and-white infrared (Wood effect,
R. W. Wood 1910; dark sky from the λ⁻⁴ law of Rayleigh scattering, Lord Rayleigh 1871): general knowledge of
photography and physics. The infrared estimate is an own heuristic.
Own implementation based on general expertise, no manufacturer data. Method implemented independently, no code or text
taken over. The code of the module is the project's own code and is under the repository's license.
