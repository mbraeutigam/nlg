# Module "aging"

Fading of the dyes and yellowing of the paper (wave N2, docs/33). The module hangs on the hook `aging.color`
(order 100, before the paper texture `paper_texture` and the dust `dust`) and computes on the finished output (linear)

    c' = max(c, 0)^(1 − 0.6 · a · share)   (fading, a = fade)
    c'' = c' · mix(1, (1; 0.95; 0.80), v)   (yellowing, v = yellowing)

The share per dye (cyan → red, magenta → green, yellow → blue) depends on the storage: dark (1; 0.35; 0.9),
there cyan and yellow go (red/magenta cast); in light (0.4; 1; 0.8), there magenta goes (green/cyan cast). At most
60 % density loss, because without any dye dark gray would turn into a pure color. Source: the project's own formula,
without third-party code, text or figure.

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `aging.fade` | 0 | Fading (0 … 1; 0 = off) | `fade` (index 31) |
| `aging.fade_light` | 0 | Storage: < 0.5 dark, ≥ 0.5 in light | `fadeLight` (index 32) |
| `aging.yellowing` | 0 | Yellowing (0 … 1; 0 = off) | `yellowing` (index 33) |

- `stage.glsl`: `aging_aging_color`. Uniforms `mod_aging[0] = (an, fading, yellowing, 0)`,
  `[1] = (share cyan, magenta, yellow, 0)`; an = fading > 0 ∨ yellowing > 0.
- `engine.cpp`: `pack_aging` (formerly `age` and `age2.x` in `FilmPass::update`, function `aged` in the core).
- Viewfinder like the photo (`viewfinder: same`).
- `lab.py`: `aging_color(c, ctx, u)` and `dye_share`; until Plan 2b only the engine computed this.
- Tests: `test_aging.py` (lab), parity case `aging` (`aging.fade 0.6`, `aging.fade_light 1`, `aging.yellowing 0.5`,
  exact), device test `n2_misregister_and_age`, `golden_pipeline` (cases `aging`, `everything`).

## Source and License

The project's own formula (wave N2, docs/33). Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the license of the repository.
