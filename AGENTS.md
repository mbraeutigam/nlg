# Notes for Agents

## Project Overview

NLG is an Android camera app that simulates analog film and lenses physically, starting from the raw sensor data
(see `README.md`). Every film or lens look is a preset: a chain of plugins whose values come from measured data. The
app is free (F-Droid and Google Play) and licensed under Apache-2.0.

- App ID `de.mb.nlg`; the debug build is `de.mb.nlg.dev` (`applicationIdSuffix`), so both can be installed side by side.
- `minSdk` 29, `targetSdk`/`compileSdk` 37, NDK 30.0.16248370.
- UI in Kotlin/Jetpack Compose (Material You), rendering in a native C++/Vulkan engine.

## Repository Layout

| Path | Content |
|---|---|
| `app/` | Application module: navigation, wiring, license list (`LicenseListTask`) |
| `core/engine` | Kotlin side of the native engine (JNI, Vulkan surface) |
| `core/camera` | Camera2: raw burst, metadata, viewfinder stream |
| `core/media` | DNG writing/reading, recipe, MediaStore output |
| `core/presets`, `core/lookui`, `core/models`, `core/settings`, `core/design` | Presets, look controls, model download, settings, design system |
| `feature/viewfinder`, `feature/gallery`, `feature/darkroom`, `feature/settings` | Screens |
| `engine/` | C++/Vulkan engine (CMake), shaders, native tests in `engine/tests` |
| `modules/<id>/` | Effects of the film shader as modules with a `module.yaml` (docs/46) |
| `lab/` | Python reference model (`nlglab`), preset and pack builder, generator `tools/gen_modules.py` |
| `docs/` | Design documents, numbered (`docs/NN-*.md`); docs/12 describes toolchain, structure and test strategy |
| `devices/` | Capability reports of test devices (Pixel 11 Pro, emulator API 37) |
| `fdroid/`, `fastlane/` | F-Droid recipe and store metadata |

The engine output is compared against the lab (parity tests, ΔE2000 thresholds in docs/12 §6). If you change the film
model, change the lab and the engine together.

## Build and Test

- Build the debug APK: `./gradlew :app:assembleDebug`
- JVM unit tests: `./gradlew testDebugUnitTest` (or the task of one module, e.g. `:core:media:testDebugUnitTest`).
- Instrumented tests: install the APKs and run them with `adb shell am instrument -w ...`. Do not use
  `connectedAndroidTest`: it uninstalls the app together with its photos.
- Native engine tests run on a device or emulator: `bash engine/run_tests.sh [filter]` (environment variables are
  explained at the top of the script).
- Lab: `cd lab && python -m venv .venv && .venv/bin/pip install -e .`, tests with `PYTHONUTF8=1 .venv/bin/python -m pytest -q`.
- Run tests on the emulator. Use the Pixel only when the user asks for it explicitly. Run only the tests that are
  affected by the change, not the full device suite.
- Start the app on a device only with `adb shell am start -n ...`, never with `monkey`.

## Conventions

- Keep the existing module structure; new code goes into the matching `core/` or `feature/` module.
- Paths of local tools and secrets live in `local.properties` and `keystore.properties` (see
  `keystore.properties.example`); never commit them.
- ML models are downloaded at runtime from the public model repository; never bundle them in the APK.
- Release-only switches live in `gradle.properties` (e.g. `nlg.release.location`).
- Commit each verified step locally; push only when the user asks for it.

## Language

- The project language is English: replies, status updates, docs, comments and commit messages are written in English.
- Instructions to subagents are written in English.
- Replies to the user in chat follow the user's settings.

## Licenses and Sources

It is strictly forbidden to use data, code, libraries, texts, images or any other works that are not in the public
domain or not under one of the following licenses:
- ISC, MIT, BSD, Apache and all other open-source licenses that allow free commercial use and modification
- CC0 and CC BY with correct attribution; CC BY-SA only for unmodified or separately kept content, never in code
- Forbidden: CC licenses with NC or ND, manufacturer datasheets and data of unclear origin
- There is no exception any more: the Google Play Billing Library was removed together with the in-app purchase on
  02.12.2026. No proprietary libraries at all.

Methods and formulas from scientific papers may be implemented independently if no text, no figure and no code is
taken over and no patent applies (docs/39). The source is named in the code or in the docs.

## Model Choice

- Give tasks around text (writing, summarizing, translating) to Claude Sonnet, e.g. as a subagent with `model: "sonnet"`.
- Sonnet is also responsible for code comments and commit messages: a Sonnet subagent writes the comments in the code
  and the texts of the commits.
- Everything else (code, architecture, debugging, device tests) is done with Opus as before.

## Tests on the Pixel (Wi-Fi Debugging)

- After every test on the Pixel over Wi-Fi debugging, close the app on the phone. `ANDROID_SERIAL` holds the serial of
  the test phone (set locally):

  ```bash
  adb -s $ANDROID_SERIAL shell am force-stop de.mb.nlg.dev
  ```

  This applies to device tests, installations followed by a launch, and manual checks of the UI.

## Modules

- Effects of the film shader live as modules in `modules/<id>/` (structure, hooks, generator: docs/46). Code that
  affects the engine, the lab and the app at the same time is produced from the `module.yaml` by the generator.
- Before every commit that touches `modules/` or the generator, this must run and be green; the generated files belong
  in the same commit:

  ```bash
  cd lab && .venv/bin/python tools/gen_modules.py --check
  ```

## Features with an Open Patent Situation

- Cat's eye, swirl, field curvature (including the field zones) and "preset from reference" had no patent clearance.
  They were removed completely from the repository on 29.11.2026: from the engine, the app, the lab and the docs,
  together with the lab presets Spira 58, Unda 21 and Concava 24 and the document docs/44. They must not be
  reintroduced, not even in the lab or in the debug build.
- Only guard tests remain, which ensure that these features are absent (core/media `BokehLensTest.kt`,
  engine/tests/test_bokeh.cpp, lab/tests/test_bokeh.py).
- Before every release, check across the whole repository that none of it has come back (expected: only the guard
  tests and this section):

  ```bash
  grep -rniE "cat_?eye|swirl|field_?curvature|reference_?fit|katzenauge|bildfeldw|spira58|unda21|concava24|docs/44|DngPreview" --exclude-dir=build --exclude-dir=.git --exclude-dir=.venv --exclude-dir=worktrees .
  ```

## Android Emulator on the Mac

- Always start the emulator with `-crash-report-mode never`. Without the option it opens a dialog after a crash that
  asks whether to send a crash report and blocks the start until someone answers it:

  ```bash
  ~/Library/Android/sdk/emulator/emulator -avd Medium_Phone_API_37.0 -no-snapshot-save -no-audio -gpu host -crash-report-mode never
  ```
