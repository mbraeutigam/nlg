# 36 – Compliance Scan

Report of 8.11.2026, at the user's request. The project must contain no brand names. Everything that the project uses must be under a free or open-source license that also permits commercial use. This applies to papers, development methods, lenses, effects, libraries and AI models. The report lists what is not commercially usable and gives alternatives.

**Note: technical assessment, not legal advice.** The report names legal questions as such (§6, §10). The operator assesses the risk (§13).

**Basis:**
- docs/06 (names and brands), docs/03 and docs/07 (lens, depth), docs/35 §12 (lens sources)
- Generated license list `app/build/generated/assets/debugLicenseList/licenses/libraries.json`
- `engine/third_party`, `lab/sources`, `lab/data`, packs under `core/presets/src/main/assets/packs`

**Status:** Findings. The scan did not change the project. Measures are in §9, open decisions in §10.

## 1. Result in brief

1. **The shipped product is brand-free.** Code, texts, manifest, shaders, packs and file names contain 0 hits.
2. **Names still appear in comments in the code and in the lab files:** 14 places in 9 files, one of which flows into generated reports. In addition there are names in planning documents and in the provenance database of the lab.
3. **The shipped code contains no GPL and no non-commercial license.** All 107 Maven libraries are Apache-2.0. The native library libjxl is BSD-3 with a patent license.
4. **Mandatory notices are missing:** "Über NLG" (about NLG) does not list these items. NOTICE files (Apache-2.0), libjxl with PATENTS, highway, brotli, skcms, the AI model and its training data.
5. **Not usable or unclear:**
   - the JSON license of a test library,
   - several planned depth models (non-commercial license),
   - a test image with unclear rights,
   - CIE tables without an explicit embedding license,
   - datasheet facts as a legal question.
6. **For each of these points there is a free alternative** (§7).
7. **The user must decide** above all how to handle the internal model names (§10).

**License principle (user, 9.11.2026):** The project permits components and models under MIT, Apache-2.0, ISC or equivalent permissive licenses, free of charge and also commercially. The license of the model (weights, code) is decisive. The project documents the origin of the training data (C8, model card). It is not a reason for exclusion.

## 2. Method

| Check | Procedure | Scope |
|---|---|---|
| Brand names | Regex with word boundaries over all tracked files, without third-party code and build | 1333 files |
| Software and models | Generated license list, `engine/third_party`, Gradle dependencies, model files | 107 Maven libraries, 4 native parts, 1 model |
| Data origin | `lab/` (sources, data, reports), packs, test files | about 400 digitized curves, 196 pack files |
| Licenses online | Web search for license texts, model cards and standards bodies | Sources in §11 |

Limits:
- The regex scan finds only names from the blocklist. The scan notices a new name only after someone extends the list (C2).
- Licenses of weights and training data partly come from secondary sources. The report notes this.
- The scan did not research patents (C9).

## 3. Brand names

### 3.1 Findings

State of the inventory: 11.11.2026. On 12.11.2026 the datasheet tools, sources, curves and reports were removed from the repo (§3.2). The paths below name the earlier state.

| Category | Count | Locations | Measure |
|---|---|---|---|
| Shipped product | 0 | Kotlin, all `strings.xml`, manifest, engine C++ and shaders, assets incl. packs (196 files, also binary), pack ids, file names | none. A check test secures it (C2) |
| XMP | 0 product references | only the namespace URI of the XMP specification | none |
| Process abbreviations in UI and code identifiers | 0 | – | none |
| Manufacturer name in lab comments and docstrings | 8 places | `lab/tools/build_film.py:134`, `lab/tools/build_print.py:117` and `lab/tools/digitize_raster.py:13` (both removed on 12.11.2026), `lab/tests/test_reciprocity.py:51`, `lab/README.md:89`, `lab/presets/output/cinema-print.yaml:1` (the file was removed on 12.11.2026) | replace with "manufacturer datasheet" (C1) |
| **f-string that writes into reports** | 1 | `lab/tools/build_print.py:120`: the manufacturer name ended up in `lab/reports/*.md` (not in packs) | done 12.11.2026: tool and reports removed |
| Process abbreviation of the color print in comments | 5 places in code, 3 in lab files | `engine/src/film/pack.cpp:982`, `lab/nlglab/pack.py:50`, `lab/nlglab/preview.py:214`, `lab/nlglab/plugins/print_film.py:147`, `lab/presets/output/print-glossy.yaml:1`, `print-silk.yaml:1`, `lab/tests/test_paper_color.py:1`, `lab/WORK_PLAN.md:25` | replace with "color print process" (C1, decision 2) |
| Root README | 2 lines | `README.md:83` and `:96` name competitor apps and two film manufacturers as models | delete. On publication this would be marketing in the sense of docs/06 (C1) |
| docs/21 | 1 line | `docs/21-photo-size-simple-mode.md:57` lists the old brand name of the character as a UI name (docs/34 has already renamed it to "Lichtleck") | adjust the line (C1) |

Together: 14 places in 9 files in comments and texts. Nothing in Kotlin.

### 3.2 Allowed internally but no longer wanted

docs/06 allows model names internally. The user now wants no names in the project. Affected:

| Area | Scope |
|---|---|
| Planning documents | about 55 lines in 11 documents (columns "Model (internal)", mainly docs/02, 03, 06, 11, 13) |
| Digitization sources | `lab/sources/digitize/*.yaml` (20 files with manufacturer names in the file name): removed 12.11.2026 |
| Film sources | `lab/sources/films` (18 files): removed 12.11.2026 |
| Datasheet directory | `lab/sources/datasheets/QUELLEN.md`: removed 12.11.2026 |
| Digitized curves | `lab/data/datasheets/**` (202 CSV with provenance header): removed 12.11.2026 |
| Reports | 19 of 20 files `lab/reports/*.md` name sources: removed 12.11.2026 |

In total about 290 files left the repo on 12.11.2026. The user decided that only the current state counts. The Git history remains unchanged. This resolves the contradiction between "no names" and "document the origin" for these files. The origin of our own data is in the `PROVENANCE.yaml` files (§6).

## 4. Software and licenses

### 4.1 Shipped

| Component | License | Commercial | Obligation |
|---|---|---|---|
| 151 Maven libraries in the release build, 153 in the debug build (state 22.12.2026: AndroidX, Compose, Kotlin, Coroutines, DataStore, CameraX with Guava, Media3, Dagger and Okio, LiteRT 2.5.0 incl. native parts (debug build only since 02.12.2026, the release build has a stub without LiteRT), listenablefuture, jspecify) | Apache-2.0, except checker-qual | yes | Show license text (present: `assets/licenses/apache-2.0.txt`) and merged NOTICE files. **NOTICE merging is missing.** |
| checker-qual (via CameraX and Guava, annotations) | MIT | yes | Notice: text with copyright in `assets/licenses/mit.txt` |
| libjxl (`engine/third_party/libjxl`, static, encoder only) | BSD-3 plus PATENTS | yes | Notice. The patent license terminates upon a patent suit against the library. |
| highway | Apache-2.0 or BSD-3 | yes | Notice |
| brotli | MIT | yes | Notice |
| skcms | BSD-3 | yes | Notice |
| JPEG parts of the engine (IDCT, tables) after libjpeg | License of the Independent JPEG Group (IJG) | yes | The sentence "This software is based in part on the work of the Independent JPEG Group." is in "Über NLG" (since 11.11.2026) |
| C++ runtime of the NDK (libc++, `libc++_shared.so`) | Apache-2.0 with LLVM exceptions | yes | Entry in "Über NLG" with license text `app/src/main/assets/licenses/libcxx.txt` (since 11.11.2026) |
| NDK, Vulkan | System libraries | yes | none |
| glslc | Apache-2.0, build only | yes | none (not in the APK) |
| Cryptography `engine/src/util/crypto.*` | own implementation after TweetNaCl (public domain), FIPS constants | yes | none |
| Fonts and icons | no third-party fonts, own vector icons | yes | none |

Remarks:
- The list comes from the debug build and therefore contains test and tooling artifacts. It must come from the release build (C3).
- The Gradle list does not capture submodules. libjxl, highway, brotli and skcms are therefore missing in "Über NLG" (C3).
- lcms2, libpng, libjpeg-turbo, zlib and sjpeg are under `third_party` but are not built. They need no notice.
- The private pack key `lab/keys/pack_ed25519.key` must never go into the repo or the APK. Check that Git ignores it (C3).

### 4.2 Test and lab only

| Component | License | Commercial | Obligation or measure |
|---|---|---|---|
| `org.json:json` 20240303 (test) | **JSON license** ("shall be used for Good, not Evil", not recognized as open source) | unclear | **replace** (C4, §7) |
| JUnit | EPL-1.0 | yes (test only) | none |
| numpy, scipy, colour-science | BSD-3 | yes | none (lab) |
| rawpy (removed since 26.11.2026) | MIT, with LibRaw (LGPL-2.1 or CDDL-1.0) | yes | no longer applies: lab and app use only our own DNG reader. If LibRaw ever comes into the app, choose CDDL or build our own DNG parser. |
| tifffile, pyyaml, pytest | MIT | yes | none |
| pillow | HPND | yes | none |
| pypdfium2 | Apache-2.0 or BSD-3 | yes | add to `pyproject.toml` |

## 5. AI models

| Model | Use | License | Commercial | Note |
|---|---|---|---|---|
| EfficientDet-Lite0 (`feature/viewfinder/src/main/assets/models/efficientdet_lite0.tflite`) | Animal detection, **no longer applies: removed on 24.11.2026, no longer shipped** (history) | Apache-2.0 (automl, TF Model Garden) | yes | Notice in "Über NLG". Training data COCO 2017: annotations CC BY 4.0, images from a photo platform with mixed licenses (not shipped). Practically unproblematic. Residual risk: legal status of the training data is unresolved. |
| Depth Anything V2 Base, Large, Giant | Depth, planned | CC BY-NC 4.0 | **no** | replace (§7) |
| Depth Anything V3 Large | Depth, planned | according to discussion CC BY-NC, despite Apache metadata | **no, unclear** | avoid (§7) |
| Depth Pro | Depth, planned | Research license | **no** | replace (§7) |
| Metric3D checkpoints | Depth, planned | unclear | unclear | avoid |
| Depth Anything V2 Small | Depth, built in (download) | Apache-2.0 | yes | Training data documented: teacher CC BY-NC, pseudo-labels on SA-1B and other research data, issue #320 unanswered. According to the license principle (§1) no reason for exclusion, residual risk low. |
| MiDaS v3.1 small | Depth, not built in | MIT | yes | permissible according to the principle. Training data documented: e.g. excerpts from 3D movies, KITTI (NC). Check weights per backbone. |
| ZoeDepth | Depth metric, planned | MIT (builds on MiDaS) | yes | check weights |
| Selfie segmentation (MediaPipe) | Matting, planned | Apache-2.0 only from secondary sources | probably yes | check model card before building in |
| Hardware depth of the device (DEPTH16, dual pixel) | Depth | no model | yes | prefer where the device provides it. The Pixel 11 Pro does not provide it |

**Rule:** Only weights with Apache-2.0, MIT or BSD and documented origin of the training data (model card). No "weights only" without a license file.

## 6. Data

| Dataset | Origin | Legal situation | Commercial | Measure |
|---|---|---|---|---|
| Manufacturer datasheets (PDF) | third-party works | are not in the repo (`.gitignore`, never committed) | do not pass on | No excerpts, no diagram images. Complied with. |
| **Done 12.11.2026:** Digitized curves `lab/data/datasheets/*/*.csv` (about 400) and the pack data baked from them at the time (`core/presets/src/main/assets/packs/films/*`: d_curves, dyes, layer_response, base, grain, `film.json` with `dataStatus: "datasheet"`). The curves left the repo. Regenerated packs come from our own model (`dataStatus: estimate`, docs/02 "Own film model"). The table row describes the earlier state. | self-digitized from datasheets | Numbers are technical facts. **Legal question:** facts from third-party datasheets in a sold product. EU database right for the whole unlikely. In terms of competition law "exploiting the reputation": docs/06 addresses this. | according to assessment yes | own assessment (C10, §13). Safeguard: gradual own measurements (C12). Halation, interlayer and grain are already own estimates. |
| Derived lab data `lab/data/film`, `lab/data/print` | own calculation | free | yes | Provenance file (C8) |
| Push/pull tables `lab/data/film/<id>/push.csv` (formerly `lab/data/develop`, from datasheets, removed 12.11.2026) | own model | free | yes | none |
| Scanner placeholders `lab/data/scan/neutral` | synthetic | free | yes | none |
| Density status A/M `lab/data/densitometry` | own Gaussian approximation, ISO 5-3 not copied | free | yes | **done 12.11.2026:** approximation and calibration tool removed, not used in the running code |
| Lab presets | own | free | yes | none |
| CIE data (`packs/basis/cmfs.bin`, `d_series.bin`, standard illuminants A, FL, LED in `lab/nlglab/spectral.py`, via colour-science, BSD-3. Since C6 own approximation in `lab/nlglab/cie_approx.py`, without FL and LED) | CIE tables | CIE provides them openly with a DOI but **without an explicit license for commercial embedding**. The ICC adopts them "with permission of the CIE". Risk low. | replaced by approximation | done (C6, §12): own formulas instead of CIE tables |
| ColorChecker spectra (Ohta 1997, via colour-science) in `lab/nlglab/sources/chart.py` | Literature | no license found. Lab reports only. | unclear, risk low | own spectral measurement (§7) |
| Test image `lab/data/test/emulator_raw.dng` (bundled in androidTest assets, not in the release) | Scene of the Android emulator | Rights unclear | unclear | **replace** (C5, §7) |
| Newson grain model, Jakob/Hanika upsampling (own implementation, Mitsuba reference BSD-3), HDR+, Reinhard, Debevec | Literature | Methods free, texts not taken over | yes | **Patent review** before implementation, above all Hullin flares (K7) and possibly the grain model (C9) |
| Lenses (docs/35 §12) | expired patents, refractiveindex.info (CC0), rayoptics (BSD-3), optiland (MIT), lensfun (CC BY-SA, validation only) | free, legal questions are in docs/35 | yes | none |

## 7. Not commercially usable or unclear – with alternatives

| Item | Problem | Alternative (license, URL) | Recommendation |
|---|---|---|---|
| `org.json:json` in the test | JSON license with "Good, not Evil" is not a recognized free license. Test only, but in the license list. | `com.vaadin.external.google:android-json` (Apache-2.0, same API as the Android org.json), https://mvnrepository.com/artifact/com.vaadin.external.google/android-json. Or Gson (Apache-2.0). | use android-json (C4) |
| Depth Anything V2 Base/Large/Giant | CC BY-NC 4.0 | Depth Anything V2 Small (Apache-2.0), https://github.com/DepthAnything/Depth-Anything-V2. Or MiDaS v3.1 small (MIT), https://github.com/isl-org/MiDaS. | Small (decision 5) |
| Depth Anything V3 Large | NC according to discussion, metadata contradicts | as above | avoid |
| Depth Pro | Research license (license file on the model page at Hugging Face) | ZoeDepth (MIT, metric), https://github.com/isl-org/ZoeDepth | ZoeDepth only if metric depth is needed |
| Metric3D checkpoints | License unclear | ZoeDepth | avoid |
| Depth Anything V2 Small | License Apache-2.0. The training data (teacher CC BY-NC, issue #320) is documented. According to the principle no reason for exclusion | MiDaS v3.1 small (MIT) | stays in use, watch the issue |
| Hardware depth | – | DEPTH16 and dual pixel of the device, no model, no license question | use where the device provides it (C11) |
| Segmentation (selfie) | Apache-2.0 only from secondary sources | Check the model card. Otherwise depth plus threshold | check before building in |
| Test image `emulator_raw.dng` | Rights to the emulator scene unclear | 1. own Pixel capture. 2. CC0 file from https://raw.pixls.us/. 3. synthetic raw with `lab/tools/make_raw_vectors.py`. | own Pixel capture (C5) |
| CIE color matching functions and standard illuminants | no explicit embedding license | Analytic approximation after Wyman, Sloan, Shirley 2013 ("Simple Analytic Approximations to the CIE XYZ Color Matching Functions", JCGT 2(2)) as our own formula. D series and Planck are formulas. Or ask the CIE in writing, https://cie.co.at/data-tables. | Approximation in the product, original only in the lab (decision 3) |
| ColorChecker spectra | no license found | own spectral measurement | lab only, low |
| Datasheet curves (replaced since 12.11.2026, §6) | Legal question (§6) | own measurements: exposed gray wedges, densitometry, spectral measurement of real films | own assessment (§13), then replace gradually (C12) |
| LibRaw (if ever in the app) | LGPL-2.1 or CDDL-1.0 | choose CDDL, https://www.libraw.org/about. Or own DNG parser. | is used nowhere (lab without rawpy since 26.11.2026), no action needed |
| EfficientDet training data (COCO), no longer applies since 24.11.2026 with the model | Images with mixed licenses | Notice "trained on COCO (CC BY 4.0 annotations)". If needed, retrain the model with an open dataset. | Notice suffices |

## 8. Mandatory notices for "Über NLG"

| Notice | Content | Source |
|---|---|---|
| Apache-2.0 | License text and merged NOTICE files of all libraries | `assets/licenses/apache-2.0.txt`, NOTICE from the AARs |
| libjxl | BSD-3 text and PATENTS notice | https://github.com/libjxl/libjxl (LICENSE, PATENTS) |
| highway | Apache-2.0 | https://github.com/google/highway |
| brotli | MIT | https://github.com/google/brotli |
| skcms | BSD-3 | in the source tree of libjxl or `engine/third_party` |
| EfficientDet-Lite0 (no longer applies since 24.11.2026, entry in "Über NLG" removed) | Apache-2.0, "trained on COCO 2017 (annotations CC BY 4.0)" | https://github.com/google/automl |
| Library list | generate from the **release build**, without test and tooling artifacts | Gradle license plugin |

Depth Anything V2 Small (Apache-2.0): entry in "Über NLG". The model card and the license file are in the release package (docs/37 §5).

## 9. Action plan

| No. | Step | Effort | Decision needed |
|---|---|---|---|
| C1 | (Parts done with the removal of the datasheet tools and reports on 12.11.2026) Clean up lab comments, f-string in `build_print.py:120`, README (lines 83, 96) and docs/21. Replace process abbreviations with "color print process". Regenerate lab reports. | small | yes for process abbreviations (decision 2) |
| C2 | Brand check test: JVM test `BrandNamesTest` with blocklist `config/brand-denylist.txt`. Word boundaries, exception list. Checks `strings.xml`, assets incl. binary and file names, Kotlin, C++ and shaders, lab Python except the provenance folders. In addition APK check via `grep -a`. | medium | no |
| C3 | Extend "Über NLG": native licenses, NOTICE, models. Generate the list from the release build. Check that `lab/keys/pack_ed25519.key` is ignored. | medium | no |
| C4 | Replace `org.json:json` in the test with `android-json` | small | no |
| C5 | Replace test image `emulator_raw.dng` | small | no |
| C6 | CIE data: build in analytic approximation or ask the CIE | medium | yes (decision 3) |
| C7 | Move out or encode internal provenance | medium | yes (decision 1) |
| C8 | `PROVENANCE.yaml` per dataset: origin, license, processing, date | medium | no |
| C9 | Patent review of the rendering methods: own assessment, patent points implemented in docs/39 | medium | no |
| C10 | Own assessment (§13): datasheet facts in the product, database right, training data | small | no |
| C11 | Done on 9.11.2026: Depth Anything V2 Small (Apache-2.0) stays in use (license principle, §1). Model card and license file are in the release package (docs/37 §5). Hardware depth remains an option where the device provides it. | medium | no (decision 5 made) |
| C12 | Own measurements as a long-term replacement of the datasheet curves | medium, takes long | no |

Order: C4, C5, C1, C2 first (small, immediately effective). Then C3, C8. Before a sale C6 and the self-assessment C10.

## 10. Open decisions

| No. | Question | Options | Recommendation |
|---|---|---|---|
| 1 | Handling of internal model names (§3.2) | (a) move internal provenance to a private data repo, product repo brand-free. (b) keep internally but ids instead of names (source "DS-07", mapping table only in the private area). (c) leave as is. | (a) or (b). The origin remains necessary for provability. (c) contradicts the assignment. |
| 2 | Replace process abbreviations of the color print in comments? | yes / no | yes, descriptive "color print process" |
| 3 | CIE data | Approximation as own formula / ask the CIE | Approximation in the product. Inquiry in parallel if the accuracy of the approximation is not enough. User 9.11.2026: approximation, no inquiry. |
| 4 | Commission legal advice before the sale? | yes / no | dropped. User 9.11.2026 and 11.11.2026: no legal advice. The replacement is the self-assessment in §13 |
| 5 | Depth model | Hardware depth first. Then Depth Anything V2 Small or MiDaS v3.1 small. | Decided (user 9.11.2026): principle MIT/Apache/ISC. Depth Anything V2 Small stays in use. Hardware depth where the device provides it. |

## 11. Sources

- JSON license: https://www.json.org/license.html
- libjxl (LICENSE, PATENTS): https://github.com/libjxl/libjxl
- highway: https://github.com/google/highway
- brotli: https://github.com/google/brotli
- TweetNaCl: https://tweetnacl.cr.yp.to/
- EfficientDet-Lite0 (removed 24.11.2026): https://www.kaggle.com/models/tensorflow/efficientdet/tfLite/lite0-int8
- automl: https://github.com/google/automl
- Depth Anything V2: https://github.com/DepthAnything/Depth-Anything-V2 (issue #320: https://github.com/DepthAnything/Depth-Anything-V2/issues/320)
- Depth Pro, license file: https://huggingface.co/apple/DepthPro/blob/main/LICENSE
- MiDaS: https://github.com/isl-org/MiDaS
- ZoeDepth: https://github.com/isl-org/ZoeDepth
- LibRaw: https://www.libraw.org/about
- CIE data tables: https://cie.co.at/data-tables
- ICC, data for colorimetry: https://color.org/chardata/colorimetry/index.xalter
- raw.pixls.us (CC0 raw files): https://raw.pixls.us/
- refractiveindex.info: https://refractiveindex.info
- Jakob, Hanika, spectral upsampling: https://rgl.epfl.ch/publications/Jakob2019Spectral
- android-json: https://mvnrepository.com/artifact/com.vaadin.external.google/android-json
- Wyman, Sloan, Shirley 2013, JCGT 2(2): "Simple Analytic Approximations to the CIE XYZ Color Matching Functions"

## 12. State of the implementation (8.11.2026)

| # | Measure | State |
|---|---|---|
| C1 | Names in comments, README, reports, process abbreviations | done (process abbreviations descriptive, e.g. "color print process") |
| C2 | Brand check test | done: `app/src/test/.../BrandNamesTest.kt`, blocklist only as SHA-256 in `config/brand-denylist.sha256`. The affected files may contain only the APP14/XMP/MIME identifier from standards |
| C3 | "Über NLG" | done: JPEG XL parts (libjxl with PATENTS, highway, skcms, brotli) and the model of the animal detection with COCO notice in the list (model removed on 24.11.2026). Own license texts per project. The build collects NOTICE files (currently no library brings one) |
| C4 | Test library with JSON license | done: replaced by `com.vaadin.external.google:android-json` (Apache-2.0) |
| C5 | Test image | done: `lab/data/test/pixel_raw.dng`, crop 1280 × 960 from our own Pixel capture (`lab/tools/make_test_dng.py`). The emulator image is removed |
| C6 | CIE data | done (9.11.2026, user: approximation, no inquiry to the CIE): `lab/nlglab/cie_approx.py` contains these items. The standard spectral values 2° as a multi-lobe approximation after Wyman, Sloan, Shirley 2013. The daylight basis S0, S1, S2 as own 8th-degree polynomials (fitted once with `lab/tools/fit_daylight_basis.py`). M1/M2 by formula from CIE 15. Illuminant A as Planck 2856 K. Named illuminants: D50, D55, D65, D75, A. Packs regenerated and signed. Approximation against table on the ColorChecker (ΔE2000): standard spectral values alone mean 0.15 (D65) / 0.23 (A), max 0.76. With daylight basis mean 0.13–0.22, max 0.61. White point Δuv ≤ 0.0003. Whole film chain old against new (6 films × D55/D65/A, without grain): mean 0.04–0.29, max 1.22 (orange200 under A), otherwise ≤ 1.01. Lab tests and JVM tests green. Engine device tests still pending |
| C7 | Internal model names | done (decision: ids): datasheets DS-01 … DS-22, models without datasheet V-01 … V-05, lenses L-01/L-02. Mapping only locally in `lab/private/` (in `.gitignore`) |
| C8 | `PROVENANCE.yaml` per dataset | done: 48 files in `lab/data` and `lab/sources` (schema in `lab/data/PROVENANCE.md`). The base pack of the app is in `lab/data/packs/`, not in the assets, because the build signs and ships everything under `packs/`. Each file lists its open points under `offene_fragen` (open questions) |
| C9 | Patent review | Research in docs/39, own assessment, patent points implemented in docs/39 |
| C10 | Legal advice | dropped (decision 11.11.2026). Self-assessment and risk reduction replace it (§13) |
| C12 | Own measurements | brought forward (user 9.11.2026), plan in docs/40 |
| C11 | Depth model | done (9.11.2026): Depth Anything V2 Small (Apache-2.0) stays according to the license principle (§1). The training data is documented and no reason for exclusion. Depth Anything V2 Small: teacher CC BY-NC, pseudo-labels on SA-1B and others, issue #320 unanswered. MiDaS: among others 3D movies, KITTI NC. Download, settings, darkroom button "Tiefe berechnen" (compute depth) and internet permission (for the download only) stay. Entry in "Über NLG". Hardware depth remains an option, see docs/37 |

**Note on Git history:** Older commits still contain the names. They disappear only if someone rewrites the history (e.g. `git filter-repo`, then force push). Nobody has done this. It is necessary only if the repo is passed on or published.

## 13. C10 without legal advice (9.11.2026, confirmed 11.11.2026)

NLG is a hobby project. The user has no legal advice and does not want to pay for any. This section is the replacement for C10.

**This does not replace legal advice.** A residual risk remains. It is a documented self-assessment according to generally known legal principles. The wording is cautious, it names no rulings and it may be wrong. Courts decide on a case-by-case basis.

### 13.1 Datasheet facts (copyright)

| Question | Self-assessment | Risk reduction through design | Residual risk |
|---|---|---|---|
| May the product contain numbers that we read from third-party datasheets? | Copyright protects the form of a work (text, diagram graphics), not the technical fact. A characteristic curve as a series of measured values is a fact. A series of numbers that we only read off and recalculated takes over no design. Copying diagram images or texts would be critical. | No PDFs and no image excerpts in the repo (§6, complied with). Curves are self-digitized and processed further (density, dyes, partial layers). Origin per dataset in `PROVENANCE.yaml` (C8). In the long term own measurements instead of datasheet curves (C12). | low |

### 13.2 Database right (§§ 87a ff. UrhG, German Copyright Act)

| Question | Self-assessment | Risk reduction through design | Residual risk |
|---|---|---|---|
| Does taking over many curves infringe a database producer right of the manufacturer? | The right protects databases with substantial investment against the extraction of a substantial part. A datasheet is more a product description than a database. The numbers arose as a by-product of production. They did not come from our own investment in collecting the data. We take over a small part per film, not the entirety of a manufacturer. It remains unclear how to count "substantial". | No passing on of the raw curves in the app. The app contains only baked, computed data. Curves are part of our own calculation chain. Gradual replacement by own measurements (C12). Origin documented (C8). | low to medium |

### 13.3 Competition law and exploitation of reputation

| Question | Self-assessment | Risk reduction through design | Residual risk |
|---|---|---|---|
| Is it unfair to "emulate" a film (exploiting reputation, imitation)? | It becomes dangerous when names, packaging or logos create the impression of a connection to the manufacturer or exploit its reputation. An own implementation under an own name that merely describes the behavior physically is as a rule less critical. Trademark law does not apply as long as no third-party brand appears in the product, in the store listing or in advertising. | No brand and film names in the product (C1, C2, C7). `BrandNamesTest` secures this. Own names and own design of the films. No advertising with manufacturer names, also not in store texts and keywords. No statement like "looks like film X". | low |

### 13.4 Patents (docs/39)

| Question | Self-assessment | Risk reduction through design | Residual risk |
|---|---|---|---|
| Does NLG infringe the four active US patents (grain, raw → spectrum → film, flares, PSF table)? | The claims of grain and raw → spectrum → film are read now (docs/39 §5.2, §6.2). The others are not (docs/39 §2). Patents apply only in the country of grant. The search found only US patents and no parallels in EP or DE (not checked via Espacenet). Outside the USA the risk then largely does not exist. Within the USA it remains medium. The wording decides whether a claim applies, and I cannot read it reliably without experts. | Grain uses cell grain since 9.11.2026 (docs/39 §5.3, P4, untested on the device). There is no background image, so a feature of the grain claim is missing. Raw → spectrum → film: the core feature (conversion from the comparison with a reversal film capture) does not apply, rule for the future in docs/40 §3a. K6 with gather instead of splatting (P5). K7 after Hullin (abandoned application). No circumvention by rebuilding the Sungkyunkwan combination. No marketing "turns raw into the look of a reversal film in the camera". No grain overlay with a brightness mask. A country exclusion is not needed. The user decided on 9.11.2026 to switch to patent-free (the Play Console continues to allow the country selection). Own follow-up search in DEPATISnet and Espacenet (P6, P7). | Grain and raw → spectrum → film: low. Flares and PSF table (K6, K7) remain medium until the project builds and checks them. Second round (docs/39 §11, §12, Espacenet/DEPATISnet not retrievable). New items are an optics manufacturer family in DE/JP/KR/CN. Also new is a profile patent with an EP application (K6/K7, check before building, P11). Also new is a Boolean-model grain patent (read in the wording, proximity low, rule P10). The last two new items are a Japanese member of the film simulation family and a sharpening patent (high, if the lab sharpening comes into the app this way, rule P9). |

The user decided on 9.11.2026 to waive a country exclusion (see list in §13.8). The decision of 11.11.2026 replaces it: distribution is without the USA (§13.9).

### 13.5 Training data of the models

| Question | Self-assessment | Risk reduction through design | Residual risk |
|---|---|---|---|
| EfficientDet-Lite0, trained on COCO (images with mixed licenses, no longer applies, removed on 24.11.2026) | The model weights are under Apache-2.0. The COCO annotations are under CC BY 4.0, the images come from Flickr with mixed licenses. Weights that learned from images do not contain the images. The law has not conclusively resolved whether the training itself infringes rights. We distribute only the weights, not the data. The provider of the model bears the training. | Notice "trained on COCO 2017 (annotations CC BY 4.0)" in "Über NLG" (C3, done). The model serves only animal detection. It can be replaced or switched off without consequences for the image chain. | low |
| Depth Anything V2 Small (Apache-2.0), issue #320: teacher CC BY-NC, pseudo-labels on SA-1B and other research data | The license of the model is Apache-2.0. The rights to the training data are not conclusively resolved. Nobody has answered the question in the issue. According to the license principle (§1) this is no reason for exclusion. MiDaS (MIT, among others excerpts from 3D movies, KITTI NC) would also be permissible. | Documented (model card and license file in the release package, docs/37 §5). The model serves only depth estimation and can be replaced or switched off without consequences for the image chain. | low, documented |

### 13.6 Research tools

Offers change. Check conditions, dates and prices with the provider beforehand.

| Place | What is widely offered | Note |
|---|---|---|
| Patent information centers (PIZ) | Help with your own patent search, training on databases, searches on commission for a fee. There are many centers nationwide, mostly at universities and libraries. Directory and flyer: https://www.dpma.de/docs/dpma/veroeffentlichungen/flyer/piz-dt.pdf | Only for your own search. According to the DPMA, orientation is not legal advice. |
| DEPATISnet (DPMA) | Free patent database with beginner, advanced and expert search. https://www.dpma.de/recherche/depatisnet/ | For P6: search for families in EP and DE yourself. DPMAregister shows the legal status. |
| Espacenet (EPO) | Free patent database, also for families and legal status. | For P6 and P7. Not queried in this run. |

### 13.7 No legal advice (decision 11.11.2026)

NLG is a hobby project. There is no paid advice, not even for a cease-and-desist letter or with revenue. If a cease-and-desist letter or a letter from a rights holder (manufacturer, patent holder) arrives, the project removes or changes the affected function or content as a precaution.

### 13.8 Decisions for the user

1. Distribution initially without the USA? Recommendation was: yes (select countries in the Play Console). User 9.11.2026: instead of a country exclusion, switch to patent-free (grain switched, docs/39). Superseded. **User 11.11.2026: distribution without the USA (replaces the decision of 9.11.2026, §13.9).**
2. Switch the grain method to the analytic, cell-based method before the sale (P4)? Recommendation: yes, at least before any US distribution. User 9.11.2026: yes. Implemented on 9.11.2026 (cell grain `cells-v1`), untested on the device.
3. Prioritize C12 (own measurements) higher? Recommendation: yes, as the lasting best mitigation of the datasheet questions. User 9.11.2026: yes.
4. Carry out a self-search in DEPATISnet and Espacenet (P6, P7) before the sales start? Recommendation: yes.
5. dropped (decision of the user 11.11.2026: no legal advice).
6. Depth model: use only hardware depth and MiDaS small until someone clarifies issue #320? User 9.11.2026: principle MIT/Apache/ISC. Depth Anything V2 Small stays.
7. Register a business (for tax reasons)? This is not legal advice. Recommendation: clarify when there is an intent to sell.
8. dropped (decision of the user 11.11.2026: no legal advice). In the case of a cease-and-desist letter §13.7 applies.
9. Animal detection EfficientDet-Lite0 (removed on 24.11.2026, Apache-2.0, COCO images from Flickr with mixed licenses, annotations CC BY 4.0, §13.5). User 9.11.2026: permissible (Apache-2.0), stays.

### 13.9 Distribution countries (decision 11.11.2026)

- Reason: The weightiest open findings on bokeh apply only in the USA or are strongest there. They are docs/39 §16.2 preset switching, §17.3 shape kernels on the GPU, and §16.7 and §17.6 layer renderer. The user does not want to bear this risk.
- Implementation: In the Play Console under "Countries/regions", release only selected countries. The setting is not in the repository. It must be set by hand before the first publication and checked for every new track (internal test, open test, production).
- Recommendation: not "all except USA", but a positive list. Start with Germany, Austria, Switzerland or EU/EEA. Do not release in the USA. Do not release in Japan, South Korea and China, because the family of the finding on preset switching has members there (docs/39 §16.2). Do not release in Taiwan (family of another finding on the layer renderer, docs/39 §17.6).
- What the exclusion does not cover:
  - European counterparts of the US findings on the layer renderer: family research by the user on 11.11.2026 (docs/39 §17.6).
  - Two families have no EP/DE and exist only in countries outside the positive list (USA, Taiwan, South Korea).
  - One family has a granted EP (EP 3931795 B1, term according to Google Patents until 21.3.2039) and a CN patent. The country exclusion is not enough for it.
  - Measure: hard assignment of pixels to the layers, implemented since 11.11.2026.
  - Legal status according to the European Patent Register (11.11.2026, docs/39 §17.6): probably in force in DE and CH among others, lapsed in AT among others. The country exclusion therefore does not help in DE and CH. The hard assignment is the measure.
  - You can look up the DE status (annual fee) in DPMAregister.
  - The question of the datasheet numbers in the film packs does not depend on the country (§14, docs/40).
  - The trademark search of the names is open (docs/06 §4).
  - A short search gives no certainty.
- No technical block in the app (no location or country check). The restriction applies only to distribution via the store.

## 14. Inventory 11.11.2026

Review of copyright, licenses and brands in three reading passes. Self-assessment, not legal advice. Patents: docs/39 (addendum §17.10).

**Done on 11.11.2026:**
- Two license entries in "Über NLG" (§4.1): JPEG parts of the engine after libjpeg and C++ runtime of the NDK.
- Display names "Penta" and "Sonor" replaced by "Quinta" and "Lenis" (ids stay, docs/06 §3).
- Brand check test (C2) green again.
- Color temperature calculation of the raw stage (`xy_to_cct`) rewritten in engine and lab. The correlated color temperature is the point on the Planck curve that is closest in the CIE 1960 uv plane (definition of the CIE). The curve comes from the rational approximation after Krystek (1985, valid roughly 1000 to 15000 K). The search is coarse in steps of 5 mired, then with the golden section. No procedure from the source code of a third-party SDK for the DNG format, no table. Deliberately not the method after Ohno (2013), because it would need a Planck table from CIE standard data, which are under CC BY-SA. Deviation against Ohno (only as a comparison in the lab test) at most 0.22 mired, visible from about 5 mired.

**Open:**

| Item | State | Decision needed |
|---|---|---|
| Film curves from manufacturer datasheets in the shipped packs | **done 12.11.2026:** all films and outputs from our own model, `dataStatus: estimate`, datasheet curves removed from the repo (docs/02, docs/40) | none |
| Status A calibration `lab/data/densitometry` | **done 12.11.2026:** approximation and `calibrate_status_a.py` removed. They served only the former datasheet tool. A new calibration is not needed | none |
| Third-party parts in the native parts of LiteRT | The archives contain only one LICENSE file, no individual notices. Nothing added | User: leave as is or ask the provider |
| Names: on 23.11.2026 all films switched to purely descriptive names (Warm, Orange, Satt, Kino Tag, Hell, Blass, Grün, Blaugrün, Blau, Neon, Kino Nacht, S/W kühl, S/W neutral, S/W warm). Occasion: US publication. The research used only a web search and no register query (docs/06 §3). This is clearly safer in trademark law than fantasy names, but it is no guarantee. The photo metadata use the fixed English pack name. The output "Kinema Print" is called "Cinema Print" since 23.11.2026 (display "Cinema print" / "Kinokopie", pack re-signed). Since 24.11.2026 the ids are also descriptive. Fantasy-name ids no longer apply, and the app converts old ids on reading (docs/06 §2). Still unchecked are the app name NLG (the user checks it in the USPTO trademark search, classes 1, 9, 42) and several bokeh names: Gemini, Satin, Chroma, Luna, Tessella, Nimbus (Ocellus and Helix renamed on 12.11.2026, §15). Also unchecked are Iris and app name (web search 12.11.2026: low risk, §15), instant picture frames (switched to own proportions on 23.11.2026, residual risk remains) and the XMP namespace with a domain whose ownership is not documented | Register check unverified. Iris and app name only web search | Trademark search (docs/06 §3 and §4), then rename or clear. Clarify ownership of the domain or change the namespace. Check frame dimensions |
| Demosaicing | Method that was or is patented (term not looked up). docs/39 does not cover it | User: look up the term or choose a different method |
| Git history | not rewritten (decision of the user), contains older states | none, as long as the repository is not passed on or published |
| Third-party agent skills (`.agents/skills`) | no longer checked in since 26.11.2026 (in `.gitignore`), local only. `skills-lock.json` names the sources | none |

## 15. Trademark search 12.11.2026

Web search for brands and products. The risk is our own assessment. In detail: docs/06 §3.

| Name | Risk | Consequence |
|---|---|---|
| Amber (film) | high (a real film line of this name is on the market) | renamed to Karneol (since 23.11.2026 Orange) |
| Ocellus (bokeh lens) | medium–high (registered trademark in class 9) | renamed to Pupilla |
| Helix (bokeh lens) | medium (cinema lens series of this name) | renamed to Cochlea |
| Vesper, Orbis, Rhombus, Iris, Kinema, NLG | low | stay |

- The ids stayed at the time (`amber200`, `amber400`, `ocellus`, `helix`. `amber…` is `orange…` since 24.11.2026). Stored recipes and photos continue to apply (docs/06 §3).
- Register queries at EUIPO, DPMA and TMview could not be done automatically. The user checks the names themselves in TMview (classes 9, 42, 1).
- Pupilla and Cochlea are working titles and still unchecked in the registers.

## 16. Exception Play Billing (21.11.2026, removed 02.12.2026)

- History: On 21.11.2026 the user allowed an exception from the license principle for the Google Play Billing Library (`com.android.billingclient:billing` 9.1.0), because it was needed for the one-time purchase `nlg_unlock` (module `core/billing`). The library was proprietary (Android Software Development Kit License).
- Removed on 02.12.2026: The in-app purchase and the trial were removed completely. This includes module `core/billing`, the Play Billing Library, the bundled Google Play services, `datatransport` and `firebase-encoders`, the permissions `com.android.vending.BILLING` and `ACCESS_NETWORK_STATE` and the license text `app/src/main/assets/licenses/android-sdk.txt` (with its entry in "Über NLG").
- Result: The exception is no longer needed. The app has no proprietary library any more. The app is free. The release build requests no INTERNET permission.
