# Module "dust"

Dust and scratches (wave N2, docs/33 F7). The module hangs on the hook `aging.color` (order 300, last after
fading `aging` and paper texture `paper_texture`) and blends covered spots toward the color of the dust:

    c' = mix(c, dust color, clamp(m, 0, 1)),   dust color 0.95 (from the negative, light) or 0.02 (slide, dark)

The coverage m is the maximum of

- dust specks: cells of 600 µm, at most one speck per cell (probability 0.08 · dust) at a random location,
  radius r = size · (0.3 … 1), m = 1 − smoothstep(0.6 · r, r, distance);
- scratches along the film (vertical in the upright photo): bands of 2500 µm, each band with probability 0.35 · scratches has a
  line at x0 = (band + random) · 2500 + 40 · sin(y / 900 + band) µm, m = 0.8 · (1 − smoothstep(4, 9, |x − x0|)).

All dimensions apply on the film in µm (pixel center · µm per pixel, `f.geo.z`), so they are the same size in viewfinder and photo. The
randomness comes from `hash12` (sine hash, free helper function of the core). Source: the project's own formula, without
third-party code, text or figure.

| Control | Default | Meaning | formerly |
|---|---|---|---|
| `dust.amount` | 0 | Amount of dust specks (0 … 1; 0 = off) | `dust` (index 36) |
| `dust.size_um` | 40 | largest radius of a speck in µm | `dustUm` (index 37) |
| `dust.scratches` | 0 | Share of bands with a scratch (0 … 1; 0 = off) | `scratches` (index 38) |

- The film pass runs on the unrotated image. The input `orientation` (EXIF code of the photo: 1, 3, 6, 8) swaps x and y
  of the scratches for photos turned by 90° (6, 8). The development sets it from the photo, the viewfinder from the hold
  of the phone (`ModuleInputs.ORIENTATION_MODULES`); on the turned screen image `frame_turned` swaps the axes once more.
  The specks do not depend on it. At orientation 1 the photo is bit-identical to before. The place of a single scratch can
  differ between viewfinder and photo, the direction cannot.
- `stage.glsl`: `dust_aging_color`, `reads: [frame.geo]`. Uniforms `mod_dust[0] = (an, dust, size, scratches)`,
  `[1] = (light, photo turned by 90°, 0, 0)`; an = dust > 0 ∨ scratches > 0, light = output is not a slide (`OutputKind::Projection`).
- `engine.cpp`: `pack_dust` (formerly `dust` in `FilmPass::update`).
- Viewfinder like the photo (`viewfinder: same`).
- `lab.py`: `aging_color(c, ctx, u)`, `coverage` and `dust_color`, with `hash12` from `nlglab.masks` in float32.
- Parity **statistical**: the GPU rounds the sine hash differently than numpy, individual specks or scratches may be missing
  or added. The case `dust` (`amount 1`, `size_um 300`, `scratches 1`) carries `"compare": "stats"`: share of
  pixels with max |Δ| > 0.01 against `standard` within ±20 %; in engine and lab at least 50 of these pixels have the
  color of the dust (`color` in `parity.json`, ±0.002).
- Tests: `test_dust.py` (lab, float32 against float64, direction of the scratches), device tests `n2_texture_dust_scratches`,
  `dust_scratches_follow_the_orientation` (photo) and `viewfinder_scratches_are_upright`, `golden_pipeline`
  (cases `dust`, `everything`; deterministic on the device).

## Source and License

The project's own formula (docs/33 F7). The randomness comes from the helper function `hash12` of the core. Own implementation based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the license of the repository.
