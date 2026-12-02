# Module "matte"

Matte: raised black of the output, white stays. The module hooks into `print.color` (order 300, after the highlights
`highlights` and the split toning `split_tone`) and computes

    c' = m + (1 − m) · c,   m = 0.04 · clamp(amount, 0, 1)

amount 1 sets black to 0.04 linear (sRGB ≈ 56/255). Source: the project's own formula, without third-party code, text
or figures.

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `matte.amount` | 0 | Black lift (0 … 1; 0 = off) | `matte` (index 52) |

- `stage.glsl`: `matte_print_color`. Uniforms `mod_matte[0] = (on = m > 0, m, 0, 0)`.
- `engine.cpp`: `pack_matte` with `kMatteBlack` (formerly `matte.x` in `FilmPass::update`).
- Viewfinder like photo (`viewfinder: same`).
- `lab.py`: `print_color(c, ctx, u)`; until Plan 2b the computation lived in `preview.py` (`matte`).
- Tests: `test_matte.py` (lab), parity case `matte` (`matte.amount 1`), `golden_pipeline` (cases `print`,
  `everything`).

## Source and License

The project's own formula. Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the repository's license.
