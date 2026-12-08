# Module "zoom_burst": Zoom burst

Zooming during the exposure: the magnification changes while the shutter is open, so every point of the scene draws a
streak towards or away from the zoom center. Hook `scene.light`, order 30, on the light after the lens.

- The magnification falls linearly with the time: m(t) = 1 − k · t, t ∈ [0, 1], k = `amount`. The light at p is the mean
  of the scene at c + (p − c) · m(t) around the center c. A scene point at distance r from c draws a streak from r to
  r / (1 − k) outwards; the center stays sharp.
- Center (`center_x`, `center_y`) in uv of the image crop, converted to uv of the scene image with the crop.
- Earlier changes of the light (haze, light sources, motion blur) are kept: out = xyz + (result − scene_xyz(p)). The
  zoom acts on the unchanged scene; the changes of earlier modules are not streaked.
- Samples: 16 in the photo, 8 in the viewfinder (`viewfinder: approx`, `zoom_burst_scene_light_viewfinder`). Far from
  the center the taps are several pixels apart, which can show steps in fine bright details.

| Control | Default | Meaning |
|---|---|---|
| `zoom_burst.amount` | 0 | Change k of the magnification during the exposure (0 = off, up to 0.5) |
| `zoom_burst.center_x` | 0.5 | Zoom center in the image crop (0 left … 1 right) |
| `zoom_burst.center_y` | 0.5 | Zoom center in the image crop (0 top … 1 bottom) |

- Tests: `test_zoom_burst.py`, parity case `zoom_burst`.

## Source and License

Exposure as the time integral of the image irradiance while the image scale changes (geometric optics), general optics
and photography textbook knowledge in the public domain. Own implementation based on general expertise. Method
implemented independently, no code or text taken over. The code of the module is the project's own code and is under
the repository's license.
