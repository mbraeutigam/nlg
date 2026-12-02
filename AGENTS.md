# Notes for Agents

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
