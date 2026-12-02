# Module "split_tone"

Split toning: toning of the finished image according to its brightness Y (linear), shadows and highlights each with
their own hue. The module hooks into `print.color` (order 200, after the highlights `highlights`, before matte
`matte`) and computes

    w = smoothstep(−2.5, 2.5, log2(Y / 0.18) − center),  w = mix(w, highlights ? 1 : 0, |e|)
    t = c · (1 + mix(lo, hi, w)),  t = max(t, 0) · Y / Y(t),  c' = mix(t, c, smoothstep(0.9, 1, Y))

lo and hi are per channel `strength · (f / Y(f) − 1)` with f = 0.5 + 0.5 · hue (HSV with S = V = 1), i.e. a half
saturated color with brightness 1. The brightness stays, black and white stay (toward white the toning fades out).
Balance b (−2.5 … +2.5): up to |b| = 1.5 it shifts the center by −b stops (share of shadows 80 … 20 %), beyond
that the toning blends with e = (|b| − 1.5) / 1 into a uniform one (|b| = 2.5: entirely highlight or shadow color).
Also on black-and-white paper. Source: the project's own formula, without third-party code, text or figures.

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `split_tone.shadow_hue` | 220 | Hue of the shadows (degrees) | `splitShadowHue` (index 47) |
| `split_tone.shadow` | 0 | Strength in the shadows (0 … 1; 0 = off) | `splitShadow` (index 48) |
| `split_tone.high_hue` | 45 | Hue of the highlights (degrees) | `splitHighHue` (index 49) |
| `split_tone.high` | 0 | Strength in the highlights (0 … 1; 0 = off) | `splitHigh` (index 50) |
| `split_tone.balance` | 0 | Balance (−2.5 … +2.5) | `splitBalance` (index 51) |

- `stage.glsl`: `split_tone_print_color`. Uniforms `mod_split_tone[0] = (on, 0, 0, 0)`, `[1] = (lo r, g, b, center)`,
  `[2] = (hi r, g, b, 2 + e)` (e with the sign of the balance); on = shadows > 0 ∨ highlights > 0.
- `engine.cpp`: `pack_split_tone` with `kSplitBalanceStops`, `kSplitBalanceShift`, `kSplitBalanceMax` (formerly
  `split_lo`/`split_hi` in `FilmPass::update`).
- Viewfinder like photo (`viewfinder: same`).
- `lab.py`: `print_color(c, ctx, u)` and `tone_factor`; until Plan 2b the computation lived in `preview.py`
  (`split_tone`, `tone_factor`).
- Tests: `test_split_tone.py` (lab), parity cases `split_toning` (balance 0.5) and `split_toning_full` (balance −2.5),
  device test `lens_split_toning`, `golden_pipeline` (cases `all_on`, `tiled`, `everything`).

## Source and License

The project's own formula. Own implementation based on general expertise. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license.
