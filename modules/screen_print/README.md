# Module "screen_print": Screen print (Siebdruck)

In screen printing, ink is pressed through a fine fabric (the screen) onto paper. A stencil on the screen blocks the
ink where the image must stay free. Each ink needs its own stencil and its own pass, so a poster has only two or three
flat inks, each of which covers or does not cover. A photograph is separated into hard tonal steps, one stencil per
step. The stencils are laid by hand and never fit exactly: at the edges the inks overlap or leave a gap of paper. The
ink layer is slightly uneven and shows the square grid of the fabric. Hooks `aging.color`, order 160 (after
`halftone` 150, before `paper_texture` 200 and `dust` 300), and `scene.light`, order 900 (only to read the scene for
the register error).

## Method

1. Lightness of the output: Y = luminance (linear sRGB), v = L*/100 = 1.16 · Y^(1/3) − 0.16.
2. Stencils: with n inks (`inks` 2 or 3), stencil k = 1 … n carries ink where v < t_k = 1 − k / (n + 1), with a soft
   edge of ± `softness` (at least 0.005). Ink 1 is the lightest and covers the largest area; the darker inks print on
   top of it.
3. Register error: stencils 2 and 3 are shifted by `register_um` (µm on the film, 35 mm scale) in fixed directions
   (0.8, 0.6) and (−0.6, 0.8); stencil 1 is the reference. A hook sees only one image point, so the module also hooks
   into `scene.light` (docs/46 §7.4): there it samples the scene luminance at p − d_k and passes the ratio
   ρ_k = Y_scene(p − d_k) / Y_scene(p) (0 … 64) on. Stencil k then reads the output luminance Y · ρ_k (the film keeps
   the local ratio of the light, slope 1 assumed). The light itself is not changed.
4. Ink layer: the inks are nearly opaque, o = mix(o, ink_k, coverage_k · layer_k), starting at the paper. layer_k =
   0.92 · (1 + mottle + mesh), clamped to 0 … 1:
   - mottle: ± 7.5 % from the value noise of the core (integer hash, cells of 1.2 mm on the film, own stream per ink);
   - mesh: ± 6 % · cos(2π x / P) · cos(2π y / P) with P = 16.6 µm on the film (a fabric of 43 threads per cm on a
     poster 14 times the film frame), faded out below ~2 px per thread (smoothstep(1.5, 3, P / µm per px)).
5. Result mixed with `amount`.

Ink colours: HSL with the hue control, saturation 0.75 and a lightness by rank (2 inks: 0.62, 0.30; 3 inks: 0.70,
0.48, 0.28), sRGB decoded to linear. Paper: 0.88, 0.87, 0.84 (uncoated poster paper, no optical brightener). Own
choices, no measured or manufacturer data.

| Control | Default | Meaning |
|---|---|---|
| `screen_print.amount` | 0 | Share of the screen print (0 = off) |
| `screen_print.inks` | 2 | Number of inks, 2 or 3 |
| `screen_print.hue_first` | 45 | Hue of the lightest ink (ochre-yellow) |
| `screen_print.hue_second` | 205 | Hue of the second ink (blue; the darkest with 2 inks) |
| `screen_print.hue_third` | 350 | Hue of the third, darkest ink (crimson), only with 3 inks |
| `screen_print.register_um` | 60 | Offset of the stencils in µm on the film (35 mm scale) |
| `screen_print.softness` | 0.02 | Width of the tone step edge in lightness |

- Viewfinder: same computation (`viewfinder: same`). The register error uses the position in the scene image (uv)
  like `misregister`, so it is the same in the viewfinder; the mesh fades out there because the pixels are larger.
- Tests: `test_screen_print.py`, exact parity cases `screen_print` and `screen_print_three` (register error of whole
  pixels on the parity chart, softness 0.05 and 0.1: the tone steps amplify small input differences between GPU and lab).
- Limits: the shifted stencils use the scene light, not the output of the film at the shifted place (slope 1 assumed);
  under strong distortion (`distortion`) the ratio is taken at the undistorted place. No halftone dots: the tones are
  only hard steps (the module `halftone` gives dots).

## Source and License

Screen printing (stencils, spot inks, tonal separation of a photograph, register): textbook knowledge of printing
technology and printmaking. CIE L* (CIE 15, colorimetry): public standard formula. HSL to RGB: general knowledge.
Integer hash lowbias32 (Chris Wellons, hash-prospector, Unlicense) through `value_noise` of the core. Ink and paper
colours are own choices. Own implementation based on general expertise. Method implemented independently, no code or
text taken over. The code of the module is the project's own code and is under the repository's license.
