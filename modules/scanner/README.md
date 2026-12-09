# Module "scanner": Film scanner

The character of a film scanner with a line CCD. Hook `aging.color`, order 620, on the output (linear sRGB): after dust
and the instant film chemistry, before the slide projection (modules/projector).

- **Scan direction:** in a film scanner the sensor line lies across the film strip and the film moves along its length.
  The scan direction is therefore the long side of the frame (horizontal in a landscape frame, vertical in a portrait
  frame). The long side follows from the crop `frame_w` × `frame_h` of the output image; in the rotated viewfinder the
  crop fractions swap axes (as in modules/uneven_dev, docs/47 §5), so the streaks follow the upright frame.
- The scanner samples at the output resolution: one sensor cell per output pixel across the scan direction.
- **(a) Streaks:** every cell of the sensor line has a slightly different gain (photo response non-uniformity), and
  neighbouring cells drift together. Gain 1 + A · (½ · (2 r(i) − 1) + ½ · (2 n(a) − 1)), constant along the scan
  direction. r(i) is a random number of the cell i (pixel index across the scan direction), n a 1D value noise on a grid
  of 300 µm on the film across the scan direction. A = 0.04 · streaks · amount: at most ±4 %, the mean stays 1.
- **(b) Shadow noise:** the read noise of the sensor is constant in transmittance (linear signal). Where the film is
  dense the signal is small, so the noise is large relative to it, and the dark parts of the image show it. As a
  log-normal factor, so that the output stays positive: o · exp(σ z − σ²/2) per channel with σ = s / max(o, s),
  z standard normal (Box–Muller from hashed uniforms, independent per pixel and channel), s = 0.005 · shadow_noise ·
  amount. The factor has the mean 1; for o ≫ s this is o + s · z.
- **Limit:** the module treats the output as the transmittance the scanner sees, as for a slide. For a negative the
  dense parts are the highlights of the positive; there a real scanner shows its noise in the highlights. The module
  puts it into the dark parts of the output for every output kind.
- **No softness:** a uniform softness of the scan would need the neighbouring pixels, which the output hook does not see.
  The module leaves it out (and there is no edge blur or field-dependent sharpness). No highlight blooming either.
- Randomness: integer hash lowbias32 (Chris Wellons, hash-prospector, Unlicense) with fixed streams, the same bits in
  shader and lab. No image number, no time dependence: the same image always gets the same streaks and noise. Parity
  exact.

| Control | Default | Meaning |
|---|---|---|
| `scanner.amount` | 0 | Strength of the whole scanner character (0 = off) |
| `scanner.streaks` | 0.5 | Streaks along the scan direction (amplitude 0.04 · streaks · amount) |
| `scanner.shadow_noise` | 0.5 | Read noise in transmittance (0.005 · shadow_noise · amount) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_scanner.py`, parity case `scanner`.

## Source and License

General knowledge of linear image sensors and their noise: fixed-pattern noise (photo response non-uniformity) of the
cells of a line sensor and read noise that is constant in the signal (e.g. G. C. Holst, *CCD Arrays, Cameras, and
Displays*), and of how film scanners move the film past the sensor line. Box–Muller transform (G. E. P. Box and
M. E. Muller, 1958). Value noise as textbook procedural texturing. Integer hash lowbias32 by Chris Wellons
(hash-prospector, Unlicense), the same hash as in modules/grain; the multipliers 73856093 and 19349663 are from the
spatial hash of M. Teschner et al. (VMV 2003), the step 0x9E3779B9 is the golden-ratio constant, numbers only. The
amplitudes and the band size are own simple choices, no measured or manufacturer data. Own implementation based on
general expertise. Method implemented independently, no code or text taken over. The code of the module is the
project's own code and is under the repository's license (Apache-2.0).
