# Module "aging"

Fading of the dyes and yellowing of the paper (wave N2, docs/33). The module hangs on the hook `aging.color`
(order 100, before the paper texture `paper_texture` and the dust `dust`) and computes on the finished output (linear)

    c' = max(c, 0)^(1 − 0.6 · a · share)   (fading, a = fade)
    c'' = c' · mix(1, (1; 0.95; 0.80), v)   (yellowing, v = yellowing)
    c''' = mix(c'', sheen, m)               (silver mirroring, docs/50 F4)

The share per dye (cyan → red, magenta → green, yellow → blue) depends on the storage: dark (1; 0.35; 0.9),
there cyan and yellow go (red/magenta cast); in light (0.4; 1; 0.8), there magenta goes (green/cyan cast). At most
60 % density loss, because without any dye dark gray would turn into a pure color. Source: the project's own formula,
without third-party code, text or figure.

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `aging.fade` | 0 | Fading (0 … 1; 0 = off) | `fade` (index 31) |
| `aging.fade_light` | 0 | Storage: < 0.5 dark, ≥ 0.5 in light | `fadeLight` (index 32) |
| `aging.yellowing` | 0 | Yellowing (0 … 1; 0 = off) | `yellowing` (index 33) |
| `aging.silvering` | 0 | Silver mirroring (0 … 1; 0 = off) | new (docs/50 F4) |

**Silver mirroring** (`silvering`): old black-and-white prints oxidise. Silver ions migrate to the surface of the
gelatin and are reduced there to a thin, metallic silver layer. It reflects like a mirror and shows a bluish, metallic
sheen in the dense areas (much silver), strongest at the edge of the print, where air and moisture reach the gelatin
first (docs/33 L4). Model:

    D = −log10 Y (luminance of the output), e = distance to the nearest frame edge / short half side (0 … 1)
    m = 0.85 · silvering · smoothstep(0.5, 1.5, D) · (0.3 + 0.7 · exp(−e / 0.15))

- Density: no sheen below D 0.5 (little silver), full share from D 1.5.
- Edge: full share at the edge, falling with a length of 15 % of the short half side to 30 % in the middle.
- Sheen color (0.10; 0.12; 0.16) linear sRGB: a silver mirror at a normal viewing angle reflects a dim room, a cool
  grey-blue that is lighter than the black of the print. Own choice, no measured data.
- At most 85 %, so the image stays readable below the sheen. Frame from `frame_w`, `frame_h` (crop, centered in the
  output), turned like the scene image in the rotated viewfinder (`frame_turned`, reads `frame.geo`).
- Physically a black-and-white effect; on a colour output the module applies it too (no check of the output kind).

- `stage.glsl`: `aging_aging_color`. Uniforms `mod_aging[0] = (an, fading, yellowing, 0)`,
  `[1] = (share cyan, magenta, yellow, 0)`, `[2] = (silvering, frame_w, frame_h, 0)`; an = fading > 0 ∨ yellowing > 0
  ∨ silvering > 0. At silvering 0 the code path and the outputs are unchanged (lab output digest, docs/46 §7.11).
- `engine.cpp`: `pack_aging` (formerly `age` and `age2.x` in `FilmPass::update`, function `aged` in the core).
- Viewfinder like the photo (`viewfinder: same`).
- `lab.py`: `aging_color(c, ctx, u)` and `dye_share`; until Plan 2b only the engine computed this.
- Tests: `test_aging.py` (lab), parity case `aging` (`aging.fade 0.6`, `aging.fade_light 1`, `aging.yellowing 0.5`,
  exact), device test `n2_misregister_and_age`, `golden_pipeline` (cases `aging`, `everything`). No parity case for
  `silvering` yet: `lab/tests/test_module_parity.py` compares the cases of existing modules with a frozen copy and
  rejects a new case of `aging`. A temporary case `aging.silvering 1` matched on the emulator (ΔE2000 mean 0.02, max
  0.10).

## Source and License

The project's own formula (wave N2, docs/33). Silver mirroring: general knowledge of the deterioration of silver
gelatin prints (oxidation, migration and reduction of silver at the surface); the model is an own analytic model. Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the license of the repository.
