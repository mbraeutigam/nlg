# 40 – Own Measurements Instead of Datasheet Curves (C12)

As of 9.11.2026, extended on 12.11.2026 (interim step from §5 implemented) and on 14.11.2026 (film inventory: 13 families in four stages each, 56 presets). Measure C12 from docs/36 §9. The user brought C12 forward on 9.11.2026 (docs/36 §13.8, decision 3).

**Note:** This is a working plan, not legal advice. Prices, device types and efforts are estimates. Check them before buying.

## 1. Goal and legal basis

Until 11.11.2026, the film data of the app came from digitized datasheets (DS-01 … DS-21, docs/36 §6). Since 12.11.2026 it comes from our own parametric model (`lab/tools/build_film.py`, docs/02 "Own film model"). The repo no longer contains the datasheet curves. The values are our own approximations, tuned by eye, not measured. Own measurements remain the goal, to check and replace the approximations.

Own measurements answer the question best:
- The numbers then belong to us. The origin is `eigene Messung` (own measurement).
- No dependency on third-party documents remains.
- The measurement series are the evidence in case of a cease-and-desist letter (docs/36 §13.7).
- They also strengthen quality: the reference campaign from docs/02 §4 delivers the same data.

Goal: for every film in the catalog, every quantity that goes into the packs comes from an own measurement. Until then, every quantity honestly states its source in `PROVENANCE.yaml`.

Not a goal: measuring to a standard in a laboratory. The measurements are as accurate as a single developer can document. The uncertainty is stated per dataset.

## 2. What comes from datasheets today

Until 11.11.2026, all presets in `lab/presets/film` carried `dataStatus: datasheet`. Since 12.11.2026 they carry `dataStatus: estimate` (own model). The column "Current source" below names the state before 12.11.2026. Today the source is in each case the own model, `herkunft.art: eigene Näherung` (own approximation). The measurement methods still apply as the plan to replace the approximation per quantity. The model delivered the following per film (folder `lab/data/film/<film>/`):

| Quantity | Current source | Own measurement method | Equipment | Effort | Priority |
|---|---|---|---|---|---|
| Characteristic curves per channel (density over log H), `characteristic_*.csv` | Datasheet, status M or A, digitized as vectors | Step-wedge exposure with a calibrated light source, development, densitometry by scan (§3.1, §3.2) | Light source, transmission wedge, light table, scanner or camera, gray and color reference | medium, 1 to 2 rolls per film | high |
| Spectral sensitivity per layer, `sensitivity_*.csv` | Datasheet | Exposure through narrow-band filters or a spectrograph wedge (§3.3) | Interference filter set or grating, broadband lamp, spectrometer as a check | high | high |
| Dye densities, `dye_density_*.csv` | Datasheet, basic dye shapes from DS-11 | Transmission spectra of developed steps, separated by layer (§3.4) | inexpensive USB spectrometer, stable white light source | medium | high |
| Base and fog density (Dmin), `base_density.csv` | Datasheet | Spectrum of an unexposed, developed strip | as for dye densities | low | medium |
| MTF, `mtf_*.csv` | Datasheet | Slanted edge exposed onto the film, microscope or scanner evaluation (§3.5) | Edge target, contact copy or reduction, microscope or film scanner | medium | medium |
| Graininess (RMS at D = 1.0, 48 µm measuring aperture) | Datasheet (e.g. DS-17: 9). For color negatives from manufacturer A only a grain index | Flat-field scans of uniformly exposed steps (§3.6) | Microscope or scanner, evaluation script | medium | medium |
| Noise power spectrum of the grain | Literature, "preliminary" (docs/11 §4) | the same flat-field scan | as above | low, once the scans exist | low |
| Halation (radius, color) | own estimate by antihalation type | Point light source on the film (§3.7) | LED point light with pinhole, microscope or scanner | medium | medium |
| Interlayer effects | own estimate | Single-color exposed steps, crosstalk in the other layers (§3.4) | as for dye densities | medium | medium |
| Reciprocity (long exposure) | Datasheet table, where available | Exposure series with the same product of time and light | Timer, light source | low | low |
| Development (push/pull) | Push table per film, `lab/data/film/<id>/push.csv` (own model. Formerly `lab/data/develop` from datasheets) | Characteristic curves with changed development time | Self-development for B&W | low | low |
| Status A/M (Gaussian approximation) | own approximation, ISO 5-3 not copied (free) | not applicable: measuring the dye densities replaces the question of status | – | – | – |
| Print film and paper (DS-13, DS-21) | Datasheet | same methods with printing light, paper in the darkroom | as above, plus darkroom | high | low |

Already free today: derived lab data, push/pull tables, status approximation, scanner placeholders (docs/36 §6). They need no measurement for legal reasons.

## 3. Measurement methods

All methods are meant for a single developer with a small budget. What a laboratory needs is in §3.8.

### 3.1 Exposure: sensitometer substitute

A sensitometer exposes a film in steps with an exactly known amount of light. The substitute:
- **Light source:** broadband, stable light source (incandescent lamp with regulated power supply or white LED with constant current). The color temperature is measured with the spectrometer and noted.
- **Time:** electronic shutter or timed switching (microcontroller). Time 1/100 s to 1 s, not by hand.
- **Wedge:** calibrated transmission wedge (gray wedge, 21 steps with 0.15 D spacing or finer). The wedge itself is measured on the light table. Do not trust the printed values.
- **Absolute amount of light:** A calibrated photodiode sensor or the phone's exposure meter against a known reference yields log H. The absolute accuracy is low. The step spacings are accurate. For the simulation, the shape counts. The anchor comes from the exposure index (ISO standard).
- **Contact exposure:** film under the wedge, glass plate, light source at a fixed distance.
- **Result:** exposed film with steps, several times for the reciprocity.

### 3.2 Densitometry by scan or camera repro

A densitometer is expensive. Substitute:
- **Setup:** light table with uniform white light (checked with the spectrometer), camera with raw capture or flatbed scanner with transmitted-light unit. Fixed exposure, fixed white balance, no automatic function.
- **Calibration:** A transmission wedge with known density (self-measured with the spectrometer, §3.4) is in every image. From it comes the mapping from pixel value to density per channel.
- **Status:** Camera and scanner channels are not status A or M. This is not a defect, because the simulation works spectrally. The spectrometer determines the channel sensitivities of the camera. The density per wavelength comes from §3.4.
- **Image field:** one mean per step over an area far larger than the grain.

### 3.3 Spectral sensitivity

The goal is the sensitivity of each of the three layers (or of the single B&W layer) over the wavelength.
- **Narrow-band filters:** A set of interference filters, about 10 nm bandwidth, from 380 to 700 nm in 20 nm steps, in front of a broadband light source. One exposed strip per filter with several steps. The spectrometer or a calibrated photodiode sensor determines the amount of light per band.
- **Alternative grating spectrograph:** A diffraction grating or prism creates a spectrum on the film. Laser points or line lamps calibrate position against wavelength. Expose one strip, several times. This is cheaper but less accurate, and stray light interferes.
- **Evaluation:** For each wavelength, the amount of light that produces a defined density above fog (standard criterion of sensitivity). The inverse is the relative sensitivity. For color film, the three dye layers are read out separately via the spectra from §3.4.
- **Limit:** The result depends on layer and process. With color film, the layers overlap strongly.

### 3.4 Dye densities and interlayer effects

- **Device:** inexpensive USB spectrometer (transmission measurement, 380 to 750 nm) and a stable white light source. Optionally a probe head with light guide and aperture.
- **Measurement:** Spectrum of the light source without a sample, then with a sample. Density = −log₁₀(T). Dark current is subtracted.
- **Samples:** Steps of a color wedge that expose only one layer (through color filters, §3.3) give the dye density per layer. The fog (Dmin) comes from an unexposed strip.
- **Interlayer:** The density in the other layers when only one is exposed is the crosstalk. The coupler matrix follows from it.
- **Normalization:** The dye shapes are normalized to density 1.0 at the maximum and scaled against the measured total density.

### 3.5 MTF

- **Target:** Slanted edge (ISO 12233 method) as a high-contrast target, reduced onto the film with a lens whose own MTF is measured separately. Or by contact exposure of a sharp edge directly onto the film (edge imaging at the layer, without a lens).
- **Evaluation:** Edge response, derivative, Fourier transform. Microscope or scanner with higher resolution than the expected MTF roll-off.
- **Note:** The contact edge measures the layer (scatter, diffusion). The lens measurement measures the whole. For the simulation, the layer counts.

### 3.6 Graininess

- **Sample:** Uniformly exposed steps at D = 0.5, 1.0, 1.5, 2.0 (via the wedge, without structure).
- **Capture:** Microscope with camera or flatbed/film scanner at the highest resolution. Flat-field correction for the light source.
- **Evaluation:**
  - RMS of the density in an aperture of 48 µm diameter, evaluated in the script (circle on the capture, density per pixel, standard deviation over many positions). This is the measure of the datasheets.
  - Noise power spectrum of the capture for grain size and clumps.
  - Selwyn's law (σ·√A = constant) as a check. Results with two aperture sizes must fit it.
- **Color film:** The graininess applies per dye layer. The capture is filtered by channel and crosstalk is calculated out.
- **Note:** For the capture, the sharpness of the microscope optics counts. Small focus errors lower the measured graininess.

### 3.7 Halation

- **Setup:** A bright point light source (LED with pinhole, 50 to 100 µm) is imaged onto the film, heavily overexposed.
- **Evaluation:** The halo around the point, developed, converted to density. Radius, profile and color (with color negative the halo is red-orange). Profile against the distance from the point.
- **Note:** Halation depends on the antihalation layer of the film. The same film shows a different halo depending on the layer. The value applies to the measured film.

### 3.8 Development: self or lab

| Process | Doable by oneself? | Note |
|---|---|---|
| Black and white | yes | Tank, developer, fixer. Note times and temperature exactly and keep them constant. This is the best entry measurement. |
| Color negative (color negative process) | yes, with effort | Chemistry kits for home exist. Temperature ±0.3 °C, process control with a control strip developed alongside. Without control, the scatter is large. |
| Reversal film (reversal process) | difficult | More baths, higher temperature requirements. Better a lab that runs a control strip alongside. |
| Motion picture film (motion picture negative process) | no | Lab only. The Remjet backing needs its own technology. Motion picture film stays last (§4). |
| Color paper and print film | only with a darkroom | Last. |

A lab is necessary when process control is missing. Every batch needs a control strip that the lab or we ourselves measure. The roll is exposed with a wedge and developed in the same bath as the customer's. This is the minimum requirement from docs/02 §4.

### 3.9 Scatter and uncertainty

- At least two rolls from two batches per film (docs/02 §4).
- Every measurement is repeated twice. The deviation is stored as the uncertainty.
- The goal of the quality gates (docs/02 §8) is: "as close to the film as two real rolls are to each other". The scatter of the measurement is the upper limit for the accuracy.

## 3a. Patent boundary

An active patent (US 9,609,235, according to research valid until about 2033, US and JP only, docs/39) claims the chain raw, logarithm, density parameters, output image. The method calculates the conversion information from the hue of a digital capture of a subject and the hue of a reversal film of the same subject.

**Rule:** The measurement plan contains no method that obtains the conversion by comparing or fitting captures of the same subject (e.g. a color chart) on reversal film against a digital capture.

- Allowed are individual sensitometric quantities from which the model calculates physically: characteristic curve by step wedge, spectral sensitivity by filter or spectrograph, dye densities by spectrometer, graininess, MTF, halation.
- Color chart captures on film (reference campaign, docs/02 §4) serve only for checking against the quality gates (docs/02 §8), never for calculating or fitting the conversion.
- With reversal film, it is best not to use them as a calibration source at all. A "fine fit" of the model values to such captures is also omitted (docs/02 §4, point 4, does not apply this way to reversal film).
- Every measurement series states in its header that it uses no subject capture as a calibration source.

## 4. Order in waves

First, whatever replaces the largest datasheet share with little equipment. The plan measures per family only at the reference speed (docs/02 "State in the lab"). `speed_variant()` derives the other stages. The ids in the table are the state of 9.11.2026. Their present-day equivalents are in parentheses.

| Wave | Measurement | Films | Result | Replaced afterwards (pack data) |
|---|---|---|---|---|
| 0 | Build the measuring station: light source, wedge, light table, spectrometer, calibration. Test with a black-and-white film. | bwneutral400 | Measuring station with documented uncertainty | nothing |
| 1 | Characteristic curves and Dmin for black and white, self-development | bwneutral400, bwcool100, bwwarm100, bwwarm400 | `d_curves`, `base` of the four B&W films from own measurement. Four of 18 films (state of 9.11.2026). | B&W characteristic curves |
| 2 | Spectral sensitivity for black and white (interference filters), graininess by flat field | the same | `sensitivity` and grain of the B&W films. B&W is thereby fully our own, except MTF. | B&W sensitivity, B&W grain |
| 3 | MTF slanted edge and halation for black and white | the same | `mtf`, halation of the B&W films | B&W complete |
| 4 | Color negative: characteristic curves per channel, dye densities, Dmin (self-development or lab with control strip) | warm400 (first), then warm200 (formerly warm200), warm800, orange400 (formerly orange400), green400 | `d_curves`, `dyes`, `base` for the main films | Color negative core package |
| 5 | Color negative: sensitivity, interlayer, grain, halation, MTF | as wave 4 | `layer_response`, `grain`, halation | Color negative complete |
| 6 | Remaining color negatives | saturated100, orange200 (formerly orange200), pale400, green200 | as waves 4 and 5 | all photographic color negatives |
| 7 | Reversal film, lab or reversal kit with control strip | bright100, teal100 (formerly teal100), blue100 | Characteristic curves, dyes, sensitivity. The status A question of blue100 no longer applies (docs/02 §5). | Reversal films |
| 8 | Motion picture film, lab only | cinemanight400 (formerly cinemanight400), cinemanight400-halo, cinemaday200 (formerly cinemaday200) | Motion picture package | Motion picture films |
| 9 | Print film and paper | Output presets (DS-13, DS-21) | Output presets | Output |

The largest datasheet share is color negative (9 films of 18, state of 9.11.2026, today 5 of 13 families). Waves 4 to 6 therefore have the highest impact but need the most equipment and process control. The B&W waves 1 to 3 are the cheap entry. They set up the measuring station and replace four films completely.

After each wave:
- The `PROVENANCE.yaml` of the film becomes `herkunft.art: eigene Messung` (own measurement), and the measurement series are stored under `lab/data/measurements/<film>/` (raw data, scripts, conditions, uncertainty).
- The datasheet CSVs were intended as a comparison in the lab. They have been removed from the repo since 12.11.2026 (history remains, docs/36 §12, note on Git history). The own model serves as the comparison.
- `film.json` in the pack changes from `dataStatus: "estimate"` (until 11.11.2026 `"datasheet"`) to `"measured"`. The packs are regenerated and signed.
- The quality gates (docs/02 §8) run again.
- Mixed cases are allowed and must be labeled honestly: e.g. characteristic curve measured, grain still from the datasheet. `dataStatus` is then kept per quantity, not per film (follow-up work).

## 5. Interim step without measuring devices: generic curves per film type

**Implemented on 12.11.2026, but differently from what is described below:** The interim step is the own parametric model (`lab/tools/build_film.py`). It does not average datasheets. It generates the curves from our own shapes and parameters (skewed Gaussian curves, softplus characteristic curves, Gaussian dyes) and tunes the character by eye. The presets carry `dataStatus: estimate`. The push tables are per film under `data/film/<id>/push.csv`. The film keeps its individuality. The criticism of averaging below does not apply to the model. The rest of this section describes the averaging originally considered.

Idea: Instead of the curve of an individual film, the film takes a **generic curve per film type** (e.g. "color negative ISO 400, daylight"). It arises as a mean over several datasheets plus our own smoothing.

**What this brings:**
- The numbers no longer belong to a single datasheet. Each source contributes only a part.
- The direct reference "this curve = this product" disappears. This weakens the accusation of exploiting the reputation of a film (docs/06).
- It costs no equipment. It is doable in a few days.

**What it does not bring:**
- Legally, it remains a **derivation from third-party datasheets**. Averaging does not change where the numbers come from. If taking over a single datasheet were already impermissible, averaging presumably does not make it permissible. I estimate that this reduces the legal question **only slightly**.
- It has more effect against the question of **database rights**: a smaller part comes from each datasheet, the manufacturer reference disappears. This too is an assessment without legal advice.
- The film loses its individuality. A generic color negative film does not look like a specific one. This contradicts the product promise ("film character").
- It changes the statement of the presets. Names like warm400 stand for a character that the averaging smooths out.

**Assessment:** It is usable as an emergency solution for the case that sales start before the measurements and a manufacturer gets in touch. As a replacement for measurements it is unsuitable. Recommendation: do not build it as long as waves 1 to 5 are within reach. It is more effective to start the waves earlier.

Two interim steps are sensible and cost little:
- The values that are already own estimates (halation, interlayer, grain structure) stay as they are and are replaced by measurement first (waves 3 and 5).
- The basic dye shapes from DS-11, which also serve other films, are superseded by measured dye shapes from wave 4. As a source for several films, they are today the largest single dependency.

## 6. Open decisions for the user

1. **Budget:** What amount is available for measuring devices? Minimum equipment (wave 0): light source with constant current, transmission wedge, inexpensive USB spectrometer, light table, camera or scanner. In addition, for wave 2 a set of interference filters, for waves 3 and 5 a microscope or film scanner. Obtain prices before deciding.
2. **Films first:** Recommendation: black and white first (waves 1 to 3), then warm400 as a touchstone for color negative. Or the other way round, if the color negatives are legally more urgent.
3. **Lab:** Self-development for color negative and reversal film (inexpensive, more scatter) or a lab with a control strip (cost per roll, better process control)? Motion picture film works only in a lab.
4. **Film material:** Fresh rolls from two batches per film. Clarify procurement, storage and costs, especially for motion picture and discontinued films. Discontinued films (reconstructions) often cannot be measured anew.
5. **Time:** How many hours per week are available? Waves 0 to 3 need roughly weeks, waves 4 to 6 months (estimate).
6. **Mixed operation:** May films be shipped with partly measured, partly datasheet quantities as long as the origin is stated cleanly per quantity (§4)?
7. **Interim step §5:** Prepare as an emergency solution or discard?
8. **Publication of the measurement data:** Show raw data in the repo and in the authenticity report (docs/02 §8)? This strengthens the origin but passes the data on.
