# Module "misregister"

Misregistration (docs/33 F2): red and blue are shifted against green, like with color separations or a printer that
does not lay the partial images exactly on top of each other. Hook `scene.light`, order 100, on the light after the
lens (after the light sources, before the lateral chromatic aberration).

In linear sRGB the red channel gets the difference between the scene at the shifted position and the scene at the image
point, the blue channel likewise; green stays. The light before it (light sources) is thereby preserved, with `keep_light`
(never below the ratio form; `film_common.glsl`) per channel instead of the plain sum:

    rgb.r += (scene(p − offset_red / asp)).r − (scene(p)).r

The offset is a fraction of the long side (µm / 36000), the geometry depends on the position in the scene image (uv);
the image shifts the same way in the viewfinder (rotated) and in the photo.

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `misregister.r_x_um` | 0 | Red against green horizontal (µm on the film) | `misregRxUm` (index 27) |
| `misregister.r_y_um` | 0 | Red against green vertical | `misregRyUm` (index 28) |
| `misregister.b_x_um` | 0 | Blue against green horizontal | `misregBxUm` (index 29) |
| `misregister.b_y_um` | 0 | Blue against green vertical | `misregByUm` (index 30) |

- `stage.glsl`: `misregister_scene_light`; uniforms `mod_misregister[0] = (on, 0, 0, 0)` with on = one of the four ≠ 0,
  `mod_misregister[1] = (red x, red y, blue x, blue y) / 36000`.
- `engine.cpp`: `pack_misregister`.
- Viewfinder: computes like the photo (`viewfinder: same`), also without HQ preview; there is no approximation.
- `lab.py`: reference for the lab preview. Source: docs/33 F2 and the formula from the former `lens_fx` in the shader;
  method implemented independently, without third-party code, text or figures. The undisplaced scene is in
  `u["scene"]` and is sampled bilinearly like `textureLod` (`nlglab.scene_sample.scene_at`).
- Together with the color fringing (`modules/fringe`, order 200): formerly `lens_fx` computed both branches in one
  XYZ ↔ sRGB conversion. Now each module converts there and back. The 4-digit matrices `XYZ_TO_SRGB_L` and
  `SRGB_TO_XYZ_L` are not exactly inverse. In the golden comparison mean and p95 stay far below the threshold (at most
  0.007 and 0.035 respectively in `standard_everything`); individual dark or saturated image points do reach up to
  ΔE ≈ 0.8.
- Tests: `test_misregister.py` (lab), parity case `misregister` (`preview-export --parity`), device test
  `n2_misregister_and_age`, golden cases `lens_fx` and `everything`.

## Source and License

Project documentation docs/33 F2; the formula comes from the project's former `lens_fx` of the shader. Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the repository's license.
