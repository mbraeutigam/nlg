# Module "motion_blur": Motion blur

Camera shake or panning: the image moves on the film during the exposure. For a uniform motion along a straight line the
exposure is the mean of the scene along that path (a box blur in one direction). A flash on the second shutter curtain
adds a sharp image at the end of the path. Hook `scene.light`, order 20, on the light after the lens.

- Image shift s(t) = (t − 0.5) · path, t ∈ [0, 1], path = length · (cos angle, sin angle) as a fraction of the long side.
  The light at p is the mean of the scene at p − s(t); the blur is centered on the image point.
- Rear flash: (1 − flash) · mean + flash · scene at p − s(1). The sharp image lies half the path ahead in the direction
  of motion.
- Earlier changes of the light (haze, light sources) are kept: out = xyz + (result − scene_xyz(p)). The blur therefore
  acts on the unchanged scene; the changes of earlier modules are not blurred.
- Samples: 16 in the photo, 8 in the viewfinder (`viewfinder: approx`, `motion_blur_scene_light_viewfinder`). At long
  paths in large photos the taps are several pixels apart, which can show steps in fine bright details.

| Control | Default | Meaning |
|---|---|---|
| `motion_blur.length` | 0 | Length of the path as a fraction of the long side (0 = off, up to 0.1) |
| `motion_blur.angle` | 0° | Direction of the motion (0 = right, 90 = down) |
| `motion_blur.flash` | 0 | Share of the sharp flash image at the end of the path |

- Tests: `test_motion_blur.py`, parity case `motion_blur`.

## Source and License

Exposure as the time integral of the image irradiance during a uniform motion (box kernel), general optics and
photography textbook knowledge in the public domain. Own implementation based on general expertise. Method implemented
independently, no code or text taken over. The code of the module is the project's own code and is under the
repository's license.
