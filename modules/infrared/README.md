# Module "infrared": Infrared

Color infrared reversal film (false color): three layers sensitive to green, red and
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

- **Glow (`glow`).** Black-and-white infrared film has no anti-halation layer that works in the infrared: the light passes
  the emulsion and the base, is reflected at the back and exposes the film a second time, so highlights glow. The module
  `halation` computes it: with the weight w = `amount` · `kind` · `glow` it moves the share per layer and the radius of the
  film towards those of a film without anti-halation layer (0.25 in every layer, 230 µm; derivation in
  `modules/halation/README.md`). This also works on films whose own halation is switched off. w = 0 (kind 0, module off)
  leaves the halation bit-identical. Photos made with kind 1 before 13.12.2026 get the glow when they are developed
  again; `glow` 0 gives the earlier image.
- **One emulsion.** The film has one emulsion, so a lens with lateral color gives one displaced image of the red light and no
  color fringe (`plate(u)`, share `amount` · `kind`, computed by `modules/lateral_ca`). Before 14.12.2026 an edge near the
  corner had a fringe of up to 106 of 255 steps at `lateral_ca.strength` 60. A color film still gives the gray image its even
  tint (up to about 14 steps between the channels on `warm200`); kind 0 keeps the fringes of a three-layer film.
- No permanent parity case for `kind` in this module (the parity cases of the modules before wave 3 are frozen); a temporary case with
  kind 1 matched the lab on the emulator and was removed, likewise cases for `glow` (chart and lamp).

| Control | Default | Meaning |
|---|---|---|
| `infrared.amount` | 0 | Share of the false colors (0 = off) |
| `infrared.foliage` | 1 | Estimated extra infrared of green foliage (0 … 2) |
| `infrared.kind` | 0 | 0 color infrared (false color), 1 black-and-white infrared; values in between mix |
| `infrared.glow` | 1 | Glow of the film without anti-halation layer (0 … 1), only with kind 1; 0 = halation of the chosen film |

- Viewfinder: same computation (`viewfinder: same`); without HQ preview no glow (`without_hq`), like the halation.
- Tests: `test_infrared.py`, parity case `infrared`.

## Source and License

General description of color infrared film and its false-color mapping (layer
sensitivities green, red, near infrared behind a yellow filter) and the high near-infrared reflectance of green
vegetation (red edge), general knowledge of photography and remote sensing. Black-and-white infrared (Wood effect,
R. W. Wood 1910; dark sky from the λ⁻⁴ law of Rayleigh scattering, Lord Rayleigh 1871): general knowledge of
photography and physics. The infrared estimate is an own heuristic.
Own implementation based on general expertise, no manufacturer data. Method implemented independently, no code or text
taken over. The code of the module is the project's own code and is under the repository's license.
