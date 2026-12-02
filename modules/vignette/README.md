# Module "vignette"

Edge falloff of the lens (docs/33 N1) as a factor on the scene light before the exposure (hook `exposure.light`,
order 100):

    factor = 2^(−ev · clamp(r², 0, 1.5)^(1 + 2 · shape))

With `ev > 0` the corners get darker, with `ev < 0` brighter. `r²` is the squared distance from the center relative to
the corner of the image crop (format, zoom: `frame_w`, `frame_h`), not of the whole input image. The position `p` is the
location in the scene image (uv), the aspect ratio comes from the scene image.

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `vignette.ev` | 0 | Darkening in the corner in EV (positive darker, negative brighter); 0 = off | `vignetteEv` (index 16) |
| `vignette.shape` | 0.5 | 0 soft (cos⁴-like) … 1 hard (mechanical) | `vignetteShape` (index 17) |

- `stage.glsl`: `vignette_exposure_light` (shader); uniforms `mod_vignette[0] = (on, ev, 1 + 2 · shape, 0)`,
  `mod_vignette[1] = (frame_w, frame_h, 0, 0)`, on = `ev ≠ 0`.
- `engine.cpp`: `pack_vignette` fills the uniforms; the image crop is supplied by `ModuleFrame`. The viewfinder computes
  with the same crop as the photo (`viewfinder: same`).
- `lab.py`: reference for the lab preview (`PreviewRenderer`), called via `nlglab.gen.modules.apply_hook`.
- The vignette also acts on the neutral reference of the strength (`neutral_color`) and on the source of the halation.
- Tests: `test_vignette.py` (lab), parity case `vignette` (`preview-export --parity`), device test
  `lens_vignette_off_is_identity` (off = bit-identical to the golden image `defaults`).

## Source and License

The project's own formula (docs/33 N1). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license.
