# Module "opalotype": Opalotype (Opalotypie)

A photographic positive on milk glass (opal glass), popular for portraits from the 1860s on. A carbon transfer or a
silver image in collodion or gelatin lies as a thin layer on white, translucent glass. The viewer sees it by reflected
light: the light passes the image layer, is scattered back inside the opal glass and passes the image layer a second
time. Part of the light travels sideways in the glass before it comes back and so leaves through a neighbouring part
of the image. The prints look soft and luminous, with creamy whites that seem to glow from inside. Hook `print.color`,
order 485 (after `daguerreotype` 480, before `autochrome` 500), on the output (linear sRGB); the image becomes a
monochrome positive. The sideways spread needs the image around the point, which a print hook does not see: the hook
`scene.light` (order 920) samples the scene and passes a ratio on (docs/46 §7.4).

- Y = luminance of the output. The image layer has the single-pass transmission t = sqrt(Y): the light passes it
  twice, so an even area reflects t · t = Y, and the tone scale of the output stays.
- Sideways spread: a share s = `soft` of the light leaves through the image around the point. Its transmission there is
  t̄ = sqrt(Y · ρ), ρ = Ȳ / Y(p) the ratio of the mean scene luminance around the point to the scene luminance at the
  point (the film keeps the local ratio of the light, slope 1). Ȳ is the mean over the point and two rings of 6 points
  with the radius R / 2 and R (the outer ring turned by 30°), R = `spread_mm` on the film (35 mm scale).
  Reflectance r = t · ((1 − s) · t + s · t̄). Even areas stay unchanged; next to an edge the dark side gains light and
  the light side loses light: the soft halo of the opal glass.
- t and t̄ are limited to 0.1 … 1: a thin image layer reaches about density 1 per pass (2 in reflection).
- Colour: the opal glass is creamy white (0.90, 0.88, 0.80), the image warm black (r^(0.96, 1, 1.08), slightly more
  absorption in the blue in the dark tones). Own choices from the general appearance, no measured data.
- The result is mixed with `amount`. Only the luminance of the input counts. Deterministic, exact parity.

| Control | Default | Meaning |
|---|---|---|
| `opalotype.amount` | 0 | Share of the opalotype (0 = off) |
| `opalotype.soft` | 0.5 | Share of the light that spreads sideways in the glass (0 = sharp, only t · t) |
| `opalotype.spread_mm` | 0.4 | Radius of the sideways spread, 0.1 … 1.5 mm on the film |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_opalotype.py`, parity cases `opalotype` and `opalotype_wide` (with a crop).
- Limits: the sideways spread is sampled on 13 points (a real opal glass scatters with a smooth kernel); the ratio of
  the scene light stands for the ratio of the output, which holds where the film curve has slope 1 and not in its toe
  and shoulder. No gloss of the glass surface, no hand colouring.

## Source and License

Opalotype (milk-glass positive, carbon transfer and collodion on opal glass, 1860s): public-domain history of
photography. Light diffusion in a turbid slab and the double pass through an absorbing layer (Beer-Lambert): textbook
knowledge of optics. The kernel, the colours and the limits are own choices, no measured data. Own implementation based
on general expertise. Method implemented independently, no code or text taken over. The code of the module is the
project's own code and is under the repository's license.
