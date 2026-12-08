# Module "haze": Atmospheric haze

Aerial perspective: the air between the camera and a distant object attenuates the object's light and adds scattered
light (airlight). Distant parts of the landscape become paler, brighter and bluer. Hook `scene.light`, order 10, on the
light after the lens.

- Koschmieder's law per channel of linear sRGB: L = L0 · T + A · (1 − T), T = exp(−β_c · d).
- The film shader has no depth map, so the distance comes from a flat ground below a horizon line y_h (`horizon`, uv of
  the image crop, 0 top … 1 bottom): d = (1 − y_h) / (y − y_h). It is 1 at the bottom edge of the crop and grows towards
  the horizon, clamped at 40. Above the horizon (sky) d = 40.
- Wavelength dependence: β_c = density · (550 / λ_c)^k with λ = 610, 550, 465 nm for red, green, blue. k = 4 is Rayleigh
  scattering by molecules, smaller k approaches the neutral scattering of larger particles (fog, k = 0).
- Airlight A: a fixed, slightly blue white (linear sRGB 0.92 : 1 : 1.12, an assumed simple shape, no measured data) with
  luminance Y = 0.18 · 2^airlight. Reference: middle grey of the scene units. Scene Y 0.18 exposes the film to its middle
  grey at EV 0 (h_white is defined with this 0.18 in the pack). The read name `exposure.reference` (`f.expo.y`) is not
  used: it holds log10 h_white + EV · log10 2 and mixes the film speed and the exposure correction into it. The haze is
  part of the scene and must not change with the film or the exposure correction.

| Control | Default | Meaning |
|---|---|---|
| `haze.density` | 0 | Extinction β per unit of distance (0 = off, up to 0.5) |
| `haze.horizon` | 0.45 | Height of the horizon in the image crop (0 top … 1 bottom) |
| `haze.blue` | 1.5 | Exponent k of the wavelength dependence (0 … 4) |
| `haze.airlight` | 2 EV | Brightness of the airlight over middle grey of the scene (−3 … 5 EV) |

- The module reads only its own position and the light at the image point; earlier changes (light sources) are hazed
  like the scene.
- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_haze.py`, parity case `haze`.

## Source and License

Visibility law of H. Koschmieder (1924, "Theorie der horizontalen Sichtweite") and the wavelength dependence of the
scattering by small particles of Lord Rayleigh (J. W. Strutt, 1871), textbook knowledge in the public domain. The ground
plane distance model and the airlight color are own simple assumptions. Method implemented independently, no code or
text taken over. The code of the module is the project's own code and is under the repository's license.
