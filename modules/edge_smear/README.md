# Module "edge_smear": Vaseline edge (Vaselinerand)

Grease (petroleum jelly) smeared on a clear filter in front of the lens, with the centre left clean: the subject in the
middle stays sharp, the edge of the picture melts into streaks. A soft-focus trick of portrait and glamour photography.
Hook `scene.light`, order 45 (after `prism` 40, before `bas_relief` 50): a filter in front of the lens.

- The grease layer is laid down in strokes and forms fine ridges. Each ridge acts as a weak cylinder lens: it spreads
  the light of a point into a short line. The light at an image point is therefore a line average of the scene around
  it. Light that passes between the ridges stays sharp (share 1 − `amount` · w).
- Grease weight w = smoothstep(clear, clear + 0.35, r), r = distance from the centre relative to the corner of the image
  crop (0 centre, 1 corner, as in `vignette`): clean centre, the layer builds up softly outwards.
- Direction: the radial direction turned by `angle` (0 = streaks from the centre outwards, 90 = streaks in circles
  around the centre). A cylinder lens spreads the light across its ridge, so the streaks run across the ridges of the
  grease; the control sets the direction of the streaks directly, whatever the strokes were.
- Line blur over ± L · w, L = `length_mm` on the film (35 mm scale, long side 36 mm), 16 taps with a per-pixel offset
  from the integer R2 dither of the core (8 in the viewfinder, `viewfinder: approx`). Earlier changes of the light (light
  sources, bloom) are kept with `keep_light` (difference, never below the ratio form).
- Spot filter: tinted glass with a clear centre. The edge is multiplied per channel of linear sRGB by
  1 − w · 0.8 · `color` · (1 − hue colour), the hue colour being the fully saturated colour of `hue`. At most 80 %
  of a channel is lost, so the edge never turns black.
- Deterministic, exact parity.

| Control | Default | Meaning |
|---|---|---|
| `edge_smear.amount` | 0 | Share of the light the grease scatters at the full layer (0 = off) |
| `edge_smear.clear` | 0.4 | Radius of the clean centre, share of the half diagonal of the crop (0 … 0.75; above that the grease would lie almost outside the crop) |
| `edge_smear.length_mm` | 1 | Streak length on the film under the full layer, mm (0.1 … 3) |
| `edge_smear.angle` | 0 | Direction of the streaks, 0 radial … 90 around the centre |
| `edge_smear.color` | 0 | Strength of the tint of the edge glass (0 = colourless) |
| `edge_smear.hue` | 30 | Hue of the edge glass in degrees |

- Viewfinder: 8 instead of 16 taps (`edge_smear_scene_light_viewfinder`).
- Tests: `test_edge_smear.py`, parity cases `edge_smear` and `edge_smear_tinted` (with an image crop).
- Limits: the streaks have one length per point (no random variation of the strokes), no refraction that shifts the
  image as a whole.

## Source and License

Petroleum jelly on a filter as a soft-focus and edge-blur trick, centre-spot filters: general knowledge of portrait and
cinema photography of the 20th century. Line spread of a cylinder lens (a ridge of grease): textbook geometric optics.
The softness of the edge, the 80 % limit of the tint and the ranges are own choices, no measured data. Own
implementation based on general expertise. Method implemented independently, no code or text taken over. The code of
the module is the project's own code and is under the repository's license.
