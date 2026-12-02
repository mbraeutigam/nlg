# Module "highlights"

Highlights: shoulder of the output over the brightness Y (linear), the hue stays. The module hooks into
`print.color` (order 100, before split toning `split_tone` and matte `matte`) and computes

    t = (Y − 0.18) / 0.82,   Y' = Y + k · t · (1 − t) · 0.82,   c' = c · Y' / Y   (only for 0.18 < Y < 1)

with k = 0.3 · clamp(amount, −3, 3). Middle gray and white stay, in between it gets brighter (k > 0) or darker
(k < 0). For |k| < 1 the curve stays monotonically increasing. Source: the project's own formula, without third-party
code, text or figures.

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `highlights.amount` | 0 | Shoulder of the output (−3 … +3; 0 = like the film) | `highlights` (index 45) |

- `stage.glsl`: `highlights_print_color`. Uniforms `mod_highlights[0] = (on = amount ≠ 0, k, 0, 0)`.
- `engine.cpp`: `pack_highlights` (formerly `out_kind.w` in `FilmPass::update`; the field is now free).
- Viewfinder like photo (`viewfinder: same`).
- `lab.py`: `print_color(c, ctx, u)`; until Plan 2b the computation lived in `preview.py` (`highlights`).
- Tests: `test_highlights.py` (lab), parity case `highlights` (`highlights.amount 2`), device test `lens_highlights`,
  `golden_pipeline` (cases `print`, `everything`).

## Source and License

The project's own formula. Own implementation based on general expertise. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license.
