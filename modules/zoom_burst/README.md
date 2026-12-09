# Module "zoom_burst": Zoom burst

Zooming during the exposure: the magnification changes while the shutter is open, so every point of the scene draws a
streak towards or away from the zoom center. Hook `scene.light`, order 30, on the light after the lens.

- The magnification falls linearly with the time: m(t) = 1 − k · t, t ∈ [0, 1], k = `amount`. The light at p is the mean
  of the scene at c + (p − c) · m(t) around the center c. A scene point at distance r from c draws a streak from r to
  r / (1 − k) outwards; the center stays sharp.
- Center (`center_x`, `center_y`) in uv of the image crop, converted to uv of the scene image with the crop.
- Earlier changes of the light (haze, light sources, motion blur) are kept with `keep_light` (difference, never below the ratio form; `film_common.glsl`). The
  zoom acts on the unchanged scene; the changes of earlier modules are not streaked.
- Dolly: a camera that moves forward during the exposure (instead of zooming) changes the scale of a point in
  proportion to its inverse depth. With a depth map (`scene_depth(p)` ≥ 0, 1 = near) k at p is k · mix(1, z, dolly):
  near objects streak by the full amount, far ones by (1 − dolly) of it. The gather uses the k of the pixel itself,
  like `motion_blur.parallax`. Without a depth map the streaks stay uniform. The module reads `scene.depth`
  (`depth_when: dolly`, docs/46 §5.3), so the app estimates the depth while the dolly is on.
  Uniform layout: `mod_zoom_burst[1].x` = dolly.
- Samples: 16 in the photo, 8 in the viewfinder (`viewfinder: approx`, `zoom_burst_scene_light_viewfinder`). Far from
  the center the taps are several pixels apart, which can show steps in fine bright details.

| Control | Default | Meaning |
|---|---|---|
| `zoom_burst.amount` | 0 | Change k of the magnification during the exposure (0 = off, up to 0.5) |
| `zoom_burst.center_x` | 0.5 | Zoom center in the image crop (0 left … 1 right) |
| `zoom_burst.center_y` | 0.5 | Zoom center in the image crop (0 top … 1 bottom) |
| `zoom_burst.dolly` | 0 | Share of the depth dependence of the scale change (0 = zoom, uniform; 1 = far objects keep their scale) |

- Tests: `test_zoom_burst.py` (including `test_dolly_streaks_near_objects_more_than_far_ones` and
  `test_dolly_without_depth_map_is_uniform`), parity cases `zoom_burst` and `zoom_burst_dolly` (amount 0.15, center
  0.4, 0.6, dolly 1.0, frame depth 0.9).

## Source and License

Exposure as the time integral of the image irradiance while the image scale changes (geometric optics), general optics
and photography textbook knowledge in the public domain. Dolly: the image scale of a point is focal length / depth, so a
camera translation along the axis changes it in proportion to the inverse depth, basic projective geometry and textbook
knowledge. Own implementation based on general expertise. Method
implemented independently, no code or text taken over. The code of the module is the project's own code and is under
the repository's license.
