# NLG

**Analog photography, physically simulated, starting from the raw sensor.**

An Android camera app whose core is an extensible rendering pipeline. It reproduces classic color negative, slide, cinema and black-and-white films, and lenses (bokeh, dreamy, color aberrations), the way they work physically.

> Status: in development (November 2026). The repository contains the Android app (Gradle modules under `app/`, `core/`, `feature/`), the native engine (`engine/`), the Python lab (`lab/`) and the planning documents (`docs/`).

---

## The Idea

Filter apps put a look on top of an already developed image. By then, the decisive information is already lost: how much light there was, what spectral color it had and what is in the highlights.

NLG instead recomputes the analog process. The light falls through a specific lens onto a specific emulsion. The film is developed and then enlarged or scanned. Every effect arises at the point where it arises in reality. That is why "Warm 400, two stops overexposed, under incandescent light" behaves like the real film it imitates and not like a color filter with a film name.

**Every simulation is a preset.** A film or a lens is a chain of plugins (exposure, halation, grain, bokeh, color aberrations …) whose values come from measured data. You can change every value individually, mix groups between presets and save custom presets. An unchanged preset counts as "Original".

## Principles of Authenticity

1. **Physical order instead of look LUT.** Optics → exposure → latent image → development → print/scan → viewing. Bokeh and color aberrations act on the scene light, halation on the exposure and grain on the density.
2. **Film is exposed spectrally.** Each emulsion layer has its own spectral sensitivity. Color reproduction results from integration against these curves and not from a 3×3 matrix or HSL shifts.
3. **Film does no white balance.** Daylight film turns orange under incandescent light and green under fluorescent tubes. As in the lab, the correction happens only at the print or the scan. With slide film, this works only with conversion filters in front of the lens.
4. **Exposure is a real parameter.** +2 EV on Warm 400 looks different from +2 EV on Blaugrün 400. The computation uses a virtual exposure relative to the nominal speed of the film.
5. **Grain is part of image formation and not an overlay.** It depends on density, layer and format. It is resolution-independent and reproducible.
6. **Clean starting point.** The pipeline removes digital noise, sharpening, ISP tone mapping and the color aberrations of the smartphone lens, or never applies them in the first place. The film simulation needs linear, low-noise input with unclipped highlights, i.e. multi-frame raw.
7. **Print and scan are part of the look.** The image that users have in mind of a particular film is usually a minilab scan. NLG models both: faithful to the datasheet and typical of the lab.
8. **Measuring instead of gut feeling.** NLG validates every preset against real reference captures (ΔE2000, gradation, grain spectrum, MTF, blind tests).
9. **Honest limits.** You cannot reconstruct a spectrum unambiguously from three color channels. Where the simulation estimates, the docs say so.

## System Overview

```mermaid
flowchart TD
    CAP["Capture<br/>Camera2 raw burst + metadata"] --> RAW
    subgraph R["raw.bayer"]
      RAW["Black level · shading · align & merge · remove lateral CA · demosaic"]
    end
    RAW --> SL
    subgraph S["scene.linear – scene light, HDR, not white-balanced"]
      SL["Highlight reconstruction · denoising · absolute XYZ"] --> OPT["Slot OPTICS<br/>Remove fringes · lens · bokeh · color aberrations · diffusion filter"]
    end
    OPT -- "XYZ or spectral bands" --> EXP
    subgraph F["Film"]
      EXP["film.exposure<br/>spectral exposure per layer"] --> SEXP["Slot EXPOSURE<br/>Halation · reciprocity · multiple exposure"]
      SEXP --> DEV["film.density<br/>Gradation · DIR couplers · dyes"]
      DEV --> SDEV["Slot DEVELOPMENT<br/>Grain · push/pull · dust"]
    end
    SDEV --> PS
    subgraph O["Print / scan / viewing"]
      PS["Slot PRINT/SCAN<br/>Paper · cinema print · virtual scanner · slide"] --> VIEW["output.linear<br/>Display transform · gamut mapping"]
      VIEW --> ENC["output.encoded<br/>JPEG · HEIC · Ultra HDR · TIFF"]
    end
    SPEC["Spectral modifiers<br/>Light source · optical filter · glass tint"] -. "folded at compile time" .-> EXP
    PRE["Presets<br/>Film · lens · print/scan<br/>+ individual changes"] -. "set the plugin values" .-> OPT
    PRE -.-> SEXP
    PRE -.-> SDEV
    PRE -.-> PS
```

## Documents

| Document | Content |
|---|---|
| [01 – Architecture & Plugin Pipeline](docs/01-architektur-pipeline.md) | Plugins, presets & recipes, domains, slots, graph compiler, packs, security, tests |
| [02 – Film Simulation](docs/02-filmsimulation.md) | Film plugins, spectral film model, grain, halation, print/scan, preset format, film catalog, quality gates |
| [03 – Lens Simulation](docs/03-objektivsimulation.md) | Depth, bokeh renderer, dreamy, chromatic aberration (add/remove), lens lab, lens presets |
| [04 – Capture & App](docs/04-aufnahme-app.md) | Camera2, raw pipeline, virtual camera, preview, operating concept, performance budgets |
| [05 – Roadmap & Risks](docs/05-roadmap-risiken.md) | Phases, team, risks, first steps |
| [06 – Names & Brands](docs/06-namen.md) | Naming rules, naming system for films, lenses and output, trademark research |
| [07 – Live Preview](docs/07-live-vorschau.md) | Viewfinder with film and lens simulation in real time: data flow, input paths, live plugins, film zebra, budget, adaptive quality |
| [08 – Performance Review](docs/08-performance-review.md) | Energy efficiency of the live preview: breakdown of the film chain, measured LUT sizes and number formats, pass structure, bandwidth, saving measures, measurement protocol |
| [12 – App Implementation](docs/12-app-umsetzung.md) | Toolchain, project structure, Kotlin ↔ C++ split, data contract with the lab, test strategy, milestones M0–M6 up to the internal beta |
| [Lab – Reference Model](lab/README.md) | Python reference: own parametric film model (`lab/tools/build_film.py`), 56 film presets (13 families in four speeds), outputs |
| [09 – Settings](docs/09-einstellungen.md) | Settings page: groups, options and implementation (formats, compression, resolution, aspect ratio, location, viewfinder, grid, horizon, quick access, color space, Ultra HDR, depth data) |
| [10 – Sharpening, Dynamics (HDR), De-Halo](docs/10-schaerfung-dynamik-dehalo.md) | HDR capture, switchable dynamics methods (default: exposure fusion), sharpening methods, de-halo for dynamics and gain maps |
| [11 – Film Grain](docs/11-filmkorn.md) | Organic, physical grain: crystals, sublayers, clumps, resolution-independent rendering, calibration |
| [13 – Creative Blocks](docs/13-kreativ-bausteine.md) | 18 new plugins: light sources (bloom), color and graduated filters, stars, flares, anamorphic, tilt-shift, pinhole, multiple and long exposure, silver retention, cross processing, aging, light leak, black-and-white paper, dodge and burn, toning, Sabattier. Also preparatory work, preview folding, waves K1–K3 |
| [46 – Modules of the Render Pipeline](docs/46-module.md) | Stages and hooks, structure of `modules/<id>/`, fields of the `module.yaml`, generator `gen_modules.py`, `Prepass` interface, vignette example, limits of the framework |

## Positioning

- Most mobile film apps work with looks on already processed images (LUTs, presets, overlays).
- On the desktop, existing film emulation tools show that users appreciate measured or physically based film emulation and pay for it. To the best of current knowledge, a spectral simulation starting from raw directly in the camera app does not exist on Android (verify before launch).
- **Promise 1:** "Shoot once, develop with any film": raw + non-destructive recipe.
- **Promise 2:** An open authenticity report per film with measured values and comparison images against real rolls.
- **Promise 3:** Full control. Every physical value can be inspected and changed without losing the measured starting point.

## Decided

- **Own names** instead of the brand names of the models (06). Original names appear only internally as "model" (reference film).
- **Simulations are presets** with individually changeable plugin values (01, §2).
- **Chromatic aberration** is a separate block. It removes color aberrations (smartphone) and adds them (virtual lens) (03, §6).

## Assumptions

- The models are the well-known **analog film emulsions** of manufacturer A and manufacturer B, in the app under own names. The digital camera looks of manufacturers are something different: digital profiles without a datasheet. A later step could measure them against camera JPEGs as a separate category.
- Android 10+ (API 29), focus on devices with raw support in Camera2.
- Engine in C++/Vulkan, UI in Kotlin/Jetpack Compose. The same engine runs on the desktop for calibration and tests.

## Decisions (10.11.2026)

1. **Business model (changed 02.12.2026):** The app is free on F-Droid and Google Play. The one-time in-app purchase and the 7-day trial (decided 21.11.2026) were removed completely on 02.12.2026, together with the Google Play Billing Library (`core/billing`). All features, including custom presets, import, export and sharing, are available without restriction.
2. **Plugin interface for third parties:** not opened for now.
3. **Sharing custom presets:** yes, without restriction (the app is free since 02.12.2026). There is no community area and no server, but direct exchange: export/import of the parameters as a JSON file, or sharing via QR code that the phone of the recipient scans. The preset arrives together with its name.
   - Implemented (10.11.2026): file and QR code, import with validation, see docs/15 §6. Open: Pixel test of scanning and file import.
4. **Open-source building blocks:** clarified (docs/36). License principle of 9.11.2026: MIT, Apache-2.0, ISC or equivalent permissive, also commercial. Nothing uses LibRaw anymore (rawpy removed from the lab on 26.11.2026). Lab and app use the own DNG reader. agx-emulsion serves only as a reference for the model structure. The project took over no code.

## License

The project is licensed under the Apache License 2.0 (see `LICENSE`). Third-party components keep their own licenses; they are listed in the app under "About NLG" (generated from `app/build.gradle.kts` by `LicenseListTask` into `assets/licenses`).
