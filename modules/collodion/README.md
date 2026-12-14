# Module "collodion": Wet plate

Wet-plate collodion (tintype, ambrotype): silver iodide and bromide in a collodion layer are sensitive only to UV and
blue light (below about 500 nm) and almost blind to green and red. Skin and red objects turn dark, a blue sky turns
white. Hook `exposure.light`, order 200, on the light before the exposure (after the vignette).

- Sensitivity on linear sRGB: S = dot(w, rgb), w = mix(w_blue, w_ortho, ortho) with w_blue = (0.00, 0.12, 0.88) and
  w_ortho = (0.02, 0.48, 0.50). Each w sums to 1, so neutral gray keeps its exposure. The weights are a simple analytic
  choice from the documented sensitivity ranges (collodion: blue; orthochromatic: blue and green, blind to red), not
  measured spectral curves. They are shared with the daguerreotype: `PLATE_W_BLUE`, `PLATE_W_ORTHO` in
  `engine/shaders/film_common.glsl` and `plate_weights` in `lab/nlglab/effects/plate.py`.
- The light becomes neutral light (D65 white) of luminance S, so the film renders it monochrome; mixed with `amount`.
- One emulsion, one image: the plate has no dye layers. On a film with lateral chromatic aberration the module
  `lateral_ca` therefore moves the wavelength distribution of each layer by `amount` to that of the plate (blue, with
  `ortho` blue and green; frame entry `plate` from `plate()` in `lab.py`, `ca_plate` in its `engine.cpp`). With `amount` 1
  there is a single displaced image: edges get softer, not colored.
- Hook `print.color`, order 50, before highlights, split toning and toning: the output becomes neutral gray of the same
  luminance, mixed with `amount`. The color balance of the film (Warm 400, Neon 400) does not tint the plate, later
  modules still color it, also the split toning that the Neon films bring along. Black-and-white paper is left as it is:
  it is monochrome, and its color comes from the paper and its toning.
- Longer exposure in low light (`auto_exposure`): the plate hardly sees lamp light, so a night photo would sink into black.
  The engine measures how much light the plate is missing and gives it to the module as the input `dim_ev`: D = log2(0.18 /
  P) + log2(Y / P). P and Y are the center-weighted geometric means (`grid_meter`, docs/22) of the light that the plate and
  the eye see. The second term counts the color of the light once more: the app lifts a night photo to middle gray for the
  eye, so the darkness alone hardly tells it from a day photo. The light is multiplied by 2^(auto_exposure · clamp(1.25 ·
  (D − 1.5), 0, 1.7)). It only gets more, never less; below D = 1.5 (daylight) nothing changes. 1.7 EV is the limit, so the
  noise of a night photo stays believable. Formula in `nlglab/effects/plate.py` and `engine/src/film/plate.h`.
- The value belongs to the whole scene: preview image, region at full resolution and development use the same one
  (`develop/plate_light.h`). The viewfinder measures its camera image in the same way and smooths the value (0.3 s). A burst
  is measured once, on its first frame. If the wet plate and the photo booth (`sequence`) are both on, the control of the
  wet plate counts.
- Plate edge: the poured plate is thinner at its border. The light falls from 1 to 0.1 towards the border of the image
  crop over the width 0.06 · edge · (1 + 0.6 · n) of the long side; n is a fixed sum of three sines of the position, so the
  boundary is wavy and fully deterministic (exact parity).

| Control | Default | Meaning |
|---|---|---|
| `collodion.amount` | 0 | Share of the collodion sensitivity (0 = off) |
| `collodion.ortho` | 0 | 0 = blue only (collodion), 1 = orthochromatic (blue and green) |
| `collodion.edge` | 0.5 | Irregular dark plate border (0 = none); acts only with amount > 0 |
| `collodion.auto_exposure` | 0 | Longer exposure in low light: 0 = never, 1 = up to 1.7 EV |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_collodion.py` (also: no color at edges near the corner on a film with lateral CA, neutral on the output
  kinds, longer exposure), parity cases `collodion`, `collodion_dim` (missing light as a number), `collodion_ca` and
  `collodion_ca_half`, device tests `lens_collodion_no_color_fringes` (photo and viewfinder), `plate_*` and
  `viewfinder_plate_exposes_like_photo`.

## Source and License

Collodion process of F. Scott Archer (1851) and the blue sensitivity of silver halides without sensitizing dyes;
orthochromatic sensitization by dyes after H. W. Vogel (1873). General history and chemistry of photography, public
domain knowledge. Own implementation based on general expertise; the sensitivity weights are an analytic approximation,
no measured data. Method implemented independently, no code or text taken over. The code of the module is the project's
own code and is under the repository's license.
