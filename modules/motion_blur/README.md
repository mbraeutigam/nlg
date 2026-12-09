# Module "motion_blur": Motion blur

Camera shake or panning: the image moves on the film during the exposure. For a uniform motion along a straight line the
exposure is the mean of the scene along that path (a box blur in one direction). A flash on the second shutter curtain
adds a sharp image at the end of the path. Hook `scene.light`, order 20, on the light after the lens.

- Image shift s(t) = (t − 0.5) · path, t ∈ [0, 1], path = length · (cos angle, sin angle) as a fraction of the long side.
  The light at p is the mean of the scene at p − s(t); the blur is centered on the image point.
- Rear flash: (1 − flash) · mean + flash · scene at p − s(1). The sharp image lies half the path ahead in the direction
  of motion.
- Earlier changes of the light (haze, light sources) are kept with `keep_light` (difference, never below the ratio form; `film_common.glsl`). The blur therefore
  acts on the unchanged scene; the changes of earlier modules are not blurred.
- Parallax: a camera that moves sideways (photo from a car or train) shifts a point in proportion to its inverse depth.
  With a depth map (`scene_depth(p)` ≥ 0, 1 = near) the path at p is path · mix(1, z, parallax): near objects move by
  the full length, far ones by (1 − parallax) of it. The gather uses the path of the pixel itself, like a post-process
  blur from a velocity buffer. Without a depth map the path stays uniform. The module reads `scene.depth`
  (`depth_when: parallax`, docs/46 §5.3), so the app estimates the depth while the parallax is on.
  Uniform layout: `mod_motion_blur[0].z` = parallax.
- Samples: 16 in the photo, 8 in the viewfinder (`viewfinder: approx`, `motion_blur_scene_light_viewfinder`). At long
  paths in large photos the taps are several pixels apart, which can show steps in fine bright details.

| Control | Default | Meaning |
|---|---|---|
| `motion_blur.length` | 0 | Length of the path as a fraction of the long side (0 = off, up to 0.1) |
| `motion_blur.angle` | 0° | Direction of the motion (0 = right, 90 = down) |
| `motion_blur.flash` | 0 | Share of the sharp flash image at the end of the path |
| `motion_blur.parallax` | 0 | Share of the depth dependence of the path (0 = panned, uniform; 1 = far objects do not move) |

- Tests: `test_motion_blur.py` (including `test_parallax_blurs_near_objects_more_than_far_ones` and
  `test_parallax_without_depth_map_is_uniform`), parity cases `motion_blur` and `motion_blur_parallax` (length 0.05,
  angle 0, flash 0, parallax 1.0, frame depth 0.9).

## Source and License

Exposure as the time integral of the image irradiance during a uniform motion (box kernel), general optics and
photography textbook knowledge in the public domain. Parallax: the image shift is focal length · camera translation /
depth, basic projective geometry and textbook knowledge. Blurring with the path of the pixel itself is long-known
real-time graphics practice (motion blur from a velocity buffer, e.g. GPU Gems 3, ch. 27, 2007), named only as prior
art. Own implementation based on general expertise. Method implemented
independently, no code or text taken over. The code of the module is the project's own code and is under the
repository's license.
