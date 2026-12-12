# Module "hand_color": Hand colouring (Handkoloriert)

Before colour film, colour photographs were black-and-white prints that a colourist painted by hand. Transparent oil
or aniline paints were laid on with a fine brush or rubbed in with a cotton swab and wiped back. The paint is a glaze
over the silver image: light passes through the paint, is reflected by the paper and passes the paint again. The light
parts of the print take the full tint. In the dark parts little light comes back from below the paint, and the
uncoloured reflection at the surface of the layer dominates, so the shadows stay nearly neutral. The paint is only
lightly saturated, it covers broad zones (sky, skin, clothes), and its edge does not follow the outline exactly. Hooks
`print.color`, order 520 (after `autochrome` 500, so after all print processes), and `scene.light`, order 910 (only to
read the scene colour).

## How the scene colour reaches the print stage

The colourist paints the colour of the subject, so the module needs the scene colour at the image point in
`print.color`. That hook only gets the output colour and `px` (docs/46 §2). The module uses the way of
`screen_print` (docs/46 §7.4): it also hooks into `scene.light`, samples the scene there with `scene_xyz` and passes
the paint transmission on in the variable `hand_color_paint` (lab: `modkit.frame_prepass`). The light itself is not
changed.

Why not a texture: the budget is 19 of 19 (docs/46 §8). Of the textures that the film pass already binds, none holds
the scene at low resolution in every case. `scene_tex` has only one mip level, and the reduced textures of other
modules (`halation.halo`, `scene_optics.light`) exist only while those modules are on. Reading them would tie this
module to other modules.

The low-pass is a coarse grid on the film instead of a mip level: the scene is sampled at the corners of a 1.2 mm grid
(35 mm scale), every corner as the mean of 5 taps (centre and ± 0.35 cell along both axes), and the four corners around
the point are blended with a smoothstep weight, as a reduced image is read with smooth interpolation. This is a strong,
smooth low-pass at 20 scene reads per pixel. It has no ghost copies of sharp edges (as a fixed tap ring around every
pixel would have). Lab and engine compute the same samples, so the parity is exact. The paint zones are fixed on the
film, like the strokes of one colourist on one print.

## Method

1. Bleed: the lookup point q (µm on the film, long side 36 mm) is moved by `bleed_mm` · (2 n₁ − 1, 2 n₂ − 1), n₁, n₂ =
   value noise of the core (integer hash, cells of 4 mm, streams 71 and 72). The paint zone moves smoothly against the
   outline of the subject, a little more here and a little less there.
2. Scene colour: m = smooth blend of the 4 grid corners around q (each corner the mean of 5 taps of `scene_xyz`),
   rgb = max(XYZ→linear sRGB · m, 0).
3. Paint transmission: T0 = (rgb + ε) / (max(rgb) + ε), ε = 0.005 (scene white Y = 1). The strongest channel passes
   fully; a black scene part gives a neutral paint (nothing to paint there).
4. Concentration: T = T0^`saturation` (Beer–Lambert: the optical density of the paint is proportional to its
   concentration). At 1 the glaze reproduces the chromaticity of the subject on white paper, at 0 it is colourless.
5. Glaze: c_out = c · mix(1, T, w), w = `amount` · clamp(1 − Rs / Y, 0, 1), Y = luminance of the print. Rs = 0.04 is
   the uncoloured surface reflection of the paint layer (Fresnel reflection of a layer with refractive index about 1.5).
   Below Y = Rs the print stays neutral, above it the tint grows towards the highlights.

| Control | Default | Meaning |
|---|---|---|
| `hand_color.amount` | 0 | Coverage of the glaze (0 = off); the look card sets 0.7 |
| `hand_color.saturation` | 0.3 | Paint concentration (1 = colour of the subject, 0 = colourless) |
| `hand_color.bleed_mm` | 1 | How far the paint strays from the outline, mm on the film (35 mm scale) |

- Output: the glaze acts on the print it gets. It is meant for a black-and-white print (paper output, or a monochrome
  process such as `alt_print`, `cyanotype`, `lith`, `collodion`; their print tone stays). The module does not check
  the output kind, like `aging`: on a colour output it tints the colour image too.
- Viewfinder: same computation (`viewfinder: same`). The grid and the noise use the position in the scene image (uv),
  so the paint zones are the same in the viewfinder and in the photo.
- Tests: `test_hand_color.py`, exact parity cases `hand_color` and `hand_color_soft`.
- Limits: no segmentation of objects: the paint follows the colour of the scene, blurred, not the shapes of objects.
  The colour comes from the scene light before the film, so lens effects in `scene.*` (bloom, fringes) do not change
  it. The grid cell (1.2 mm), the noise cell (4 mm) and Rs are own choices, to be tuned by eye.

## Source and License

Hand colouring of photographs (transparent oil and aniline paints, glaze over the print, painting of the light parts):
textbook knowledge of the history and practice of photography. Beer–Lambert law and Fresnel reflection: general
physics. Integer hash lowbias32 (Chris Wellons, hash-prospector, Unlicense) through `value_noise` of the core. Own
implementation based on general expertise. Method implemented independently, no code or text taken over. The code of
the module is the project's own code and is under the repository's license.
