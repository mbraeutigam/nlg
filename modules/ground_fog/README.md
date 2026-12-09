# Module "ground_fog": Ground fog

Fog lying low over the ground: a white layer that is densest at the ground and thins upwards. Distant ground
disappears in a bright band below the horizon, the layer has a soft top, and objects standing in it fade at their
bottom. Hook `scene.light`, order 12 (after the haze), on the light after the lens.

- Exponential height fog: the extinction falls with the height h above the ground, ρ(h) = β · exp(−h / H), β =
  `density`, H = `thickness` · h_c. Transmission T = exp(−τ) and L = L0 · T + A · (1 − T) (Koschmieder). Fog droplets
  are much larger than the wavelength, so T is the same in all channels: the fog is white, unlike the blue `haze`.
- Geometry: height y in the upright image crop (0 top … 1 bottom) from the EXIF orientation (input `orientation`,
  like `haze`). The ground lies below the horizon y_h = `horizon`; the ground at the bottom edge is at distance 1, so
  the camera height is h_c = max(1 − y_h, 0.05). The view ray rises with the slope a = y_h − y: h(s) = h_c + a · s.
- Optical depth along the ray up to the distance d (closed form of the integral):
  τ = β · d · exp(−h_c / H) · (1 − e^−x) / x, x = a · d / H (for |x| < 10⁻³ the series 1 − x / 2 + x² / 6). A ray
  below the horizon ends on the ground at the latest: d ≤ h_c / −a.
- Distance d: with a depth map (`scene_depth(p)` ≥ 0, 1 = near) d = 1 / max(z, 0.1) like `haze`; the horizon still
  gives the height of the ray. Without a depth map the flat ground below the horizon at h_c / sqrt(dy² + 0.1²),
  dy = y − y_h (soft band at the horizon, no edge), and above the horizon a backdrop at the horizon distance h_c / 0.1.
  The module reads `scene.depth` (`depth_when: density`, docs/46 §5.3).
- Airlight A: the white of the scene light with Y = 0.18 · 2^`brightness` (D65 in the viewfinder), like `haze`.
- Difference from `haze`: the haze attenuates with the distance alone, over the whole frame and bluish. The ground
  fog depends on the height of the ray: dense on the distant ground, thin on the near ground, and above the horizon it
  falls off within a few scale heights (`thickness` < 1: the camera stands above the layer).
- Cost: a few arithmetic operations per pixel, no taps (`viewfinder: same`).
- Uniform layout: `mod_ground_fog[0]` = (on, y_h, β, thickness), `[1]` = (A in XYZ, h_c), `[2]` = (up axis cx, cy,
  c, 0).

| Control | Default | Meaning |
|---|---|---|
| `ground_fog.density` | 0 | Extinction β at the ground per unit of distance (0 = off, up to 1) |
| `ground_fog.thickness` | 0.5 | Scale height H of the fog in units of the camera height (0.1 … 3) |
| `ground_fog.horizon` | 0.45 | Height of the horizon in the upright crop (0 top … 1 bottom) |
| `ground_fog.brightness` | 2 EV | Brightness of the airlight over middle grey of the scene |

- Input `ground_fog.orientation` (EXIF code 1, 3, 6, 8, default 1): the app must set it like `haze.orientation`.
- Tests: `test_ground_fog.py` (off = identity, closed form against the numerical integral, white layer with a soft
  top, steeper falloff than the haze above the horizon, thickness, objects fade at their bottom, depth map of the flat
  ground equals the fallback, orientation, airlight color), parity cases `ground_fog`, `ground_fog_portrait`
  (orientation 6) and `ground_fog_depth` (frame depth 0.9).
- Limits: the fog is homogeneous across the frame (no drifting patches), the ground is flat and level, and the depth
  map is relative, so the scale of the distances is a guess (nearest object at 1).

## Source and License

Transmission and airlight after H. Koschmieder, "Theorie der horizontalen Sichtweite", Beiträge zur Physik der freien
Atmosphäre 12, 1924. Exponential decrease of the fog density with height (exponential height fog) and its closed-form
optical depth along a straight ray: atmospheric physics (barometric scale height) and long-known computer graphics
practice, textbook knowledge. Mie scattering of fog droplets (wavelength-independent, white): general optics textbook
knowledge. Method implemented independently, no code or text taken over. The code of the module is the project's own
code and is under the repository's license.
