# Module "tone_line": Tone line (Tonlinie)

Tone-line process of the darkroom: a photograph becomes an outline drawing. The negative and a film positive of the
same contrast are laid together in exact register. Seen straight on, the two densities add up to one even, opaque tone.
Under oblique light, which turns around the sandwich during the exposure, light slips past at every edge of the subject
and exposes a thin line on line film. Hook `scene.light`, order 55 (after `bas_relief` 50, before `misregister` 100).

- Sandwich: the negative transmits 1 / (Y + ε), the positive Y + ε (slope 1 each). The films are apart by the thickness
  of the base, so light from the direction k passes the negative at p − d_k and the positive at p. Relative to an even
  area the light behind the sandwich is S = (Y(p) + ε) · mean_k 1 / (Y(p − d_k) + ε), 12 directions around the circle.
  S is 1 in even areas, dark or bright, and grows above 1 on the bright side of an edge within the distance |d|.
- |d| = `width_mm` on the film (35 mm scale, long side 36 mm) = thickness of the base times the tangent of the slant.
- Line film: a = smoothstep(t, t + 0.8, log2 S) with t = `threshold` in EV, so only steps above the threshold give a
  line and the line is nearly black or absent. At a straight edge with a step of E stops about half of the directions
  see the dark side, so S is about (1 + 2^E) / 2 at most: t = 0.4 needs a step of about 0.7 EV.
- The output is the final print of the process (the line film printed or copied once more): black lines on white, with
  the density 1.7 · a, so the soft side of a line fades like a film density and not linearly in the light. The
  white is the white of the scene light (Y = 1) as for the airlight of `haze`, so the film renders it neutral.
- ε = 0.03: base fog of the two films; it also keeps noise in deep shadows from drawing lines.
- Why not a kind of `bas_relief`: both use a sandwich of negative and positive, but the tone line has light from all
  sides (`bas_relief.angle` would do nothing) and needs the step to line film with its own threshold.
- Deterministic, exact parity.

| Control | Default | Meaning |
|---|---|---|
| `tone_line.amount` | 0 | Share of the line drawing (0 = off, 1 = lines only) |
| `tone_line.width_mm` | 0.12 | Line width on the film in mm (0.02 … 0.4) |
| `tone_line.threshold` | 0.4 | Brightness step in EV from which a line appears (0.2 … 2) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_tone_line.py`, parity cases `tone_line` and `tone_line_soft`.
- Limits: the sandwich is read from the scene before the hooks (`scene_xyz`), so haze, motion blur, zoom and prism
  (orders below 55) do not move the lines.

## Source and License

Tone-line process (negative and positive in register, turned under oblique light onto line film): public-domain
darkroom technique, described in general photographic textbooks of the 20th century. Transmission of a film as a power
of the exposure and Beer-Lambert for stacked films: textbook sensitometry. ε, the width of the line-film step and the
ranges are own choices, no measured data. Own implementation based on general expertise. Method implemented
independently, no code or text taken over. The code of the module is the project's own code and is under the
repository's license.
