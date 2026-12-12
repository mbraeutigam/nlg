# Module "light_rays": Light rays (Lichtstrahlen)

Crepuscular rays: sunlight scattered by haze, dust or mist along shafts that pass through gaps between clouds, trees or
buildings. In perspective the parallel shafts radiate from the sun. Hook `scene.light`, order 15 (after `ground_fog`
12, before `motion_blur` 20): scattering in the air, before the lens.

- A point of the image lies in a lit shaft if the line of sight passes through air that the sun reaches. In the image
  this is the line from the point towards the sun: where the line crosses a gap (bright sky, the sun) the air on it is
  lit, where it crosses an occluder (dark cloud, foliage) it is in shade. The module traces n points on the line
  q = p + (s − p) · `length` · (i + j) / n and adds the mean of the highlights h(q) = scene(q) · max(Y − T, 0) / Y
  (only the part above the threshold T = `threshold`, in the colour of the light). Because the line from a far point
  is longer, the mean falls off by itself as 1 / distance from the sun, like the forward peak of the scattering.
- `length` < 1 stops the line part of the way to the sun: shorter rays behind each gap.
- Haze in front of the point: the scattered light grows with the length of air in front of the object,
  f = 1 − exp(−0.3 · d), d = 1 / max(z, 0.1) from the depth map of the scene (`scene.depth`, z = 1 near). Near objects
  get a quarter of the light, the sky nearly all. Without a depth map f = 1. `depth_when: amount`.
- Light added: xyz + `amount` · f · mean h. No light is taken away, the occluders stay as they are.
- The sun is given in the upright image crop (`sun_x` from the left, `sun_y` from the top). The film pass runs on the
  sensor image, so the module needs the EXIF orientation. It reads the input `haze.orientation`, which the app sets in
  the development and in the viewfinder for `haze` and `ground_fog`; the module has no input of its own because the app
  sets inputs by name only for those two. In the lab, `orientation` is a frame key for all modules.
- Taps: 32 in the photo, 12 in the viewfinder (`viewfinder: approx`), offset per pixel by the integer R2 dither of the
  core, so the sampling steps turn into fine noise instead of copies of the gap.
- Deterministic, exact parity.

| Control | Default | Meaning |
|---|---|---|
| `light_rays.amount` | 0 | Brightness of the rays (0 = off, up to 2) |
| `light_rays.threshold` | 1 | Scene brightness from which a part of the image casts rays (1 = white, 0.25 … 3) |
| `light_rays.length` | 0.6 | Length of the rays as a share of the way to the sun (0.1 … 1) |
| `light_rays.sun_x` | 0.5 | Sun position in the upright frame, 0 left … 1 right |
| `light_rays.sun_y` | 0.3 | Sun position in the upright frame, 0 top … 1 bottom |

- Viewfinder: 12 instead of 32 taps (`light_rays_scene_light_viewfinder`).
- Tests: `test_light_rays.py`, parity cases `light_rays` and `light_rays_depth` (input `bright`, with depth map, crop
  and orientation 6).
- Limits: the sun is set by hand (no detection); a sun outside the frame is not possible (range 0 … 1); no shadow
  rays from occluders darker than the haze, no colour of the scattering (the shafts have the colour of the highlights).

## Source and License

Crepuscular rays as light scattered along shafts between shadows, the perspective convergence towards the sun and the
growth of the airlight with the distance (Koschmieder 1924, as in `haze`): textbook atmospheric optics. Gathering the
bright parts along the line towards the source in the image plane is the general idea of screen-space light scattering
as described in computer-graphics textbooks; the weights, the haze factor and the ranges are own choices, no measured
data. Own implementation based on general expertise. Method implemented independently, no code or text taken over. The
code of the module is the project's own code and is under the repository's license.
