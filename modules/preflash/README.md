# Module "preflash": Pre-exposure (Vorbelichtung)

Pre-exposure (flashing): before or after the picture, the film gets a short, even exposure, e.g. through a diffuser
in front of the lens against a grey card or the sky. It adds a constant exposure H to every point of the film. Where the
picture gives little light, the sum climbs out of the toe of the characteristic curve: shadows show detail and the
contrast in the shadows falls. In the highlights the flash is small against the picture and changes almost nothing. A
classic technique for scenes with a large brightness range. Hook `exposure.sum`, order 150 (after `multi_exposure` 100,
before `light_leak` 200).

- H' = H + H_flash per layer (linear exposure, in log10 H in the hook).
- The flash light is an even light of luminance Y = amount · 0.18 · 2^ev (middle grey times 2^ev) with the color of a
  black body at `light_cct_k`. Its XYZ (Y = 1) comes from the Planck curve in CIE 1960 uv after Krystek (1985), then
  xy → XYZ.
- H_flash is the exposure of this light through the film like the scene: the core function `expose()` (A-LUT,
  hook `exposure.model`, reciprocity). The spectral sensitivity of the film decides how each layer sees the flash: a
  daylight flash on tungsten-balanced film adds a cool veil, a tungsten flash on daylight film a warm one.
- Exposure compensation of the picture (core EV) also acts on the flash: the flash stays at its distance in stops from
  the middle grey of the picture.
- Viewfinder: the camera image is already white-balanced to D65. There the flash XYZ is adapted by D65 / scene white
  (von Kries in XYZ), so it keeps its color relative to the scene. Same computation otherwise (`viewfinder: same`).

| Control | Default | Meaning |
|---|---|---|
| `preflash.amount` | 0 | Share of the pre-exposure (0 = off); scales the flash linearly |
| `preflash.ev` | −3 | Exposure of the flash relative to middle grey (−6 … 0 EV; photographers use about −3 to −2) |
| `preflash.light_cct_k` | 5500 | Color temperature of the flash light (2500 … 6500 K) |

- `stage.glsl`: `preflash_exposure_sum`, one extra `expose()` per pixel (the flash is constant, but `exposure.model`
  can depend on the position, e.g. the graduated filter in front of the lens).
- Tests: `test_preflash.py`, parity cases `preflash` (−3 EV, 5500 K) and `preflash_tungsten` (−1.5 EV, 2800 K).
- Limits: the flash is perfectly even (no falloff of a real diffuser); the black body is only an approximation of the
  real flash light (no spectrum of an electronic flash).

## Source and License

Pre-exposure (flashing) is classic photographic practice, described in general
photographic textbooks; the effect follows from the characteristic curve (Hurter and Driffield, 1890). Planck curve in
CIE 1960 uv: rational approximation after M. Krystek, "An algorithm to calculate correlated colour temperature", Color
Research & Application 10 (1985), the same formula as in `engine/src/develop/raw.cpp`. Von Kries adaptation (J. von
Kries, 1905), textbook knowledge. Own implementation based on general expertise. Method implemented independently, no
code or text taken over. The code of the module is the project's own code and is under the repository's license.
