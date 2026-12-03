# NLG Lab – Reference Model of the Film Simulation

Python reference for the engine (docs/01, docs/02). It computes slowly but exactly and is documented. It provides:
- the data of the film presets (from the own parametric film model, `tools/build_film.py`),
- the reference against which the engine and the live preview (LUTs) are checked.

Presets, IDs and everything that is shipped do not name any models (docs/06).

## Setup and Checks

```bash
python -m venv .venv && .venv/bin/pip install -e .
PYTHONUTF8=1 .venv/bin/python -m pytest -q
```

`pyproject.toml` gives only minimum versions. For the exact versions that the shipped packs were built with, install from
the lock file: `.venv/bin/pip install -r requirements.lock && .venv/bin/pip install -e . --no-deps`.

## Usage

```bash
python -m nlglab presets                                   # all presets and changeable values
python -m nlglab chart --film warm400 --ev=-3,0,3        # color chart as an exposure series
python -m nlglab chart --film bwneutral400 --shutter 30      # long exposure (reciprocity)
python -m nlglab compare --films cinemanight400,cinemaday200 --illuminant 3200K
python -m nlglab render foto.dng --film warm800 --set film/develop.pushPull=1 --ei 1600
python -m nlglab curves --film bwwarm400                     # neutral characteristic curve of the film
python -m nlglab dynamics                                  # compare HDR methods and de-halo
python -m nlglab chart --film warm400 --quality preview # via the preview chain (baked tables)
python -m nlglab bench --film cinemanight400 --illuminant 3200K  # preview against exact: ΔE and computing time
python -m nlglab preview-export --film warm400          # tables and manifest.json for the engine tests
python -m nlglab chart --film bwneutral400 --filter rot      # creative blocks (docs/13): front filter
python -m nlglab chart --film warm400 --lab zimmer10 --lab rueckwand --filter flou1-4 --lens aura135
python -m nlglab render a.dng --film warm400 --capture doppel --second b.dng   # double exposure
python -m nlglab chart --film bwneutral400 --output baryta-glossy --set output/paper-bw.grade=4 --darkroom selen
python -m nlglab render a.dng --film bwneutral400 --capture langzeit2 --frames folge/   # long exposure by stacking
python -m nlglab chart --film warm400 --lab silber-negativ --lens blendenstern7     # silver retention, stars
```

Change values with `--set role/plugin.param=value` (role `film` or `output`), mix groups with
`--group-from film/grain=bwneutral400`. Choose the output with `--output nlg.print.cinema` (cinema print),
`nlg.view.lighttable` (slide) or `nlg.scan.neutral` / `nlg.scan.lab`.

## Structure

| Folder | Content |
|---|---|
| `nlglab/` | Model: spectra and Jakob-Hanika upsampling, plugin base, presets, pipeline, tone values/HDR, output, CLI |
| `nlglab/preview.py` | Preview core: exposure, development, output and baking; the effects call their modules via hooks and `bake_exact` (docs/08 §8, docs/46) |
| `nlglab/plugins/` | film-exposure, reciprocity, irradiation, develop (with push tables), dyes, print, scan, projection (halation, adjacency effects and grain: `modules/<id>/lab.py`) |
| `presets/film/`, `presets/output/` | generated film presets (do not change by hand), output presets |
| `presets/filter/`, `lens/`, `capture/`, `lab/` | Creative blocks (docs/13): front filters, lens light sources, multiple exposure, aging, light leak |
| `nlglab/modkit.py` | Public interface for modules: blurring, tables, color spaces, Sabattier, filter density, pixel grid (docs/46 §6) |
| `nlglab/masks.py` | Masks in mm; front filters (`modules/filter`), aging (`modules/film_aging`), graduated filter, light leak, multiple exposure and dodging: `modules/<id>/lab.py`; light sources: `modules/glow`, `modules/veil`, `modules/diffusion` |
| `plugins/paper.py` | Black-and-white paper and reflected light. K2 lives in modules (`lab_only`, docs/46 §3.5): silver retention (`silver_retention*`), cross processing (`cross_process`), stars (`starburst`), pinhole (`pinhole`), defocus (`defocus`), irradiation (`irradiation`), long exposure (`stack`) and sandwich (`sandwich`); Sabattier: `modkit` and `modules/sabattier_*` |
| `presets/darkroom/`, `presets/output/baryta-*.yaml` | Darkroom blocks and black-and-white papers (docs/13 §6) |
| `data/film/`, `data/print/` | generated model data: sensitivities, layer curves, dyes, push (`push.csv`) and reciprocity tables per film |
| `tools/` | Tools, see below |

## Tools

| Tool | Purpose |
|---|---|
| `build_film.py` | Own parametric film model: builds all 56 film presets (13 families × 100 / 200 / 400 / 800, plus four cinema night glow variants; families in `FAMILIES`, speeds via `speed_variant()`) and the outputs Cinema Print, Abzug Glanz and Abzug Seidenmatt. Layer sensitivities as skewed Gaussian curves, characteristic curves with soft toe and shoulder, dyes as Gaussian curves with side absorption, orange mask, push and reciprocity tables, grain and sharpness |
| `make_scan_channels.py` | Scanner channels of the neutral scan (`data/scan/neutral`) as an own narrow-band Gaussian approximation |
| `perf_lut.py` | Performance review: LUT sizes, number formats against the exact path (docs/08) |
| `perf_stage_a.py`, `perf_chain.py` | Variants for "scene → exposure" (matrix, square-root polynomials, LUTs, model grid) and the recommended live chain end to end |
| `sharpness.py` | Measure the sharpness of captures from the raw (Tenengrad in the green channel, independent of exposure), e.g. autofocus against tapped focus |

## Building a New Film

1. Create an entry in `FILMS` in `tools/build_film.py` (own name per docs/06; parameters for sensitivity, characteristic curve, dyes, grain, push, reciprocity; if needed `scanLook` and `printLook`).
2. `python tools/build_film.py <id>` generates model data under `data/film/<id>/`, the preset under `presets/film/` and `PROVENANCE.yaml` ("own approximation").
3. Run the tests, tune the character by eye (before/after on test images).
4. Regenerate and sign the packs with `python -m nlglab pack-export`.

Signing uses the release key `lab/keys/pack_ed25519.key`. When this key exists, every export is signed with it, also
test packs and `--films` subsets in other folders (the engine tests in `engine/run_tests.sh` need signed test packs).

## Status and Limits (14.11.2026)

56 film presets (since 14.11.2026; before that 19) and the outputs Cinema Print, Abzug Glanz and Abzug Seidenmatt come from the own model (presets 0.4.0, outputs 0.2.0, `dataStatus: estimate`). The character is tuned by eye, not measured. Film presets can carry `printLook` (printing light points per layer), analogous to `scanLook`. Limits:
- Interlayer effects (DIR) are missing; they need reference captures.
- Halation strengths are estimated (night captures pending).
- The status A/M approximation (`data/densitometry`) and the calibration (`calibrate_status_a.py`) were removed on 12.11.2026: they served only the earlier datasheet tool and are not used in the running code. A new calibration is not necessary.
- Blau 100: deepest shadows slightly greenish (a* −2.2). Slides have somewhat lighter blacks than before.
- Grain and sharpness follow an own rule of thumb.
- `Labor-Scan` and the scanner channels are an own approximation until own lab scans are available.
