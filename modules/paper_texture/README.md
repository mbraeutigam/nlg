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
- Tests: `test_paper_texture.py` (lab, float32 against float64), device test `n2_texture_dust_scratches`,
  `golden_pipeline` (cases `aging`, `everything`; deterministic on the device).

## Source and License

The project's own formula (docs/33 L3). `vnoise` and `hash12` are helper functions of the core. Own implementation based on general expertise. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license.
