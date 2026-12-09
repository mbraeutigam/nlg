# Module "projector": Slide projection

The finished image as a slide, projected onto a screen and photographed again. Hook `aging.color`, order 680, on the
output (linear sRGB, white D65). It comes after dust and the instant film chemistry: the slide with its faults is
projected.

- **(a) Hotspot:** the condenser and the projection lens light the center more than the edges. Factor
  k = 1 / (1 + h · ρ²)² with h = hotspot · amount and ρ = distance from the frame center relative to the frame corner.
  This is the cos⁴ law with tan²θ = h · ρ²: smooth, without a plateau, and the corner gets 1/(1 + h)² (a quarter at
  hotspot 1, −2 EV). Stronger and wider than the vignetting of a camera lens.
- **(b) Lamp color:** a tungsten-halogen projector lamp is close to a Planck radiator at about 3200 K. The gain per
  channel g₃₂₀₀ is the white of a Planck radiator at 3200 K relative to D65 in linear sRGB, normalized to luminance 1
  (Planck's law with the standard spectral values of the lab, `lamp_log_gain()` in `lab.py`):
  ln g₃₂₀₀ = (0.510, −0.139, −1.125). The eye adapts to most of it; the share that remains is amount · warmth (incomplete
  chromatic adaptation after von Kries). Gain exp(amount · warmth · ln g₃₂₀₀), again normalized to luminance 1, so the
  brightness stays. warmth 1 is the full lamp color (camera set to daylight).
- **(c) Screen texture:** fine value noise on a grid of 20 µm on the film (on a 2 m wide screen about 1 mm) plus an
  octave at 1/2.3 of it, turned by 37° (half weight). Factor 1 + 0.06 · amount · att · (2n − 1) with
  att = min(1, 20 µm / µm per pixel): a pixel larger than the grain averages it (the standard deviation of the average
  falls with the grain size relative to the pixel). The mean stays 1.
- Frame: crop `frame_w` × `frame_h` centered in the output image; in the rotated viewfinder the crop fractions swap
  axes (as in modules/uneven_dev, docs/47 §5). The hotspot is radially symmetric and needs no orientation.
- Randomness: integer hash lowbias32 (Chris Wellons, hash-prospector, Unlicense), the same bits in shader and lab, no
  time dependence. Parity exact.
- **No keystone:** a keystoned image (narrower at the top) is a geometric warp. It would need sampling of the scene at
  other positions (hook `scene.light`) and a zoom to keep the frame filled, and it would undo the earlier `scene.light`
  modules. The output hook cannot move pixels, so the module leaves it out.
- No stray-light veil of the projection lens (docs/33 L6 names it): not part of this version.

| Control | Default | Meaning |
|---|---|---|
| `projector.amount` | 0 | Strength of the whole projection (0 = off); scales hotspot, lamp color and screen texture |
| `projector.hotspot` | 0.4 | Falloff of the illumination; corner 1/(1 + hotspot · amount)² |
| `projector.warmth` | 0.25 | Share of the 3200 K lamp color left after adaptation |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_projector.py`, parity case `projector`.

## Source and License

Planck's law of black-body radiation (M. Planck, 1900); the standard spectral values are the lab's own approximation
(`nlglab.cie_approx`, Wyman, Sloan and Shirley 2013). Chromatic adaptation as a gain per channel after J. von Kries
(1902). Natural vignetting (cos⁴ law) of illumination and projection optics, textbook optics (e.g. E. Hecht, *Optics*).
Value noise as textbook procedural texturing. Integer hash lowbias32 by Chris Wellons (hash-prospector, Unlicense), cell
primes 73856093 and 19349663 from the spatial hash of M. Teschner et al. (VMV 2003), numbers only. The share of the lamp
color, the hotspot shape and the screen grain size are own simple choices, no measured or manufacturer data. Own
implementation based on general expertise. Method implemented independently, no code or text taken over. The code of
the module is the project's own code and is under the repository's license (Apache-2.0).
