# Module "lens_ghosts": Lens ghosts

Light that is reflected twice inside the lens (once back, once forward again) reaches the film as a second, weak image of
the scene: a lens ghost. Each pair of reflecting surfaces makes its own ghost. Hook `scene.light`, order 300, on the light
after the lens.

- Geometry: a ghost is the scene imaged once more about the optical axis (image center c) with its own magnification
  m_k: ghost_k(p) = tint_k · scene(c + (p − c) / m_k). Negative m mirrors the ghost to the other side of the center.
  Five ghosts with fixed magnifications −0.6, −1.3, 0.4, −0.25, 1.7. Taps outside the scene image add nothing.
- Defocus: the ghosts are not in focus. Each ghost is blurred by a small disk (radius up to 3 % of the long side times
  a fixed factor per ghost). Photo 8 taps per ghost, viewfinder 3 (`viewfinder: approx`). The taps lie on a golden-angle
  spiral that each pixel rotates and shifts by an R2 dither from its integer position, so that the few taps fill the
  disk on average.
- Tint and strength: the ghost carries R_a(λ) · R_b(λ) of its two surfaces. Each surface is a quarter-wave MgF2 layer
  (n 1.38) on glass (n 1.7) with its own design wavelength; its reflectance at normal incidence follows from the
  thin-film formula. Equal design wavelengths give magenta ghosts, far apart ones green ghosts. `coating` mixes each
  surface towards bare glass (Fresnel, ((n − 1)/(n + 1))² ≈ 6.7 %). The values are scaled so that a ghost of bare glass
  carries 5 % of the light; a coated ghost carries 0.01 … 0.4 % of it (stronger than a real lens, so that the
  ghosts of lamps stay visible on film). Three wavelengths (610, 545, 465 nm) stand for
  the red, green and blue channel (simple analytic choice, no measured spectra).
- The ghost light is linear in the scene light. Only very bright light (lamps, sun) gives visible ghosts; there is no
  threshold and no detection of light sources. A uniform bright field gets a weak veil (sum of the ghosts).

| Control | Default | Meaning |
|---|---|---|
| `lens_ghosts.amount` | 0 | Factor on the reflectance (0 = off) |
| `lens_ghosts.coating` | 0 | 0 modern coating (weak, green and magenta), 1 uncoated glass (stronger, neutral) |
| `lens_ghosts.blur` | 0.5 | Defocus of the ghosts |

- Tests: `test_lens_ghosts.py`, parity cases `lens_ghosts` (uncoated, blurred) and `lens_ghosts_coated` (coated, sharp), both with the
  lamp input.

### Patents (docs/39 §4)

The module works on the image only: mirrored, scaled and blurred copies of the scene with fixed magnifications and
analytic tints. It does not combine paraxial ray-transfer matrices with sprite placement and blending of prerecorded
ghost patterns (US 10,074,195), and it does not trace rays to build a PSF lookup table (US 10,713,836). Keep it that
way.

## Source and License

M. B. Hullin, E. Eisemann, H.-P. Seidel, S. Lee: "Physically-Based Real-Time Lens Flare Rendering", ACM SIGGRAPH 2011
(ghosts as images of the scene via two reflections; method only, the module does not trace rays). E. Hecht, *Optics*
(5th ed., 2017): Fresnel reflection, reflectance of a single thin film. Method implemented independently, no code or text taken over.
The shader uses an R2 low-discrepancy dither (M. Roberts, "The Unreasonable Effectiveness of Quasirandom Sequences",
2018) and disk taps on a golden-angle spiral (H. Vogel, "A better way to construct the sunflower head", Mathematical
Biosciences, 1979), both as general numerical methods, implemented independently.
The code of the module is the project's own code and is under the repository's license.
