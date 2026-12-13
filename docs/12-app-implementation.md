# 12 – App Implementation: Structure, Tools, Milestones

Documents 01, 04, 07, 08 and 09 describe **what** the app can do. This document defines **how** we build it. It covers toolchain, project structure, the split between Kotlin and C++, data contract with the lab, test strategy and milestones up to the internal beta. Status: 24.10.2026.

## 1. Guidelines

- **Every milestone ends with something that runs on a device** and can be measured. No engine "in stock".
- **The lab is the truth.** Every image processing step of the engine has a counterpart in the Python reference model. An automatic check compares them (parity, §6).
- **One engine for everything:** viewfinder, development and later desktop use the same C++/Vulkan core. The preview differs only in quality level (01, 07).
- **Kotlin operates, C++ computes.** Image data never crosses the boundary as Java arrays. It crosses only as hardware buffers, files or handles.

## 2. Toolchain

| Tool | Version | Location |
|---|---|---|
| Android Studio with JBR (JDK) | present | `C:\Program Files\Android\Android Studio` |
| Android SDK: platform 37, build tools 36, platform tools, emulator | present | `%LOCALAPPDATA%\Android\Sdk` |
| Android NDK r30 (LTS) incl. `glslc` (GLSL → SPIR-V) | 30.0.16248370 | `D:\Programme\Android\ndk\30.0.16248370` |
| CMake | 3.31.12 | `D:\Programme\CMake\3.31.12` |
| Ninja | 1.13.2 | `D:\Programme\CMake\3.31.12\bin` (next to CMake, where Gradle looks) |
| Emulator image | Android 37, x86_64 | present (AVD for native tests and Vulkan) |

- **Verified (24.10.2026):**
  - `glslc` (shaderc 2022.3) translates GLSL to SPIR-V for Vulkan 1.1.
  - Clang 21 from the NDK builds via CMake and Ninja for `arm64-v8a` (devices) and `x86_64` (emulator) with API 29.
  - The Vulkan and AHardwareBuffer headers are present.
- Gradle, Android Gradle Plugin and Kotlin use the stable versions that were current when we created the project. The version catalog records them (`gradle/libs.versions.toml`).
- The paths are only in `local.properties` (not in the repo): `sdk.dir` and `cmake.dir`. The NDK path comes from `android.ndkPath` in a local property. The build needs no global environment variables.
- **Shaders:** `glslc` from the NDK translates them to SPIR-V at build time, and the build packs them into the app. Debug builds also get the Vulkan validation layers for Android (separate download, only in M1).
- **A real device is necessary:** camera, raw and energy measurement work only on hardware. The emulator is enough for the framework, Vulkan basics, native tests and UI.

## 3. Project Structure (One Repository)

```
NLG/
├─ app/                     Android app (Kotlin, Compose): start, navigation, DI, permissions
├─ feature/
│  ├─ viewfinder/           viewfinder: camera control, controls, aids (07)
│  ├─ gallery/              gallery, development progress
│  ├─ darkroom/             development space: all plugin values, own presets (04, §7)
│  └─ settings/             settings (09)
├─ core/
│  ├─ camera/               Camera2 wrapper: capabilities, sessions, raw/YUV, metadata, exposure reporting (the viewfinder's own exposure control was removed on 24.11.2026, docs/22 §6)
│  ├─ engine/               Kotlin side of the engine: JNI bridge, handles, lifecycle
│  ├─ presets/              preset library, schema query, recipes (Kotlin models for the C++ core)
│  ├─ media/                MediaStore, DNG, sidecar/XMP, export; DNG + recipe (PhotoStore), development (DevelopService),
│  │                        output (PhotoExport), film rolls (RollService)
│  ├─ models/               downloadable models: download and storage (ModelStore, 37)
│  └─ design/               own design language (film canisters, shelves, controls)
├─ engine/                  C++20, CMake, Vulkan 1.1
│  ├─ include/nlg/        public C API (stable, for JNI and later desktop)
│  ├─ src/core/             domain graph, compiler, quality levels, tiling, cache (01)
│  ├─ src/presets/          schema, preset resolution, recipes – port of lab/nlglab/presets.py
│  ├─ src/vk/               device, memory, pipelines, AHardwareBuffer import, swapchain
│  ├─ src/plugins/          film and optics plugins (each exact + preview)
│  ├─ shaders/              GLSL (compute for development and baking, fragment for the viewfinder)
│  └─ tests/                GoogleTest; run as an executable via adb on emulator or device
├─ packs/                   generated preset packs (from the lab, see §5)
├─ lab/                     Python reference model (remains the source for data and expected values)
└─ docs/
```

- **Why preset resolution lives in C++:** The app, background development and desktop must resolve recipes identically. Kotlin receives schema and resolved values as JSON via the C API and builds the controls from them (01, §2).
- **Engine dependencies:** Vulkan headers and Volk (loader), VMA (memory), libjpeg-turbo (JPEG), later libjxl, libwebp, libultrahdr. Check licenses before adoption (README, open decisions).

## 4. Kotlin ↔ C++ Split and Data Flow

```mermaid
flowchart LR
    CAM["core/camera<br/>Camera2"] -->|"AHardwareBuffer + metadata<br/>(SENSOR_TIMESTAMP)"| VF["Engine: viewfinder graph<br/>preview quality"]
    VF -->|"Vulkan swapchain"| SV["SurfaceView"]
    UI["Compose UI<br/>controls, shelves"] -->|"uniform values, preset switch"| VF
    CAM -->|"raw frames"| DNG["core/media<br/>DNG + recipe"]
    DNG -->|"file + recipe JSON"| DEV["Engine: development<br/>full quality, tiles"]
    DEV -->|"image + metadata"| OUT["MediaStore<br/>JPEG / HEIC / …"]
    PACKS["packs/ (from the lab)"] --> VF
    PACKS --> DEV
```

**C API (excerpt, draft):**

| Function | Purpose |
|---|---|
| `nlg_engine_create(config)` / `destroy` | Vulkan device, caches, thread pools |
| `nlg_pack_load(path)` | load preset pack and check signature |
| `nlg_preset_resolve(id, overrides_json)` → JSON | resolved values, "Original/adjusted" status, schema for the UI |
| `nlg_viewfinder_attach(ANativeWindow*)` | swapchain for the SurfaceView |
| `nlg_viewfinder_frame(AHardwareBuffer*, metadata)` | one camera frame without copy |
| `nlg_viewfinder_set(uniforms)` | exposure, push, contrast, grain and halation strength: immediately, without baking (08, §2) |
| `nlg_viewfinder_preset(recipe_json)` | switch preset/output. Baking runs in the background, with cross-fade (07, §6) |
| `nlg_develop(dng_path, recipe_json, out)` → job | development at full quality with progress and cancellation |

**Threads:**
- Camera callbacks run on their own handler thread.
- One engine thread owns the viewfinder's Vulkan queue.
- Baking and development run on a second queue or at low priority.
- Kotlin uses coroutines and Flow.
- The frame pacing library smooths the frame rate. ADPF hints select the GPU clock (08, §6).

## 5. Data Contract Lab → App

- **Preset packs:** An exporter in the lab converts `presets/` and `data/` into packs. Values are JSON. Spectra and curves are fp32 binary files with a header (size, range, unit, provenance). Packs are data, not code (Play policies, 05 risks). Signature from M6.
- **The device bakes the preview tables**, because they depend on light source, device and settings. The lab supplies the same baking recipe and reference tables for comparison:
  - model grid 3 × 33³ for "scene → exposure" with reachability map
  - 1D curves with push/contrast as uniform values
  - 33³ for "dyes → output" (08, §3)
- **Parity vectors:** For each preset, the lab exports test scenes (color chart exposure series, random colors, gray wedge) with the exact results. The engine tests compute the same inputs and compare via ΔE2000.
- **Lab preview chain (done, 08 §8):** `lab/nlglab/preview.py` is the template for the shader. `python -m nlglab preview-export` writes the tables (fp16, `.bin`) and `manifest.json` with uniform values, axes, formulas and memory layout. M2 first loads these files. Then a check compares baking on the device against them.

**App languages:**
- **The default language is English.** All visible texts are in string resources: `values/strings.xml` (English) and `values-de/strings.xml` (German). Each module has its own prefix (`viewfinder_…`, `report_…`, `start_…`). Shared texts like "Back" live in `core:design` (`common_…`).
- Use `plurals` for quantities and numbered placeholders (`%1$s`). Format numbers via `getString`, so that comma or period follow the app language.
- New language: create a folder `values-<language>/` per module. Gradle generates the language list for the system's per-app language selection (Android 13+) from these folders (`generateLocaleConfig`, default in `app/src/main/res/resources.properties`).
- Do not translate proper names (Norma, NLG). Translate descriptive names (06 §2).
- Technical messages of the engine, exceptions and logs are English and stay in the code. The UI shows them only inside a translated frame ("Viewfinder unavailable: …").
- The JVM test `HardcodedStringsTest` (module `app`) fails when a UI text is hard-coded.

## 6. Test Strategy

| Level | What | Where | Threshold |
|---|---|---|---|
| Parity development | engine (full quality) against lab, per preset | emulator/device, native tests | ΔE2000 mean ≤ 0.3, p95 ≤ 1.0 |
| Parity preview | viewfinder chain against lab preview and against lab exact | emulator/device | against exact mean ≤ 0.5 (08, §3) |
| Engine units | graph, preset resolution, interpolation, buffers | native tests (GoogleTest via adb) | – |
| App | ViewModels, preset logic, navigation | JVM tests, instrumented tests | – |
| UI | screen comparisons of the Compose surfaces | JVM (screenshot tests) | – |
| Performance and energy | measurement protocol 08, §7 | reference devices | budgets 04, §8 |
| Camera | capability report, raw burst throughput, metadata | real devices | – |

**Emulator on the Mac (10.11.2026):** Engine tests and development comparisons also run in the Android emulator on the Mac (`-gpu host`, MoltenVK via Metal, start with `-crash-report-mode never`). A prerequisite was a shared sampler in the film pass, because Metal allows at most 16 samplers per shader. 88 engine tests are green in the emulator. SwiftShader (software Vulkan) is too slow. It needs more than 3 minutes per 11 MP photo.

**Reference photos (plan 5b):** The device test `reference_photos` needs the private DNGs (`NLG_REFPHOTOS`, plus `NLG_REFPHOTOS_RECORD`, `NLG_REFPHOTOS_MODULES`, details in docs/46 §9). Without them it fails with a message: Contributors run the device tests with a filter. Golden and reference photos run separately because of the emulator memory.

**Test harness: skips, provenance, benchmarks (10.12.2026, docs/49 phase 0):** Use these tools to prove that a change keeps the pixels and to measure speed and memory.

- **Filtered runs upload only the data they need.** `bash engine/run_tests.sh <filter>` asks the test binary which source files the filter selects (`nlg_engine_tests --list <filter>`). It uploads only their data groups. An unfiltered run needs about 3.3 GB and does not fit the emulator (2.9 GB free). Run golden and parity tests in separate calls. The golden tests are split per group (`golden_pipeline_core_<set>`, `_creative`, `_recipe2`, `_look_files`); the filter `golden_pipeline` runs all of them.
- **Skips are counted.** A test that has no data or hardware calls `SKIP(msg)`. The run ends with `N Tests, F failed, S skipped` and lists each skip. `run_tests.sh` sets `NLG_STRICT=1`: a skip fails the run. `SKIP_OPTIONAL` is for private or local data (reference DNGs, the emulator capture); it does not fail the run. `NLG_STRICT=0` allows skips.
- **Golden images have a provenance.** `lab/out/golden/BASELINE.txt` names the commit, the device and the date of the recording. The `golden_pipeline_*` tests print it. `run_tests.sh` refuses `NLG_GOLDEN_RECORD=1` (and `NLG_REFPHOTOS_RECORD=1`) when `git status` is not clean; `NLG_GOLDEN_FORCE=1` overrides this. `NLG_GOLDEN_RECORD=1` needs exactly the filter `golden_pipeline`. Rules: do not re-record to make a failing golden case pass. Use `NLG_GOLDEN_RECORD=new` only for cases that you added. A golden case that you accept as changed needs a reason in the commit message.
- **Local errors fail.** The parity, development and golden tests check p99.9 and the maximum of ΔE2000 in addition to mean and p95. Cases with the lamp input also check the mean ΔE in a 64 × 64 window around the lamp. They also fail on NaN or Inf and on output that goes below the lab minimum.
- **Benchmarks.** `bash engine/run_tests.sh bench_ > before.txt` runs the `bench_*` cases (`engine/tests/bench.cpp`, about 45 s on the emulator). Each case prints `BENCH name=… n=… ms_min ms_med ms_max peak_mb hash`. `NLG_BENCH_N=<n>` changes the number of repeats. Change the code, run again into `after.txt`, then `cd lab && .venv/bin/python tools/bench_compare.py ../before.txt ../after.txt`. The script prints the change of `ms_med` in percent, `peak_mb` and whether the output hash is the same. It exits with 1 when a hash differs. Then prove the change with the golden and parity tests and run it again with `--allow-pixels`. Two runs of the same build differ by up to about 3 % in `ms_med`: treat smaller changes as noise. The baseline of 10.12.2026 is in `docs/49-baseline.txt`.
- **Quality drift.** `bench_compare.py` also reads the `ΔE2000 mean …` lines of two saved test runs with the same filter. It lists every case whose mean rose by more than 0.05, also when the test still passes.
- **Limits.** The emulator runs Vulkan on the Mac host (MoltenVK). Only the ratio before/after on the same machine counts. `peak_mb` is main memory only; GPU memory of the emulator is in the host. Speed on the phone needs the Pixel: `ViewfinderCostProbe` (`-e probe cost`) prints p50, p95 and the GPU time per pass of the viewfinder.

**Emulator: front camera viewfinder (21.11.2026):** In the emulator the front camera's viewfinder (ID 1) shows only a
bright stripe at the top left, otherwise black. Photos are complete (raw path). Rotation 270° and mirroring are
correct (we checked them). The cause lies in the emulator, not in NLG:
- The camera HAL additionally requests CAMERA_READ for the PRIVATE stream of the front camera (usage 0x60130 instead of
  0x20130 on the rear camera, ZSL). NLG does not request CAMERA_READ itself (ImageReader PRIVATE with
  USAGE_GPU_SAMPLED_IMAGE).
- Gralloc therefore allocates the buffer as YCbCr_420_888 (AHB format 35, stride 0). The Vulkan driver in the guest
  (Mesa/gfxstream) cannot import that buffer: `E MESA: Unhandled AHB format:35`.
  `vkGetAndroidHardwareBufferPropertiesANDROID` returns VK_FORMAT_UNDEFINED with externalFormat 842093913 ("YV12").
- The rear camera delivers RGBA (AHB format 1 → VK_FORMAT_R8G8B8A8_UNORM) and works.

There is deliberately no workaround in the code. Verified on the Pixel on 22.11.2026: Pixel 11 Pro, front camera
(ID 1), HDR Auto, observed for about 70 s.
- The viewfinder shows the camera image completely and filling the 3:2 area (screenshot), no stripe, no
  black. There is no "MESA" entry and no AHB/AHardwareBuffer error in logcat. The vendor driver
  handles the external format.
- No exposure hunting (status 22.11.2026, at that time with own exposure, removed on 24.11.2026). The log has 18 lines "auto_ev jump" in about 70 s, single or in short groups, when
  camera exposure or scene changed (hand movement). There is no regular back-and-forth sequence. The HDR plan stayed
  at SERIES with underEv 0 throughout.
- The viewfinder ran at about 26 fps at 39–40 ms per frame. After about 30 s "quality level L1" came, then 30 fps.

The error therefore concerns only the emulator. Skipping a workaround in the code remains right.

## 7. Milestones

The order follows the dependencies. The duration depends on the team (05 assumes 5–6 people). We re-estimate it after M1.

| No. | Milestone | Result that runs | Acceptance |
|---|---|---|---|
| **M0** | toolchain and skeleton | Gradle project with the modules from §3, NDK build, `glslc` shader build, empty Vulkan initialization, native tests on the emulator, app starts | `assembleDebug` and all tests green on the emulator |
| **M1** | camera spike | capability report (tier A/B/C, 04 §2), YUV stream without copy into Vulkan, show via SurfaceView, measure frame rate and latency | 30 fps pass-through on the test device, report per device in the repo |
| **M2** | film preview v1 | merged fragment pass (08, §4) with the three tables, baking via compute on the device, exposure/push/contrast live, preset switch with cross-fade | preview parity met, measurement K1/K2 per 08 §7 |
| **M3** | capture and development v1 | raw single frame → DNG (`DngCreator`) → development at full quality (compute, tiles) → JPEG into the MediaStore, recipe as sidecar | development parity for the launch set, budget "12 MP film only" |
| **M4** | grain, halation, adjacency effects | ¼ branch with frame N−1, grain (until 9.11.2026 texture bank, since then cell grain), reciprocity, thermal levels (07 §9), ADPF | measurement K3/K4 per 08 §7. Film extra cost ≤ 10 % |
| **M5** | gallery and development space | controls from the schema, origin per value, reset, group takeover, own presets, A/B comparison | usability test with 3–5 analog photographers |
| **M6** | settings and beta readiness | settings phase 1 (09, §8), export, pack signature, crash reports, privacy | internal beta (exit of phase 1 from 05) |

**Status M0 (24.10.2026): done.** It has Gradle 9.8.1 (wrapper), Android Gradle Plugin 9.4.1 with built-in Kotlin, Compose BOM 2026.09.00 and ten modules per §3. It also has the engine with C interface, Vulkan context, embedded compute shader (glslc) and port of the preset references from the lab. On the emulator `Shoot_API37` (Vulkan 1.2, SwiftShader) 6 native tests (`engine/run_tests.sh`) and the instrumented test `NlgEngineTest` run. The app shows the engine status. Commands: `./gradlew assembleDebug` and `./gradlew connectedDebugAndroidTest` (with `JAVA_HOME` set to Android Studio's JBR). Device tests on the Pixel follow with M1.

**Status M1 (24.10.2026): prepared, green on the emulator. Acceptance on the Pixel is pending.**
- `core/camera`: capability report (tier A/B/C per 04 §2, JSON to `devices/`), viewfinder stream via Camera2 and `ImageReader` (PRIVATE, GPU-readable).
- Engine: viewfinder with Vulkan swapchain on the SurfaceView. Import of the camera buffers as AHardwareBuffer without copy. YCbCr sampler for external/YCbCr formats. Image geometry (rotation, mirroring, centered crop).
- App: start screen → viewfinder (with fps, frame time, buffer and surface size) and camera report. The app locks the portrait orientation.
- Tests: 11 native, 7 JVM, 4 instrumented. End to end on the emulator: ≈ 30 fps without dropped frames (software GPU).
- Open for the Pixel: YCbCr path with external format (the emulator delivers RGBA), frame rate and latency on hardware, report to `devices/`. Also open: basic energy measurement K0/K1 (08 §7).
- Learned: Emulator, Gradle and Kotlin compiler only just fit into 16 GB RAM. The emulator device `Shoot_API37` runs with 2 GB and Gradle with 2 GB heap.

**Status M2 (25.10.2026): film preview runs on the emulator. Baking on the device and measurement on the Pixel are pending.**
- **Engine:**
  - `shaders/film.frag`: the merged pass from 08 §4 (A → reciprocity → D with push/contrast as uniform values → grain → B → scan/projection/print).
  - `preview/tables`: loads manifest and fp16 tables with its own JSON reader.
  - `preview/film_pass`: tables as 3D/2D textures, set 1.
  - Viewfinder: pipeline per camera format with film variant.
  - C API `nlg_viewfinder_set_film_pack` / `nlg_viewfinder_clear_film` / `…_film_settings`.
- **Parity:** Shader against the lab preview, 3 cases (standard, +1 EV, push +1 with contrast 1.2): ΔE2000 on average 0.03, at most 0.15. `nlglab preview-export --parity` produces the parity vectors.
- **App:**
  - ~~Four films with prebaked tables~~ – baking on the device replaced them (below).
  - Film choice and controls (exposure, push, contrast, grain) in the viewfinder.
- **Tests:** 18 native, end to end with film (film active, frames without loss).
- **Performance:** On the emulator with software GPU ≈ 160 ms per frame at 1080 × 2400. Only the Pixel will give meaningful values (measurement K1/K2 per 08 §7).
- **Still open for M2:**
  - ~~Baking on the device~~ – done, see below.
  - ~~Cross-fade when switching films~~ – done (01.11.2026). The previous film stays with halation and adjacency effect for up to 150 ms. A blend constant lays it over the new film (smoothstep, at most four frames). The end-to-end test checks the counter `crossfade_frames`.
  - ~~B/W paper in the viewfinder~~ – done (c4cac1f).
  - Camera linearization more accurate than the sRGB assumption (07 §3). The emulator camera delivers ISP sRGB. The Pixel delivers raw or YUV.
  - Halation, adjacency effects and creative blocks follow with M4 and M7.

**Baking on the device (25.10.2026): done.** The app contains preset packs instead of finished tables. The engine bakes the preview itself for every combination of film, output and scene light.
- **Packs** (`nlglab pack-export`, §5):
  - Base: model grid with coefficients per grid point, standard spectral values, D series (approximation, docs/36 C6).
  - Per film: layer sensitivities, gradation, dyes, grain.
  - Per output: scanner, print or paper spectra.
  - `pairs.json` with the calibration per film × output.
  - All 19 films, 7 outputs, 90 pairs in 8.7 MB (before: 7.5 MB for 5 prebaked films). Since 9.11.2026 the pack has no grain bank (cell grain, docs/11 §3.4) and is 2.7 MB instead of ≈ 9 MB.
- **Engine** (`preview/pack`): C++ implementation of `lab/nlglab/pack_bake.py`. It has the illuminant from the color temperature (Planck below 4500 K, otherwise CIE daylight) and CAT16. It computes A as a matrix product over 81 spectral values. It also computes B for scan, light table, print and B/W paper. The result has the same table structure as the lab export. The film pass does not change. C API `nlg_viewfinder_set_film_pack`.
- **Accuracy:** Native test against the lab reference (`nlglab pack-bake`) for all four output types: every table within one fp16 step (at most 1·10⁻³ relative). The lab reference agrees with `preview.bake` (ΔE < 0.1, `test_pack.py`).
- **Time:** 0.3–0.7 s per film in the emulator. The instrumented test `FilmPackTest` bakes all 90 pairs.
- **App:** Film choice across all 19 films, including output (scan, print, papers, light table). Scene light choices: film's tuning, daylight 5503 K, shade 7500 K, tungsten 3200 K. With the same film, exposure, push, contrast and grain stay. The app copies the packs per installation to `filesDir/packs/<version>`, only the films and outputs needed.
- **Creative blocks in the viewfinder (step 1):** Attachment filters (yellow, orange, red, dark red, green, blue, conversion warm/cool, gray, didymium) and aging (four storage conditions). `creative.json` in the pack contains only the parameters. The engine computes transmission, filter factor and aging values like the lab plugins (`pack_bake.py`). Native test: five cases within one fp16 step. `FilmPackTest` bakes every filter and every aging. The viewfinder offers one choice for each (chips).
- **Cross processing in the viewfinder:** For each color film the pack lists the outputs after crossing (slide → scan, cinema print, papers, negative → light table). It also contains the crossed calibration per pair (`pairs.json`, key `film|output|cross`, 30 pairs). The engine mirrors the curves (a' = a_max + a_min − a), reverses the process direction for aging and applies activity and fog. Native test: three cases within one fp16 step. The viewfinder shows "Normaler Prozess / Cross-Entwicklung" (normal process / cross processing). The outputs change along.
- **Creative blocks in the viewfinder (step 2, 02.11.2026):** Graduated filter, light sources, light leak, multiple exposure and darkroom. `creative.json` has 25 presets ("modules", parameters only). Lab reference `pack_creative.py` (`nlglab pack-bake --modules`), engine `preview/creative` and `Pack::bake` (`BakeOptions.modules`, from the app via the adjustment JSON: `modules`, `moduleValues`, `fNumber`).
  - **Graduated filter** (13 §3.3): second table A with the filter transmission (neutral, tobacco, blue). The shader computes the mask from angle, position and width in mm. The edge width grows with the pupil diameter. Blending is linear in H, hence exact.
  - **Light sources** (13 §3.1): Glow, diffusion and veil are separate passes before A (`preview/optics`). They use scene light at output size. Each Gaussian kernel runs at full resolution up to σ = 12 pixels. Above that, the code downscales by ⌊σ/6⌋ (like the lab). The passes add up weighted. Glow shrinks when stopping down (aperture via `fNumber`).
  - **Light leak** (13 §5.4): texture at ¼ resolution (back wall with attenuation by the antihalation layer, film start, bellows). The code adds it in the exposure step, so it also appears in halation and adjacency effects. Shapes use SplitMix64, identical in lab and engine.
  - **Multiple exposure** (13 §4.1): H = (H₁ + Σ Hₖ) · 2^EV · n^(−intermittency). Further exposures have their own time for the reciprocity (`expo_src`, added up, since plan 5b: `modules/multi_exposure/prepass/multi_exposure_src.frag`). In the viewfinder, "Doppel-" or "Dreifachbelichtung" (double/triple exposure) holds back the first shots as partial exposures (film not advanced). It shows them as a ghost image. The last shot develops all together (recipe `exposures`).
  - **Darkroom:**
    - Dodging/burning (edges, sky, brush strokes) as an EV texture at ¼ resolution, per output on scan, print or paper (13 §6.2).
    - Toning selenium, sepia (also partial bleach) and iron blue in the B/W paper's table (13 §6.3).
    - Sabattier on film and paper, pointwise with Mackie lines from a blurred first image (13 §6.4).
  - **Accuracy:** Baking against `nlglab pack-bake`, 22 cases, every table within one fp16 step. Film chain against the lab preview, 22 cases: ΔE2000 on average ≤ 0.07, p95 ≤ 0.18 (threshold 0.5 and 1.0). The blocks themselves change the image by ΔE 0.7 to 25 on average (Mackie lines up to 18 at edges). The parity therefore really tests them. Lab: baking from the pack against `preview.bake` for 18 blocks.
  - **App:** The viewfinder offers one choice per kind (light sources, graduated filter, light leak, multiple exposure, darkroom). Toning and Sabattier on paper work only with B/W paper. Recipe and own presets save the blocks as well. Instrumented: `FilmPackTest` bakes every block. `CaptureEndToEndTest.creativeModulesAndDoubleExposure` runs five blocks in the viewfinder and develops a double exposure.
  - **Limits:** Sandwich (two finished negatives) stays in the development space, because the lab re-measures the scan with a double base (own calibration per pair). Light sources do not act on the further partial exposures of a multiple exposure. Stars, pinhole and long-exposure stacking are not in the viewfinder. Only the Pixel will measure the cost of the passes.
- **Open:** Check scene light from the camera's white balance on the Pixel.

**Status M3 (25.10.2026): capture and development v1 run on the emulator. The Pixel measures the budget "12 MP film only".**
- **Flow:**
  1. Shutter in the viewfinder.
  2. Raw single frame (second camera output RAW_SENSOR, largest resolution).
  3. DNG via `DngCreator`. With incomplete capture data, our own minimal DNG (`SimpleDng`, e.g. emulator).
  4. Recipe as JSON next to the DNG (`nlg.recipe/3`: film, output, filter, aging, cross, light, controls, capture data).
  5. Development in the background.
  6. JPEG into the MediaStore (Pictures/NLG), rotated upright.

  DNG and recipe stay in the app, so that the development space can redevelop (`Capture.develop`).
- **Raw stage v1** (04 §3, lab `sources/raw.py`, engine `develop/raw`):
  - Own DNG reader: uncompressed with 16 bit, or lossless JPEG/LJ92 with own decoder. Strips or tiles, ActiveArea, DefaultCrop.
  - Black/white level per pattern position.
  - Demosaicing after Malvar-He-Cutler. Where a value is blown out in the 5×5 window, the code uses bilinear instead of MHC. Otherwise the gradient correction overshoots at the edge and colored fringes arise (since 19.11.2026).
  - Highlight reconstruction: a blown channel gets at least the white-balanced level of the brightest intact channel. If all three channels are blown, the result is neutral (since 01.11.2026).
  - DNG color matrices: interpolation over 1/CCT per the DNG specification. We compute the color temperature ourselves with `xy_to_cct`: nearest point of the Planck curve after Krystek in the CIE 1960 uv plane (since 11.11.2026).
  - Center-weighted exposure meter.
  - Lab and engine follow the same rules. We also removed LibRaw from the lab (since 26.11.2026).
  - Opcodes (since 01.11.2026, `dng_opcodes.py` and `develop/opcodes`):
    - defective pixels (list 1)
    - lens shading as GainMap per Bayer position, applied per color after demosaicing (list 2)
    - WarpRectilinear for distortion and lateral chromatic aberration, and GainMap per plane (list 3)
    - The code skips unknown opcodes and notes them.
  - Denoising (since 01.11.2026, `denoise.py` and `develop/denoise`): It has a noise model from NoiseProfile (without a profile, estimated from the image). It uses generalized Anscombe stabilization, opponent colors and à-trous wavelets (B3, four levels) with soft threshold. Color is twice as strong as luminance. The threshold becomes smaller when the image is less noisy than the model.
  - Lossy DNGs (since 02.11.2026, `jpeg_baseline.py` and `develop/jpegdec`): compression 34892 with own baseline JPEG decoder. It is integer like libjpeg (ISLOW IDCT, "fancy" upsampling, YCbCr tables) and thus bit-identical with Pillow/libjpeg-turbo.
  - LinearRaw (already demosaiced: without demosaicing and denoising), LinearizationTable for all compressions, black and white per channel.
  - Native tests `lossy_420` and `lossy_444_crop` against the lab: deviation 6·10⁻⁸.
  - For burst merge see below (ZSL).
- **Development** (`develop/develop`):
  1. Raw stage.
  2. Baking from the pack at the measured light (or the one fixed in the viewfinder).
  3. The same film pass as in the viewfinder, but offscreen at full resolution with halation, adjacency effects and grain (pixel size 36 mm / long side).
  4. Output as sRGB 8 bit.

  C API `nlg_developer_*`, Kotlin `Developer`. Warm-up: `Developer::warm_up` runs a small gray field through the film pass, so that the driver compiles the shaders before the first photo. `DevelopService.warmUpLater` starts it once per process, 3 s after app start, in the background (docs/41 §7). It saves ≈ 1 s on the first development.
- **Parity development** (§6, threshold mean ≤ 0.3, p95 ≤ 1.0): The engine runs against the lab chain. Both use the same pack tables, with grain off, for scan, print, slide and B/W paper. Synthetic DNGs (three patterns, two color matrices, crop, blown highlights): mean ≤ 0.04, p95 ≤ 0.08. Real capture from the emulator camera (`lab/data/test/emulator_raw.dng`): mean ≤ 0.05, p95 ≤ 0.11. The raw stage alone deviates by at most 3·10⁻⁷.
- **Time in the emulator** (software GPU, 1280 × 960): raw stage 0.5 s, baking 0.3–0.5 s, film 1.7 s alone. Next to the running viewfinder, the film needs ≈ 16 s. Only the Pixel gives meaningful values (budget 04 §8: 12 MP ≤ 2 s).
- **Scene light:** "Automatisch" (automatic) measures the light of the capture at development (neutral color → CCT). Since 01.11.2026 the viewfinder estimates it continuously from the camera's white balance:
  - SENSOR_NEUTRAL_COLOR_POINT about three times per second.
  - Color temperature with the camera's DNG color matrices like the raw stage (C API `nlg_scene_cct`, native test against the raw stage).
  - Smoothed in mired.

  If the estimate deviates by more than 10 mired from the baked color temperature, the viewfinder rebakes (at most every 2 s, with cross-fade). Display: "Licht der Kamera" (light of the camera). In the emulator: 5006 K, equal to the measurement in the DNG. A fixed choice (daylight, shade, tungsten) applies to both.
- **Tests:** native `test_raw` (4 cases) and `test_develop` (12 pairs), instrumented `CaptureEndToEndTest` (capture, JPEG upright and with content, DNG, recipe, redevelopment).
- **Memory (01.11.2026):** The peak at 12 MP is 183 MB main memory (16 bytes per pixel). With denoising it is 275 MB = 24 bytes per pixel, with three planes for the wavelets (native test `develop_memory_12mp` with a synthetic 4000 × 3000 capture). Before, the computed value was ≈ 45 bytes per pixel (≈ 540 MB). Measures:
  - Raw stage: file in a fitting buffer. The code frees the mosaic after demosaicing. XYZ in the demosaicing buffer. Exposure meter with one copy instead of two (peak now 15 bytes per pixel).
  - Scene as fp16 directly into the staging buffer (no RGBA float copy). The code frees it afterwards. Input image on the GPU RGBA16F instead of RGBA32F.
  - Result directly from the fp16 readback buffer to sRGB 8 bit (table of all fp16 values, same rounding as before). The linear result exists only for tests.
  - Adjacency effects with two instead of three intermediate images.
  - Device memory per pixel: input 8, target 8, readback buffer 8 (host), adjacency effects 16 bytes. The Pixel cameras deliver raw at 12 MP by default.
  - **Strips (since 02.11.2026):** From 16 MP the development draws the film pass in strips of ≈ 8 MP (`OffscreenRenderer::set_tile_rows`). Light sources and halation (downscaled) run once for the whole image. Adjacency effects, Mackie lines, target and main pass run per strip, with a margin of 4 σ (adjacency effects) plus 4 σ (Mackie lines). The shaders receive the strip origin (`f.tile`) and compute grain, masks and halo in coordinates of the whole image. Device memory at 50 MP: input 0.4 GB, readback buffer 0.4 GB, strip ≈ 0.2 GB (before ≈ 2 GB). The result is bit-identical with the whole drawing. The native test uses eight strips and grain, halation, adjacency effects, Mackie lines, light leak, graduated filter, dodging and light sources. 12 MP in four strips equals the whole image. The raw stage still sets the peak in main memory (24 bytes/pixel, at 50 MP ≈ 1.2 GB). The measurement on the Pixel will show whether that suffices on the device.
  - Parity unchanged (emulator capture ΔE2000 mean 0.058, p95 0.13).
  - **Time:** The engine core is now also in the debug build with `-O2`. The test build is RelWithDebInfo. Before, raw stage and baking ran unoptimized. 12 MP in the emulator (2 cores): raw stage with denoising 2.0 s, baking 0.1 s, film 4.7 s (software GPU).
- **ZSL ring buffer and burst merge (tier A, 01.11.2026):**
  - **Ring buffer:** On tier A (raw series ≥ 10 fps) the raw output runs along in the viewfinder. The last 6 frames stay in memory with their capture data (matched via SENSOR_TIMESTAMP). On release the viewfinder briefly switches to "preview only", so that the camera stream does not stall while the app writes the DNGs. Afterwards it refills the ring. A single frame takes the newest frame (without shutter lag).
  - **Merge** (`lab/nlglab/sources/merge.py`, engine `develop/merge`, C API `nlg_merge_dngs`):
    - It uses gray-value quads and a pyramid with four levels.
    - Global shift: middle image half, clipped L1 sum, robust against moving objects. Then it aligns per tile (16 × 16 quads, grid 8) locally around the global shift. The integer quad shift preserves the Bayer phase.
    - Robust merge per tile: weight c σ_d² / (c σ_d² + max(msd − σ_d², 0)) with σ_d² from the NoiseProfile. The blending function is raised-cosine.
    - The result is a DNG of its own with 16 bit (color tags, opcodes and crop of the reference, NoiseProfile divided by N_eff). The app then develops it like a single frame.
    - The engine computes in two passes. The memory does not depend on the frame count.
  - **Parity:** Engine against lab to one rounding step (16 bit) with five frames with camera shake and a moving object. For this test the lab computes with float32 input like the device, because in structureless tiles the alignment is not unique. Lab tests: noise reduction about 1/√N, no ghosting with motion.
  - **Emulator:** 4 frames, N_eff 3.8, capture to JPEG 3.2 s (`CaptureEndToEndTest.burstFromRingBufferIsMerged`). The recipe names `mergedFrames` and `nEff`.
  - Not yet available: additional short frames for the highlights (exposure bracketing), trailing frames after release, merge in frequency space.
- **First measurement on the Pixel (02.11.2026, Pixel 11 Pro, Tensor with PowerVR GPU):** All 59 native tests run on the device. A bug showed up that the emulator does not show: The offscreen film pass copied into the readback buffer without a dependency. Every developed image was black (fixed with 6c66fb9). Afterwards: film parity ΔE 0.03, development ΔE ≤ 0.07, development space ≤ 0.07. Times: baking 70–210 ms per film. Development of 1.3 MP (emulator capture): raw 1.0 s, film 1.8 s. At 12 MP: raw stage 4.6 s, film 6.6 s, peak 275 MB main memory. The budget "12 MP film only ≤ 2 s" (04 §8) is thus clearly missed.
- **Second measurement on the Pixel (03.11.2026), 12 MP:** Film 0.8 s instead of 6.6 s. The parts: upload 0.2–0.3 s, GPU with readback 0.22 s, allocate and encode 0.3 s. The effect comes from a03a769. The raw stage was now the largest part at 4.6 s, of which denoising was 4.1 s. Changes:
  - A shared parallel helper distributes rows in small blocks. The Pixel has fast and slow cores, and the even split waited for the slow ones.
  - Exact median via two histogram passes instead of `nth_element` on one core.
  - The code smooths level 0 once for noise measure and decomposition.
  - Threshold and sum directly in the smoothing.
  - Work buffers without zeroing.
  - Threshold in float (deviation from the lab unchanged 4.8·10⁻⁷).

  Result: raw stage 2.3 s (denoising 2.0 s), development total ≈ 3.1 s instead of 5.5 s. The 2 s budget is still missed. The next step is denoising on the GPU (compute, like the film). Then comes the measurement with a real Pixel capture in the app.
- **Open for M3:** Breakdown of the film time on the Pixel (upload, GPU, encode, output in the test since 6c66fb9). From it follows the optimization to the budget. Also open: 50 MP on the device.

**Status M5 (25.10.2026): gallery and development space v1 run on the emulator. The usability test with photographers is pending.**
- **Gallery** (`feature/gallery`): Captures of the app, newest first, thumbnails from the MediaStore. The view shows film, output, light (measured or chosen), status "Schätzung" (estimate) for aging/cross, capture time and size. Deleting needs a confirmation (DNG, recipe, JPEG).
- **Development space** (`feature/darkroom`, engine `DarkroomSession`): The raw stage runs once. The preview image has at most 1600 px (box mean like in the lab). A change of the look (film, process, output, light, filter, aging) rebakes. A change of the controls (exposure, push, contrast, grain, halation, adjacency effects, brightness, for scan CC filtration, for print printing lights) only renders. Every value shows its origin ("Preset"/"Geändert" (changed)) and the user can reset it individually. Status label: "Original"/"Angepasst" (adjusted), plus "Schätzung" (estimate). Before/after by press and hold. "Entwickeln" (develop) writes the recipe and develops in the background at full quality. The new JPEG replaces the earlier one.
- **Engine:** `OffscreenRenderer` builds pipeline, halation and adjacency effects once per look. A control costs ≈ 0.2 s in the emulator (software GPU, 640 px). Parity of the preview image against the lab for three looks: ΔE2000 mean ≤ 0.05.
- **App-wide:** Three services in `core/media` share the work on the finished photo:
  - `DevelopService` holds the one developer (queue, lock, depth, file output, lens correction, TIFF export, darkroom sessions).
  - `PhotoExport` handles film border, contact sheets, DNG export and the copy for sharing without location.
  - `RollService` manages the film rolls (lab, developing the roll, resuming after start) and develops via the `DevelopService`.

  Viewfinder, gallery and development space access all three. The download of downloadable models (`ModelStore`) lives in its own module `core/models`, so that `feature/settings` does not depend on `core/media`. Labels of the film blocks and the scene light live together in `core/design` (`FilmLabels`, `SceneLight`). The building blocks of look editing (look card, tabs, controls, film selection, lenses) live in `core/lookui`. Presets Factory and development space use them together.
- **Tests:** native `darkroom_proxy_matches_lab`, instrumented `DarkroomGalleryTest` (session, looks, controls, redevelopment with cross, screens, delete). It uses the emulator capture from `lab/data/test`.
- **Schema, groups, own presets, A/B (01.11.2026):**
  - **Schema in the pack** (`nlglab pack-schema`, also in `pack-export`): `schema.json` has format 2 since plan 3 of the modular pipeline. Plugins that belong to modules refer to the block `modules` with the parameters per module (see docs/46 §8.2). It lists 148 values of the 14 plugins (as of 30.11.2026) with type, unit, range, level and group. It also gives their effect on the device:
    - `live`: uniform value, e.g. push, grain strength, CC filtration
    - `bake`: set at baking, e.g. halation radius and strength per layer, adjacency effects per layer, grain size, moving grain, reciprocity
    - `lab`: precomputed data, e.g. spectra and curves (until 9.11.2026 also the grain microstructure)

    The preset values for each film and output are under `values`.
  - **Controls from the schema:** The development space builds the controls per group (color & tones, reciprocity, halation, sharpness & edges, grain, scan/print/paper/viewing). Basic values always show. All values show in expert mode. Lab values are visible, but the user cannot change them on the device. Origin per value: preset, own preset, changed. Reset per value and per group. Labels come from a table (`ParamLabels`, English/German).
  - **Group takeover** (halation, sharpness, grain, reciprocity): "Übernehmen von…" (take over from…) per group. Engine (`BakeOptions.groups`/`values`, C API `adjust` as JSON) and lab (`pack_adjust.py`, `pack-bake --group-from/--set`) follow the same rules. The reciprocity table shifts to the film's sensitivity. Adopted grain keeps the layer structure of the own film. Black-and-white grain on color film gives the same pattern in three layers instead of one silver image (notice in the app, 02 §7). The same rule now also applies in the lab's exact preset resolution. Grain size on the device: until 9.11.2026 the app scaled the texture (approximation). Since 9.11.2026 it acts in the cell grain on mass, clumps and clouds (docs/11 §3.4). `grain.sizeFactor` is in the pack.
  - **Own presets** (`UserPresets`, JSON in filesDir/presets): look, controls and adjustments. The user saves and deletes them in the development space and selects them in development space and viewfinder (own compartment). The recipe carries `adjust` and `userPreset`. Development and viewfinder bake with the adjustments.
  - **A/B comparison:** second preset (film or own) on the same photo, switch A/B. Before/after stays.
  - **Status:** "Original" only with an unchanged film preset. Exposure, brightness, filtration and printing light do not change the status (09 §4.4).
  - **Tests:** lab against exact preset resolution (halation, edges, reciprocity, groups), native against `pack-bake --set/--group-from` (5 cases), JVM (`PluginSchemaTest`, `LookValuesTest`), instrumented `DarkroomGalleryTest.groupsValuesAndUserPresets`.
- **Open for M5:** Usability test with photographers.

**Status M6 (01.11.2026): settings phase 1 (09 §8) implemented.**
- **Framework** (`core/settings`): `AppSettings` as versioned JSON in Jetpack DataStore (instead of Proto, without code generator). Unknown values fall back to the default. `SettingsRepository` is a StateFlow with device capabilities (wide-gamut display, location, orientation sensor). The catalog (`SettingsCatalog`) holds key, group, texts, options and requirements. The app generates the settings page from it (groups, search, grayed-out options with reason).
- **File** (own output stage of the engine, `develop/output`, `jpeg`, `icc`): JPEG with 4:4:4 or 4:2:0 per compression level (grain-faithful 95, balanced 90, small 82/4:2:0). The quality is like libjpeg, and we checked PSNR. ICC profile v4 for sRGB or Display P3 from the primaries. EXIF (camera, time, exposure, color space, GPS). Display P3 converts from the linear result and maps hue-preservingly. Slide and print outputs thus keep colors outside sRGB.
- **Film format and size:** Aspect ratio as virtual film format. The crop is at the center, and the grain scale comes from the long format side (e.g. 56 mm for 6×6). Downscaling to 8/4/2 MP uses Lanczos 3 in linear light. The DNG keeps the full sensor area. The recipe keeps the file settings (`file`).
- **Location:** off by default. When the user switches it on, the app shows an explanation and then asks for the Android permission. It uses LocationManager without Google services and makes a single request when the viewfinder opens. On release, it uses the last position (at most 2 min old). "Approximate" rounds to ≈ 1 km. GPS is in the JPEG (EXIF) and in the DNG (DngCreator). We checked this in the emulator.
- **Viewfinder:** The viewfinder area has the sensor's aspect ratio (before, at 9:20, a large part of the width was cut off). Above it: format mask and grid (3×3, 4×4, golden ratio, Fibonacci spiral, diagonals). Also above it: virtual horizon (TYPE_GAME_ROTATION_VECTOR, low-pass 100 ms, green from ±0.5°, released from ±1°, haptics). The recipe stores the roll angle. Live preview: energy saving (at least L2), balanced (control), maximum (L0), off (neutral, film only in the photo).
- **Quick access:**
  - Brightness = exposure of the film.
  - Shadows = black point of the output (scanner black density, stray light of the projection, paper D-max). It is a new live value, `shadows`.
  - Color temperature = lab filtration in mired, ±150 mired (Planck: 0.35 CC yellow or 0.14 printing light points per mired). For slides it is a color filter in the light of light table or projector. The result of the projection is per channel times 10^(0.01·CC), without new baking. It does not apply to B/W paper.
  - None of these values changes the "Original" status.
- **Tests:**
  - JVM: `AppSettingsTest`.
  - Native: `test_output` (format, size, color space, ICC, JPEG, TIFF, development as JPEG).
  - Instrumented: preview off/on, photo with 1:1, 2 MP, Display P3 and GPS in the EXIF.
- **Export and sharing (M6):** Gallery with "Teilen" (share), "DNG" and "TIFF 16 bit". DNG to Download/NLG (unchanged). TIFF 16 bit with ICC, redeveloped per the recipe (film format, size and color space like the photo). The JPEG with ICC is the normal result. Sharing uses FileProvider from cache/share.
- **Privacy (M6):** Location only on request (above). "Standort beim Teilen entfernen" (remove location when sharing, default on) rewrites the EXIF block of the shared copy without GPS. The original keeps it (instrumented test). The privacy policy is in the settings (no internet permission, what the app stores, location, crash reports, deletion).
- **Crash reports (M6):** local, and only with "Absturzberichte auf dem Gerät sammeln" (collect crash reports on the device, default off).
  - The default handler catches Kotlin exceptions (version, device, thread, call stack, but no images, locations or recipes).
  - A signal handler of the engine catches native crashes (`nlg_crash_reports`, only async-signal-safe calls, then it calls the previous handler).
  - The settings page shows, shares (FileProvider) and deletes the reports. The app sends nothing.
- **Pack signature (M6, 01 §9):** `signature.json` in the pack contains Ed25519 over the canonical list of the SHA-256 values of all files. `nlglab pack-sign` creates it and runs automatically after `pack-export`/`pack-schema` when the key is present. When it opens a pack, the engine verifies the signature with the built-in public key (`engine/src/film/pack_key.h`). When it reads a file, it verifies the file against its hash. The engine rejects unlisted files, modified files and packs without a signature. SHA-256/512 and Ed25519 verification are our own implementations (minSdk 29 has no Ed25519). The lab generates the round constants exactly. The engine computes the curve constants at runtime from their definition. We checked the code with FIPS and RFC 8032 test vectors. **The private key lives only locally under `lab/keys/pack_ed25519.key` (not in the repository) and must be backed up.** Without it, nobody can sign new packs.
- **Not yet in phase 1:** JPEG XL, WebP, Ultra HDR, conversion filter in front of the lens, free assignment of quick access (phase 2). GPS in the merged DNG is also missing (the JPEG has it).

**Status M4 (25.10.2026): halation, adjacency effects, quality levels, frame rate and ADPF implemented. Grain and reciprocity exist since M2. Open: measurement K3/K4 on the Pixel.**
- **Quality levels** (07 §9, `QualityGovernor`): L0 full, L1 without adjacency effects, L2 surface 75 %, L3 without halation and surface 50 %. Film tables and grain always stay on.
  - `SurfaceHolder.setFixedSize` makes the surface smaller. The display controller upscales for free.
  - Down after 1.5 s above 90 % of the budget, at headroom ≥ 0.85 or "moderate" warm. At "severe", go to L3 immediately. Up only after 10 s below 60 %.
  - On the emulator the controller steps down to L3, as expected (end-to-end test).
- **Frame rate:** 30 fps when operating, 15 fps after 10 s without touch (`CONTROL_AE_TARGET_FPS_RANGE`, fixed range preferred).
- **ADPF:** `PerformanceHintManager` session for the camera thread (Android 12+). Target time = frame budget. The app reports the duration per frame.
- **Adjacency effects:** The density arises at full resolution (`dens_src`, since plan 5b: `modules/adjacency/prepass/adjacency_src.frag`). `adj_blur` blurs it per layer (horizontal, vertical). `film.frag` adds a · (D − G ⊛ D). As in the lab, this applies only for σ ≥ 0.5 pixel. In the viewfinder at ≈ 15 µm/px that is σ 3–4 pixels. Parity ΔE2000 at most 0.1. Cost: one additional full-frame pass plus two blurs. It is the first candidate for the thermal levels.
- **Flow:** Halation in three small passes before the main pass.
  - `halo_src` (since plan 5b: `modules/halation/prepass/halation_src.frag`): red-layer exposure, downscaled by 1, 2 or 4 depending on the radius, as in the lab.
  - `halo_blur` (since plan 5b: `modules/halation/prepass/halation_blur.frag`): two Gaussian kernels in two directions.
  - `film.frag` reads the result and adds it to the exposure.
  - Shared shader part in `film_common.glsl`.
- **Deviation from 08 §4:** The halo comes from the current frame instead of from N−1. `halo_src` (since plan 5b: `halation_src`) reads the camera image directly at small resolution. So there is no full intermediate image and no offset in pans.
- **Parity:** per film also the case "halation" and a lamp in the dark (halo red, double red exposure next to the lamp). ΔE2000 at most 0.13.
- **Cost:** `halo_src` (since plan 5b: `halation_src`) evaluates f² exposures per small pixel (like the lab: mean of the exposure). That costs as much as the main pass. On the emulator: 160 → 260 ms per frame. Option after the measurement on the Pixel: 4 bilinear taps instead of 16 evaluations (mean of the color instead of mean of the exposure). The deviation is small with a soft halo.

After that, phase 2 from 05 follows: multi-frame merge, raw live preview, depth and bokeh, color aberrations, film zebra and film histogram.

**Do early, because cheap and risky:** The camera capability report from M1 should run on all reachable devices as soon as it exists. Device fragmentation is the biggest technical risk (05).

## 8. Open Decisions

1. **Test devices:** Which real Android devices are available? Without a device the work ends after M0 at the emulator. Recommendation for the start: a current Pixel (raw, tier A, energy measurement via ODPM).
2. **Team and pace:** 05 plans with a core team. If we first build the app alone with AI support, the same order applies. Each milestone is then smaller.
3. **Package ID and account:** We decided the package ID on 02.11.2026: `de.mb.nlg` (debug `de.mb.nlg.dev`). The code namespace stays `app.nlg`. Open: Play Console account for the internal beta.
4. **minSdk:** 04 names Android 10 (API 29). ADPF hints exist from API 31. Below that, the preview runs without this clock selection. Recommendation: stay at 29, enable features by API level.

## 9. Work List of Open Items (Status 25.10.2026)

This list comes from the statuses in §7 and `lab/WORK_PLAN.md`. We tick an item off after the commit. "Blocked" means: the item needs hardware, people or data that are missing here.

**Doable without a device (emulator, lab):**
- [x] M2: cross-fade when switching films (07 §6, ≈ 150 ms)
- [x] M2: B/W paper in the viewfinder (done with c4cac1f, the status above was out of date)
- [x] M5: save own presets
- [x] M5: take over groups from other presets
- [x] M5: A/B comparison of two presets
- [x] M5: controls from the complete plugin schema
- [x] M3: memory demand at 12–50 MP (fp16 input, film pass from 16 MP in strips, see status M3)
- [x] Raw stage: highlight reconstruction
- [x] Raw stage: lens shading opcode (GainMap) and distortion opcode (WarpRectilinear), plus defective pixels
- [x] Raw stage: compressed DNGs (lossless JPEG, also tiles)
- [x] Raw stage: denoising
- [x] M3: ZSL ring buffer and burst merge (tier A)
- [x] Scene light from the camera's white balance
- [x] Creative blocks in the viewfinder: graduated filter, light sources/blur/veil, light leak, multiple exposure, darkroom
- [x] M6: settings phase 1 (09 §8)
- [x] M6: export (DNG, TIFF, JPEG with ICC)
- [x] M6: pack signature
- [x] M6: crash reports (local, opt-in)
- [x] M6: privacy (location, metadata when sharing, explanation)
- [x] Simple view of the viewfinder (docs/14): viewfinder image, shutter, zoom, focus, brightness, shadows, preset choice, switch camera (status 2026-11-02. Still to check on the Pixel: zoom levels, focus states and front camera)

- [x] App starts in the viewfinder. Menu (gear) with settings, gallery, camera report (56a1bb5)
- [x] HDR capture (docs/16): highlight-protecting series (M1), exposure bracketing (M2), series + highlight frames (M3), automatic choice (03.11.2026. To check on the Pixel: M2/M3 and the starting values of the rules. Night series later)
- [x] Presets Factory (docs/15): dialog for creating and editing presets, replaces the full view (03.11.2026. Film cards deliberately have no preview image, docs/15 §10. Open: measurement on the Pixel)
- [x] Lab and app: color print on color print paper (Abzug Glanz, Abzug Seidenmatt). At that time it came from a downloaded datasheet (02.11.2026). Since 12.11.2026 it comes from our own model (docs/02, "Eigenes Filmmodell" (own film model)). We estimated paper white and the target of the light determination.

**Check on 02.11.2026 (emulator):** native engine tests 59/59, JVM 40/40, lab 249 (plus 6 new for the color paper), instrumented app 13/13 and modules 3/3. The cross-fade shows an intermediate image on the software GPU. Caution: If the emulator's storage is full, Gradle does not install the app, runs 0 tests and reports success anyway. `engine/run_tests.sh` therefore cleans up its test data (≈ 600 MB) after the run. Always check the result against the number of tests (`app/build/outputs/androidTest-results/connected/debug/*.xml`).

**Blocked:**
- Pixel (device not connected or locked):
  - YCbCr path with external format.
  - Frame rate/latency.
  - Measurements K0–K4.
  - Camera linearization from raw/YUV.
  - 12 MP budget: the film part (0.8 s) meets it, but the development total is ≈ 3.1 s instead of ≤ 2 s. Measure the effect of 81d5a8c on the device. If it is not enough, move denoising to the GPU.
  - Capture in the app with a real Pixel capture.
  - HDR M2/M3, zoom levels, focus and front camera on the real camera.
  - Device report done (`devices/camera-google-pixel-11-pro.json`).
- People: usability test with 3–5 analog photographers (M5).
- Data: Interimage (DIR) needs reference shots (real film shots with color chart). A second color paper (model DS-22) needs a datasheet with a characteristic. The loaded datasheet has none.
- Account: Play Console (§8). We decided the package ID (`de.mb.nlg`).
