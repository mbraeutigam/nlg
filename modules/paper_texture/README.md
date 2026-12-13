# Module "paper_texture"

Paper texture (wave N2, docs/33 L3): relief of the paper surface under incident light from the top left, as a factor on
the output. The module hooks into `aging.color` (order 200, after fading and yellowing `aging`, before the dust
`dust`) and computes

    h(q) = 0.65 · vnoise(q / s) + 0.35 · vnoise(q / (0.37 · s)),   s = max(size, 5)
    c' = c · (1 + 0.12 · strength · (h(um) − h(um − 0.3 · s)))

um is the position on the film in µm (pixel center · µm per pixel, `f.geo.z`), hence the same size in viewfinder and
photo. `vnoise` and `hash12` (sine hash) are free helper functions of the core (`film_common.glsl`). Source: the
project's own formula, without third-party code, text or figures.

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `paper_texture.amount` | 0 | Strength of the relief (0 … 1; 0 = off) | `paperTexture` (index 34) |
| `paper_texture.size_um` | 80 | Structure size in µm on the film (at least 5) | `textureUm` (index 35) |

## Kinds 1 to 3: watercolour paper, Japanese paper, canvas (docs/50 §11 #48 to #50)

`paper_texture.kind` (0 … 3, rounded) selects the substrate. Kind 0 is the photo paper above, unchanged
(`[0].w` = 0 as before, lab output digest unchanged). Every kind uses its own height h and the same relief under light
from the top left, factor 1 + k · strength · (h(um) − h(um − 0.3 · s)). The texture size s means grain, fibre size or
thread spacing.

- **1 watercolour paper.** Coarse, rounded grain: h = 0.7 · vnoise(um / s) + 0.3 · vnoise(um / 0.45 s), relief k = 0.18.
  Watercolour paper is unsized or lightly sized and rough; ink or emulsion runs off the peaks into the hollows. The ink
  density D = −log10 c is scaled by 1 + 0.4 · strength · (0.5 − h(um)): c' = c^(1 + 0.4 · strength · (0.5 − h)). Deep
  hollows get more ink, peaks less; the white paper (c = 1, no ink) shows only the relief. h has the mean 0.5, so the
  ink is redistributed, not added.
- **2 Japanese paper.** Thin paper of long bast fibres. Three layers of value noise stretched along three directions
  120° apart (cells 6 s along the fibre and 0.5 s across it, bent by a slow noise of 1.5 cells), each thresholded with
  smoothstep(0.75, 0.92), summed and clipped to 1: the fibre cover F. The fibres stand up (relief k = 0.12) and, because
  the paper is thin and slightly translucent, fibre bundles reflect more and the thin paper between them less:
  factor 1 + 0.15 · strength · (F − 0.183). 0.183 is the mean of F (measured on 2 · 10⁵ random points, test
  `test_fibre_mean`), so the paper white stays on average.
- **3 canvas.** Photo emulsion on a plain-weave canvas with thread spacing s: in cells with even i + j the vertical
  thread lies on top, otherwise the horizontal one; across the thread a sine profile, along it the thread rises and
  falls (0.4 + 0.6 · sin). The thread thickness varies slowly (0.8 + 0.4 · vnoise(um / 5 s)). Relief k = 0.3.
- Parity stays statistical (sine hash). No permanent parity case: the frozen list of parity cases
  (`lab/tests/test_module_parity.py`) does not accept new cases of existing modules. Temporary `stats` cases
  (strength 0.8; kinds 1 and 3 at 900 µm, kind 2 at 300 µm, so that the chart holds many fibres) ran on the emulator
  and were removed again. Japanese paper and canvas passed. Watercolour matched in spread (at most 2.7 % apart) and
  autocorrelation (at most 0.015 apart), but failed the plausibility check "mean factor within 0.1 standard deviations
  of 1" of `check_parity_stats` for dark films (mean 1.040 in engine and lab alike, sd 0.18): the ink is moved in
  density, and a density change symmetric about 0 raises the mean linear value (Jensen's inequality). That check
  assumes a pure relief; it is not a difference between engine and lab.
- The card of the module is hand-written (`ui: own`, `LookModules.kt`): chips for the kind appear below the strength while
  the strength is above 0. Their names come from the help text of `kind`.

| Control | Default | Meaning |
|---|---|---|
| `paper_texture.kind` | 0 | 0 photo paper, 1 watercolour paper, 2 Japanese paper, 3 canvas |

- `stage.glsl`: `paper_texture_aging_color`, `reads: [frame.geo]`. Uniforms
  `mod_paper_texture[0] = (on = strength > 0, strength, size, 0)`.
- `engine.cpp`: `pack_paper_texture` (formerly `age2.yz` in `FilmPass::update`).
- Viewfinder like photo (`viewfinder: same`).
- `lab.py`: `aging_color(c, ctx, u)` and `factor`, with `hash12`/`vnoise` from `nlglab.masks` in float32.
- Parity is **statistical**: the GPU rounds the sine hash differently from numpy, individual pixels deviate. The cases
  `paper_texture` (`amount 0.8`, `size_um 80`) and `paper_texture_coarse` (`size_um 900`, about 11 pixels per feature)
  carry `"compare": "stats"`. What is checked is the factor Σ output / Σ output(`standard`) per pixel (`factor_stats`,
  `stats_mismatch` in `lab.py`, `check_parity_stats` in the engine):
  - mean per side at most 0.1 standard deviations from 1 (plausibility);
  - standard deviation at most 2 % relative (coarse: 5 %, because it already varies by 1 % between two random images
    with few large features) from the engine;
  - autocorrelation at the offsets `STAT_LAGS` (1, 0), (0, 1), (3, 3), (3, −3) at most 0.05 in absolute value. The
    first two measure the size of the structure, the diagonals the direction of the relief. A fully reversed offset
    yields the same image shifted and negated and cannot be detected with second-order statistics.
- Tests: `test_paper_texture.py` (lab, float32 against float64; kinds: kind 0 equals the default, fibre mean, every kind
  changes a 192 px image and keeps the mean factor, watercolour ink collects in the hollows, fibres are long and point
  in several directions, canvas is a regular weave, float32 against float64 statistics), device test `n2_texture_dust_scratches`,
  `golden_pipeline` (cases `aging`, `everything`; deterministic on the device).

## Source and License

The project's own formula (docs/33 L3). Kinds 1 to 3: general knowledge of papermaking (watercolour paper, Japanese
bast-fibre paper) and of plain weave; formulas and constants are own work. `vnoise` and `hash12` are helper functions of the core. Own implementation based on general expertise. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license.
