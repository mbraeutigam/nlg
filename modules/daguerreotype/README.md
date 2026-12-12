# Module "daguerreotype": Daguerreotype (Daguerreotypie)

The first practical photographic process (1839). A silvered copper plate is polished to a mirror, made light-sensitive
with iodine (and bromine) vapour, exposed in the camera and developed over mercury vapour. The image is a direct
positive without a negative. Hook `print.color`, order 480 (after `gravure` 470, before `autochrome` 500).

- The silver iodide of the plate is sensitive mainly to blue and violet: red and yellow render dark.
- The highlights are fine particles of a silver-mercury amalgam that scatter light diffusely. The shadows are the bare
  polished silver: a mirror that reflects the dark room in front of the plate and therefore looks blue-black.
- Old plates tarnish. Sulfide films grow from the edge of the mat (where air reaches the plate) and show thin-film
  interference colours: straw and brown, then purple, then blue.

## Method

1. Sensitivity: S = clamp(dot(w, c), 0, 1) with the blue weights w = (0.00, 0.12, 0.88) on the linear output. The
   weights are the same as those of the collodion plate (`collodion`, ortho 0) and come from one place: `PLATE_W_BLUE`
   in `engine/shaders/film_common.glsl` and `plate_weights` in `lab/nlglab/effects/plate.py`.
2. Image: o = mix(mirror, silver, S), mirror = (0.010, 0.013, 0.022) (dark room in the polished silver), silver =
   (0.78, 0.80, 0.82) (diffuse silver-mercury particles, cool neutral). Linear sRGB, own choices.
3. Tarnish (`tarnish` > 0): relative film thickness t = tarnish · exp(−e / 0.12) · (0.75 + 0.5 n), e = distance to the
   nearest edge of the frame (the mat opening) over the short half side, n = value noise of the core in cells of
   2.5 mm on the film (irregular front of the tarnish). Optical path difference OPD = 0.4 µm · t (about 2 n d for a
   sulfide film of index ≈ 2 and up to 0.1 µm thickness). Reflectance per channel by two-beam interference
   R = 1 − 0.6 · sin²(π · OPD / λ), mean over λ · (0.95, 1, 1.05) with λ = 0.610, 0.550, 0.465 µm, times the absorption
   of the film 1 − 0.25 t. Thin films take blue away first (straw, brown), thicker ones red and green (purple, blue).
   Only a band at the edge, no rings over the image.
4. Result mixed with `amount`.

| Control | Default | Meaning |
|---|---|---|
| `daguerreotype.amount` | 0 | Share of the daguerreotype (0 = off) |
| `daguerreotype.tarnish` | 0.3 | Thickness of the tarnish film at the edge of the mat (0 = clean plate) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_daguerreotype.py`, exact parity cases `daguerreotype` and `daguerreotype_crop` (crop 0.8 × 1).
- **Open: mirror reversal.** A daguerreotype is mirror-reversed (no negative in between). docs/50 P7 plans a `mirror`
  switch, off by default. A module cannot mirror the image: a mirror in a hook would misplace the earlier remapping,
  bloom and depth effects. It belongs to the output orientation (mirrored orientation in the development, mirrored
  viewfinder), outside the module. The user decides whether and where to build it (same question as `redscale`).
- Limits: the sensitivity is taken from the output colour, not from the light on the plate (like `two_color`). The
  viewing angle (positive or negative look of the mirror) is not simulated.

## Source and License

Daguerreotype (iodized silver plate, mercury development, amalgam particles, mirror-reversed direct positive,
tarnish): textbook knowledge of the history of photography. Thin-film interference (two-beam approximation): general
optics. Integer hash lowbias32 (Chris Wellons, hash-prospector, Unlicense) through `value_noise` of the core. Colours
and thicknesses are own choices. Own implementation based on general expertise. Method implemented independently, no
code or text taken over. The code of the module is the project's own code and is under the repository's license.
