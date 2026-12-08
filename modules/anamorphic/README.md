# Module "anamorphic": Anamorphic streak

The cylindrical elements of an anamorphic lens spread very bright light into a long thin horizontal line, usually blue.
Hook `scene.light`, order 400, on the light after the lens.

- Kernel along x (the x axis of the scene image): exp(−|dx| / L) / 2L, truncated at 4 L, dx and L as fractions of the
  image width. The streak is `0.01 · amount` of the light, so its weights sum to the integral of the kernel times that
  share.
- Sparse taps: 24 in the photo, 12 in the viewfinder (`viewfinder: approx`), half to each side, at equal-probability
  positions of the kernel (quantiles of the exponential distribution), so the spacing grows with the distance and every
  tap has the weight 1 / n. Each pixel shifts the taps by an R2 dither from its integer position; a small source gives a
  continuous line on average instead of n copies of itself.
- Tint: hue and saturation as linear sRGB with brightness 1 (white at saturation 0).
- The streak light is linear in the scene light. Only very bright light shows a streak; there is no threshold and no
  detection of light sources. No oval bokeh (the lens catalog has an oval lens).

| Control | Default | Meaning |
|---|---|---|
| `anamorphic.amount` | 0 | Share of the light in the streak, 1 = 1 % (0 = off) |
| `anamorphic.length` | 0.4 | Decay length L as a fraction of the image width (0.05 … 1) |
| `anamorphic.hue` | 220° | Hue of the streak |
| `anamorphic.saturation` | 0.8 | 0 white … 1 full colour |

- Tests: `test_anamorphic.py`, parity case `anamorphic` (lamp input).

## Source and License

Own implementation based on general expertise. Background on lens flare: M. B. Hullin et al., "Physically-Based
Real-Time Lens Flare Rendering", ACM SIGGRAPH 2011 (method only). Reflection and refraction at coated surfaces:
E. Hecht, *Optics* (5th ed., 2017). Sampling by quantiles of the exponential distribution and the R2 sequence
(M. Roberts, 2018) are general numerical methods. Method implemented independently, no code or text taken over. The
code of the module is the project's own code and is under the repository's license.
