# Module "crossover"

Color crossover (docs/33 F1): a density offset per color layer that is blended from the shadows to the highlights.
The module hangs on the hook `negative.density` (order 100, before the adjacency effects `adjacency` and the grain `grain`) and
computes

    stops = (mean(log10 H) − (log10 h_white + EV · log10 2 + log10 0.18)) / log10 2
    D' = max(D + mix(lo, hi, smoothstep(−3, 3, stops)), 0)

lo and hi are per layer `sign · 0.12 · strength · (c − m) / m`, c the hue as linear sRGB with brightness 1
(HSV with S = V = 1), m the mean of the channels. Negative (scan, print, neutral): more density in a layer means more of
that color in the positive (sign = +1); slide: the other way round (sign = −1). Black-and-white paper has no color layers, there the
module is off. Source: docs/33 F1; method implemented independently, without third-party code, text or figure.

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `crossover.shadow_hue` | 120 | Hue of the shadows (degrees) | `crossShadowHue` (index 23) |
| `crossover.shadow` | 0 | Strength in the shadows (0 … 1; 0 = off) | `crossShadow` (index 24) |
| `crossover.high_hue` | 300 | Hue of the highlights (degrees) | `crossHighHue` (index 25) |
| `crossover.high` | 0 | Strength in the highlights (0 … 1; 0 = off) | `crossHigh` (index 26) |

- `stage.glsl`: `crossover_negative_density`; `reads: [exposure.reference]` (`f.expo.y`). Uniforms
  `mod_crossover[0] = (an, lo r, g, b)`, `[1] = (hi r, g, b, 0)`; an = not black-and-white paper ∧ (shadows > 0 ∨ highlights > 0).
- `engine.cpp`: `pack_crossover` (formerly the block "color crossover" in `FilmPass::update`).
- Viewfinder like the photo (`viewfinder: same`).
- `lab.py`: reference for the lab preview (new, the lab did not compute the color crossover before), called via
  `nlglab.gen.modules.apply_hook`; the exposure relative to middle gray comes from `exposure_offset` (FRAME_KEY, from the
  renderer: log10 h_white + EV · log10 2).
- Tests: `test_crossover.py` (lab), parity case `crossover` (`preview-export --parity`, `crossover.shadow 0.7`,
  `crossover.high 0.6`), device tests `golden_pipeline` (cases `crossover`, `everything`), `lens_crossover`.

## Source and License

Project documentation docs/33 F1 (color crossover of cross processing). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the license of the repository.
