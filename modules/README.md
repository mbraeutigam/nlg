# Modules of the Render Pipeline

A module is a folder `modules/<id>/` with a description `module.yaml`, the GLSL function for its stage
(`stage.glsl`), optionally a prepass and the Python reference for the lab (`lab.py`). It serves the engine, the lab and
the app at the same time: controls, hooks, textures and viewfinder behavior are stated only in the `module.yaml`.

A prepass is a C++ class with the `Prepass` interface (engine/src/film/prepass.h). `module.yaml` names it in the
`prepass` field, `engine.cpp` creates it with `make_prepass_<id>`. Its code and its shaders live in the module's
`prepass/` folder. Its output is listed under `textures` (`source: prepass`); the generator assigns the binding in the
film shader, as well as the texture budget check. Template: `modules/halation`.

A generator (`lab/tools/gen_modules.py`) reads all modules, checks them and produces from them the code that is hooked
into the stages of the film shader. Structure, stages and rules are described in docs/46.

## A New Module

The complete guide is in docs/46 §7 ("Writing a Module"), with templates, fields, commands and the common messages of
the generator. In short:

1. **Clarify:** Which stage and which hook? Identical, approximated or not at all in the viewfinder? Randomness
   involved? Prepass, global or per strip? Selectable? Free texture slot (at most 19 textures, without a new module 18
   are taken)? Does a hook need a value that only an earlier hook sees? Then the module additionally hooks into the
   earlier hook and passes the value on through a variable (docs/46 §7.4, in the lab §7.7). License and patent
   situation according to AGENTS.md.
2. **Copy a template:** `modules/vignette` (simple), `modules/halation` (global prepass), `modules/adjacency`
   (per-strip prepass), `modules/graduated` (selectable), `modules/toning` (bake values only), `modules/dodge` (list),
   `modules/starburst` (lab only). Rename everything to the new `id`.
3. **Write:** `module.yaml`, `stage.glsl`, `engine.cpp` (`pack_<id>`), for a prepass `prepass/`, `lab.py`,
   `test_<id>.py`, `README.md` with the section "## Source and License", for an own card `ui/` (then
   `title` and the `label` of the shown controls are required in de and en).
4. **Generate:** `lab/.venv/bin/python lab/tools/gen_modules.py` (in the repo root directory)
5. **Check:** `lab/.venv/bin/python lab/tools/gen_modules.py --check` reports "<n> modules, 19 generated files up to
   date."; then the lab tests (`tests` and `../modules`, in short with the parity test of the lab renderer
   `tests/test_preview.py -k parity_vectors`) and the affected device tests, filtered.
6. **Done when** `git status` shows only `modules/<id>/**` and the generated files (list in docs/46 §7.12) and all
   checks are green. If another file has to be changed by hand, that is a finding and not the way to go, except for the
   limits in docs/46 §8.3 (`nlglab.plugins.ORDER` for a new lab plugin, `creative.json` for variants of a selectable
   module).
