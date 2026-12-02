# 05 – Roadmap, Team & Risks

The time estimates are for a core team of 5–6 people.

## 1. Phases

### Phase 0: Foundation & Research (6–8 weeks)

- **Start the reference campaign immediately.** It has the longest lead time. Buy, shoot, develop, measure and scan films.
- **NLG Lab:** Python reference model (float64) of the spectral film model, datasheet digitization for the launch set, choice of spectral upsampling, DNG input.
- **Android spike** on 3 target devices: Camera2 raw burst, throughput, metadata quality, color aberrations of the camera modules, Vulkan compute skeleton, first render times.
- **Parameter schema draft** for all film and optics plugins (units, ranges, groups, basic/expert).
- **Trademark search** for our own names (06).

**Exit criterion:** The reference model renders Warm 400 from a smartphone DNG, and a first ΔE measurement against a real scan of the model exists.

### Phase 1: Engine & MVP (14–18 weeks)

- C++/Vulkan engine: domain graph, compiler, tiling, cache, quality levels, pack format, signatures.
- **Preset system:** parameter schemas, preset resolution (inheritance, group takeover, changes), automatically generated controls, "Original/adjusted" status, own presets.
- Raw pipeline with single frame and short burst, **remove lateral chromatic aberration** (calibration + image analysis), color management, output.
- Film plugins complete: spectral exposure, halation, irradiation, gradation, DIR couplers, dyes, grain v1, print, Neutral-Scan, slide.
- **8 launch films** as presets (02, §5, wave 1) through all quality gates.
- Automated parity engine ↔ reference model.
- App: viewfinder with live preview v1 (YUV path, film LUTs, grain, halation approximation, virtual exposure, see 07), gallery, development space with all values, export.
- Settings phase 1 (09, §8): JPEG 4:4:4 with ICC, compression levels, resolution, aspect ratio, location, grid, horizon, quick access, sRGB/Display P3.

**Exit criterion:** internal beta, all launch presets pass the gates from 02, §8.

### Phase 2: Optics & Quality (12–16 weeks)

- Full multi-frame merge (HDR+ principle), raw live preview for tier A devices, highlight reconstruction.
- Depth: monocular network, multi-camera, fusion, matting, confidence.
- Bokeh renderer: layers, inpainting instead of eigen-PSF (docs/03 §4.0). Lens lab with ray tracer. Status 9.11.2026: layers and inpainting in the darkroom (pro, docs/03 §4.4).
- **Color-aberration block complete:** remove residual color fringes, add color aberrations spectrally, spectral path into the exposure.
- Lenses wave 1: Norma 50, Aura 135, Flou.
- Films wave 2, lab scan profiles (lab partner), group mixing between presets.
- Live preview v2: raw live, live bokeh with depth, color aberrations, film zebra and film histogram, adaptive quality, device-specific linearization LUT (07).
- Settings phase 2 (09, §8): JPEG XL, WebP, Ultra HDR for slides, depth data, color temperature as lens filter.

**Exit criterion:** public beta, blind test for film and lens passed.

### Phase 3: Expansion (ongoing)

- Lenses wave 2: Satin 100, Perle 100, Patina 35, flares.
- Long-exposure simulation by stacking, full reciprocity.
- B/W developers, Rubra 64 (reconstruction) and instant photo. We pull papers, toning, expired film and cross processing forward as creative blocks K1/K2 (13, §9).
- Sharing own presets as a JSON file or QR code, only in the paid version. The payment is one-time, via in-app purchase through Google Play Billing, instead of a subscription (10.11.2026). No third-party SDK for now. Pack store only if it stays planned (NLG Lab as authoring tool + review process).
- Desktop program or plugin for image editors based on the same engine.
- HDR viewfinder for slide mode.

## 2. Team (Core)

| Role | Focus |
|---|---|
| Color/imaging scientist (**key role**) | film model, calibration, validation. Responsible for authenticity |
| GPU/engine development (1–2) | C++/Vulkan, graph compiler, preset system, performance |
| Android camera development | Camera2, burst, device matrix, app |
| ML / computer vision | depth, matting, merge, inpainting, color-fringe detection |
| Product design (part-time) | operating concept, shelves, development space, own design language |
| External | analog photographers as advisors, photo lab partner (color negative, slide, B/W, both minilab scanner types) |

## 3. Risks

| Risk | Impact | Countermeasure |
|---|---|---|
| Device fragmentation (raw support, metadata quality) | color and quality vary per device | device database, calibration of the top devices (color and color aberrations), tier model (04, §2) |
| The smartphone's dynamic range is not enough for the latitude of negative film | highlights break, the look tips over | multi-frame HDR, highlight-protecting exposure, reconstruction |
| Depth errors at edges | fake look. This is the main criticism of all portrait modes | fusion of several sources, matting, confidence-controlled blur, layers + inpainting, correction brush |
| Color-fringe removal hits real violet or green edges | desaturated details | confidence protection, test set with real color edges (03, §9). The user can switch the correction off |
| Free values dilute the authenticity claim | "Warm 400" looks arbitrary among users | "Original/adjusted" status. The report applies only to the original. Plausibility warnings (02, §7) |
| Too many controls overwhelm | entry barrier | basic/expert mode, meaningful groups, reset per value |
| Performance & thermals | long waits, throttling | tiling, quality levels, rendering in the background, thermal API |
| Reference data for discontinued films | lower accuracy | remaining stock, archive scans, labeling as "reconstruction" |
| Subjectivity of "authentic" | discussions in the community | two reference definitions (datasheet / lab), open measured values in the authenticity report |
| Trademark rights | cease-and-desist, store rejection | own names (decided), trademark search for our own names, no resemblance to packaging design. Original names internal only (06) |
| Play policies for downloadable plugins | store rejection | packs = presets, data and sandboxed shaders, signed. Policy review before launch |
| Spectral estimation from RGB | metamerism deviations | targeted validation of critical cases, device calibration, open communication |
| Dependence on the lab partner | delay of the campaign | two labs, early contracts, develop some ourselves |

## 4. Measuring Success

- Quality gates per film and lens (02, §8 and 03, §9), visible in the authenticity report
- Blind test hit rate ≤ 60 %
- Render times within the budgets (04, §8) on the reference devices
- Crash-free sessions ≥ 99.5 %
- No `DEVICE_LOST` without a clean fallback

## 5. First Steps (Next 2 Weeks)

1. **Define target devices** (one current Pixel, Samsung Galaxy S and Xiaomi/OnePlus device each) and read their raw capabilities with a small test app.
2. **Collect datasheets** of the models of the launch set (including archived versions for discontinued films) and define the digitization format.
3. **Obtain films, test charts** (ColorChecker Classic + Digital SG, step wedge, slanted edge, dot grid for color aberrations) and an analog reference camera. **Find a lab partner**.
4. **Set up the Python reference model** for Warm 400: DNG → spectral exposure → curves → dyes → Neutral-Scan. Use the plugin boundaries and parameter names from the schema right away.
5. **Commission the trademark search** for our own names (06).
