# Work plan NLG Lab (autonomous round, approved on 24.10.2026)

Approval by the user: download datasheets (yes), scope "everything in order" (steps 1–5, without lens ray tracing), keep the computer awake (yes).

Goal: as true to reality as possible ("datasheet level", as of 24.10.2026). Invent nothing: where data is missing, the value stays marked as a placeholder.

As of 12.11.2026: The datasheet level has been replaced. All films and outputs come from the own parametric model `tools/build_film.py` (docs/02, "Own film model"). The datasheet tools, curves and reports have been removed from the repo. The items below remain as history.

## 1. Finish the reference model
- [x] Jakob-Hanika table (own vectorized implementation), cache
- [x] Plugin base, parameter schema, preset system (base presets, groups, changes, status original/adjusted)
- [x] Plugins: film-exposure, develop, dyes, scan (neutral scan)
- [x] Sources: synthetic color chart scene, DNG
- [x] CLI: chart, render, curves, presets
- [x] Tests

## 2. Real data
- [x] Download datasheets of the models (internal only, do not ship) – replaced on 12.11.2026 by the own model, sources and storage removed
- [x] Extract curves from PDF vector data, otherwise raster evaluation; origin + uncertainty per curve – replaced on 12.11.2026 by the own model, tools and curves removed
- [x] Per film: speed, gradation (+ push), dyes, Dmin/mask, RMS granularity, MTF, reciprocity – since 12.11.2026 from `tools/build_film.py` (own approximation)
- [x] Status M/Status A evaluation functions; fit analytic layer curves from integral curves

## 3. Missing film plugins (Plan 02)
- [x] halation, irradiation (MTF), adjacency, grain, projection (slide), black-and-white
- [x] reciprocity (per pixel via the illuminance, difference to the sensitometer time), push/pull (since 12.11.2026 from own push tables per film),
      print (cinema print copy with LAD light determination)
- [x] Photo paper print (color print process): `nlg.op.paper-color` + `nlg.op.reflection`, presets Abzug Glanz/Seidenmatt (print glossy/satin matte), 02.11.2026
      (then from datasheet DS-21; replaced on 12.11.2026 by the own model)
- [ ] interimage (DIR) needs reference captures

## 4. Building and checking films
- [x] Wave 1: Warm 400, Satt 100, Orange 200, S/W neutral 400, Blaugrün 100, Hell 100, Blass 400, S/W kühl 100
- [x] Wave 2: Warm 800, Grün 400, Grün 200, S/W warm 100, S/W warm 400, Blau 100, Kino Nacht 400 (+ Halo), Kino Tag 200, Kinokopie
      (Warm 200 and Orange 400 already built in wave 1)
- [x] Check report per film: simulation vs. datasheet curves, gray balance, color chart under D55/A/FL2, exposure series −3…+4 EV – replaced on 12.11.2026 by the own model; reports and tool removed, character tuned by eye

## 5. Performance review of the live preview (energy)
- [x] LUT size vs. error, fp16 vs. fp32 (measured: tools/perf_lut.py, perf_stage_a.py, perf_chain.py)
- [x] Pass structure, bandwidth and energy budget per frame
- [x] Saving measures, measurement protocol for devices → `docs/08-performance-review.md`

## Commissioned later (during the round)
- [x] Plan the settings page → docs/09-einstellungen.md
- [x] Plan sharpening methods (switchable in the settings)
- [x] Implement dynamics setting in presets + several HDR methods (default: industry standard)
- [x] Plan de-halo algorithm for HDR computation (and use it for the implementation in the lab)
- [x] Plan film grain plugin (organic, realistic) → own document; implementation in the lab (block 3)

## Not in this round
- Comparison with real film captures (color fit, interimage effects, grain spectrum, lab looks)
- Energy measurement on real devices (needs app prototype)
- Lens ray tracing
