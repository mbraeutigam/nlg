# 03 – Lens Simulation

## 1. Principles

- **Optics acts on light, not on a finished image.** All lens operators work in `scene.linear`, i.e. before the film and with HDR values. Only this way highlights become glowing bokeh balls, and only this way diffusion filters make only bright lights glow instead of fogging the whole image.
- **First remove the smartphone lens, then apply the virtual one.** Distortion, vignetting and color aberrations of the smartphone are corrected beforehand (04, §3 and here §6.2). The smartphone's huge depth of field is an advantage here: The input image is sharp almost everywhere and thus an ideal basis for synthetic blur.
- **Lenses are presets** over the optics plugins (01, §2). Their values are estimated for now. Later they are to come from ray tracing of lens designs (lens lab, §7, forward only), not from taste. Every value can be changed individually.
- **Order:** lens → film. Bokeh, glow, color fringes and flares then go through halation, film curve and grain, exactly as in the camera.

## 2. The Virtual Lens

| Parameter | Effect |
|---|---|
| Focal length, virtual format | angle of view, depth-of-field equivalence |
| Aperture (f-stop and T-stop) | blur size, aberrations, exposure |
| Focus distance | position of the plane of focus |
| Aperture blades (count, roundness, rotation) | shape of the bokeh discs when stopped down |
| Spherical aberration (sign, strength, aperture-dependent) | glow, bokeh profile (soft or with a bright rim) |
| Chromatic aberration (lateral and longitudinal) | color fringes at edges and in the bokeh (own block, §6) |
| Distortion, vignetting | geometry, edge darkening |
| Field-dependent MTF | sharpness falloff toward the edge |
| Coating / stray light | contrast, fog, flares |
| Glass transmission (spectral) | e.g. yellow cast of yellowed thorium lenses (spectral modifier, see 01, §4) |

**Circle of confusion** (thin lens):
```
c(z) = A · f / (z_f − f) · |z − z_f| / z          A = f / N  (pupil diameter)
     = A · f · z_f / (z_f − f) · |d − d_f|         d = 1/z  (disparity)
```
The blur is thus **linear in the disparity difference**. Monocular depth models deliver relative disparity up to scale and shift. The shift is fixed by the focus point (tap to focus). The scale comes from the focus distance in the metadata, from multi-camera disparity or from ToF.

**Fixed order in the OPTICS slot:**
1. Remove smartphone optics: residual color fringes (§6.2)
2. Scattering by front filters (flou, §5.3)
3. Defocus/bokeh, including longitudinal chromatic aberration outside the plane of focus (§4)
4. Glow from spherical aberration
5. Vignetting
6. Veil, flares
7. Distortion, lateral chromatic aberration and longitudinal chromatic aberration in the plane of focus, computed spectrally (§6.3) → directly into the film exposure

## 3. Depth

| Source | Availability | Strength | Weakness |
|---|---|---|---|
| Monocular network (e.g. Depth Anything V2 Small via LiteRT/GPU) | always | dense, plausible edges | relative only. Errors with glass and mirrors |
| Multi-camera disparity (logical multi-camera) | some of the devices | metric, true geometry | occlusions, calibration |
| ToF / `DEPTH16` | few devices | metric | low resolution |
| Focus metadata (`LENS_FOCUS_DISTANCE`) | mostly | scale anchor | only one point, accuracy depends on device |
| Segmentation/matting (person, hair) | always | fine edges | only certain classes |

**Fusion:**
1. The network disparity is fitted affinely to the metric sources with robust regression.
2. Guided upsampling (aligned to image edges) brings it to full resolution.
3. At the edges of people the matting alpha is added (hair!).
4. A **confidence map** attenuates the blur where the depth is uncertain. Better slightly too sharp than a halo.
5. In the development space there is a depth correction brush (phase 2+).

## 4. Bokeh Renderer

**Implementation status (9.11.2026):** The lab model `nlg.op.defocus` (`lab/nlglab/plugins/optics_bokeh.py`) with the preset Norma 50 implements §4.1. The values are estimated (`dataStatus: estimate`). Since 9.11.2026 part of it is in the app (darkroom, pro mode), see §4.4. Viewfinder and packs follow later. **Status 11.11.2026:** Sixteen further lenses (plan docs/42) are in lab, engine and app. The viewfinder shows them as an approximation. Details are in docs/42 §11. Since 11.11.2026 there are 31 further lenses from docs/43 (21 new lenses and ten fantasy bokehs). Final state: 49 lenses in five groups, identical in debug and release. Centra is a lab-only preset. Details are in docs/43 §11.

### 4.0 Patent Boundary (9.11.2026)

These rules apply to the bokeh renderer. The reasoning is in docs/39 §14.

1. **Layers instead of pixel-pair test:** Depth layers, one whole convolution per layer, composited back to front. No gather asking "does the pixel lie in the shape of the neighbor" (US 11,682,108).
2. **No splatting with kernel gradients:** No kernels reshaped depending on edges, no integration over gradient fields (US 11,501,413, US 11,869,172).
3. **No reference aperture:** The circle of confusion follows directly from aperture, focal length and focus. No tuning aperture, no conversion factor (US 11,120,528).
4. **No table from a ray-traced image:** The kernels come from the parametric pupil model, not from a precomputed lookup table (US 10,713,836).
5. **Shape from the preset:** No shape drawn by the user. No light source detection, no highlight boosting (US 8,824,821).
6. **No profiles of camera-lens combinations** and no replica of the 12-step chain (US 11,893,668).
7. **No model of the phone's capture lens** in the bokeh (US 12,008,708).
8. **Lab ray tracing only forward**, not sensor → aperture → front surface (US 12,155,936).

### 4.1 Final Rendering: Layered

Physically, every scene point scatters a PSF that depends on its depth (scatter). Blurred foreground edges are semi-transparent and let you see what lies behind them.

1. **Disparity layers:** 16–32 layers, evenly distributed in the space of the circle of confusion (not in depth). **Hard assignment since 11.11.2026:** A pixel belongs entirely to the layer closest to its position (share 1), and not at all to all others (0). There is no continuous transition function of the depth distance (finding from docs/39 §17.6). Previously it was a tent weight. Intermediate values arise only at the mask edge through downscaling (block mean) and upscaling (bilinear). The photo keeps 16 layers. The viewfinder has 9 (docs/35 §5.2).
2. **Per layer** the image is premultiplied with alpha. Areas behind foreground edges are completed for the background layers (inpainting), but only in an edge strip as wide as the circle of confusion.
3. **Convolution:** The kernels come from the parametric pupil model (no ray-tracing atlas). Until 9.11.2026 the plan was: decomposition into a few basis PSFs (eigen-PSFs, i.e. principal components of the PSF atlas). This is discarded (§4.0).
   Large kernels run via FFT or at a coarser pyramid level (a 40 px circle can be computed at ¼ resolution).
4. **Longitudinal chromatic aberration:** The defocus is computed in three spectral groups (short, medium, long). Each has its own focus offset Δz(λ) from the lens preset (§6). This produces the colored fringes in front of and behind the plane of focus.
   *Channels together (9.11.2026, lab and engine):* The longitudinal chromatic aberration shifts the circle of confusion per channel by a fixed amount only. The three color channels then share the layers, the downscale factor (by the largest radius), the distance computation and the completion strip. Only the convolution runs per channel with its own kernel (lab: `render_joint`, `layer_joint`, `extend_behind_joint`). At the same time the largest kernel size was lowered from 24 to 8 px (`MAX_KERNEL_PX`). Larger blur runs on the downscaled grid (block mean when downscaling, bilinear when upscaling).
5. **Compositing** back to front with the over operator.
6. **The plane of focus stays untouched:** Layers with c < 0.5 px are passed through. Their color fringes are handled by the CA block (§6.4).

### 4.2 Preview

- Layers in the preview too: a few depth layers at half resolution, one convolution per layer with the parametric kernel (aperture polygon). The layers are composited back to front. A gather shader with samples inside the local PSF outline is thus not permitted (§4.0, point 1).
- Depth from a small model, recomputed every n frames and temporally smoothed.
- Status 9.11.2026: There is no bokeh in the viewfinder yet. The darkroom preview (1600 px) already computes it, see §4.4.
- Status 10.11.2026: The sentence above is outdated. The viewfinder shows bokeh live as an approximation (docs/35 §5.2). Since 11.11.2026 this also holds for the lenses from docs/42 (kernels there at most 4 px, docs/42 §11). The same applies to the lenses from docs/43.

### 4.3 Highlights

- With multi-frame HDR (04, §3) true light values are available. Bokeh balls then glow correctly by themselves.
- Where something is clipped anyway, the brightness in the bokeh is not re-estimated. The heuristic for estimating clipped highlights is not provided in the bokeh: There is no light source step (§4.0, point 5).

### 4.4 Status in the App (9.11.2026, extended 10.11.2026 and 11.11.2026)

- **New lenses (11.11.2026):** 16 lenses from docs/42 were added to Klar, Seifenblase and Weich. That makes 19 in five groups, including Centra, which only exists as a lab preset. The app shows the selection as tiles with kernel image in darkroom and viewfinder. Kernels up to 16 px. Parameters and engine comparison: docs/42 §11. Since 11.11.2026, 31 more lenses from docs/43 were added (21 new lenses and ten fantasy bokehs). Final state: 49 in five groups, Centra lab only. Details: docs/43 §11. The statements below about "kernel at most 8 px" and the comparison describe the state of 9.11.2026.

- **Location:** only in the darkroom, only in pro mode (`BokehControls` in `DarkroomScreen.kt`). Choice Off / Klar / Seifenblase / Weich, aperture f/1.4 to f/11, focus point by tapping the image. Without a depth map a notice appears. Recipe field `bokeh` (`RecipeBokeh`, `BokehLens` in `core/media/.../Bokeh.kt`). Focal length fixed 50 mm, `nearM` = 1.5 m.
- **Characters** (values estimated, not from the measurement of a lens):
  - *Klar:* 9 blades, almost round, slightly soft background (undercorrected), little longitudinal chromatic aberration.
  - *Seifenblase:* bright rim in the background (overcorrected spherical aberration), little longitudinal chromatic aberration.
  - *Weich:* soft background, clear longitudinal chromatic aberration.
- **Passing on:** as `{"bokeh": {…}}` in the existing adjustment JSON to the engine, when developing as in the darkroom preview.
- **Engine:** `engine/src/develop/bokeh.{h,cpp}` is the CPU version, a mirror of the lab plugin. `bokeh_gpu.{h,cpp}` with the compute shaders `engine/shaders/bokeh_*.comp` (Vulkan) is the standard path. The CPU version takes over on a GPU error. Computation as in §4.0 and §4.1:
  - 16 depth layers (hard assignment since 11.11.2026), each convolved as a whole, composited back to front.
  - Circle of confusion directly from aperture, focal length and focus.
  - Kernel at most 8 px, larger blur on a downscaled grid.
  - Occluded background is completed in the edge strip.
  - The color channels run together (§4.1, point 4).
- **Comparison:** `engine/tests/test_bokeh.cpp` compares against the lab reference (`lab/tools/make_bokeh_ref.py`): CPU deviation 0.0000, GPU mean deviation 0.0003, maximum 0.002 (float16).
- **Measurements** (Pixel 11 Pro, screen on):

  | Case | Time |
  |---|---|
  | real 11 MP photo, raw development without bokeh | approx. 1.4 s |
  | same, first CPU version | approx. 52 s |
  | CPU after optimization and joint channels | 7–9 s bokeh share |
  | GPU | 4.0–4.4 s total (bokeh approx. 3 s) |
  | Darkroom preview (1600 px, synthetic image), CPU → GPU | 3.5 s → approx. 0.6 s |
  | 11 MP (synthetic), CPU → GPU | 7.4 s → approx. 1.4 s (of which approx. 0.45 s CPU pre- and post-processing) |

  The photo was NLG_20261109_162445_105. The times come from the Pixel 11 Pro only.

## 5. Lens Characters

Every character is a lens preset. The blocks below are plugins whose values the preset sets. Every value can be changed individually. Names follow our own naming system (06), models internal only.

### 5.1 Classic / Clean (Norma 50)

- **Disc shape:** perfectly round wide open, a polygon when stopped down (blade count, roundness).
- **Spherical aberration determines the intensity profile of the disc:**
  - *undercorrected:* soft background, foreground bokeh with a bright rim
  - *overcorrected:* the reverse. Background bokeh with a bright rim, i.e. "soap bubbles" (preset Perle 100)

  This follows from the ray geometry. Ray-traced profiles (§7) deliver it automatically with the right sign.
- **Color fringes in the bokeh** (longitudinal chromatic aberration): typically magenta/violet in front of the plane of focus and green behind it. Physics and parameters are in §6, computation is done in the bokeh renderer (§4.1).
- **Onion rings** (manufacturing traces of aspherical lenses): optional as a texture in the disc profile.

### 5.3 Dreamy (Aura 135, Satin 100, Flou)

"Dreamy" is composed of four physical building blocks. They are plugins (`glow`, apodization in `bokeh`, `veil`, `diffusion`) and are contained individually or combined in presets:

1. **Glow from undercorrected spherical aberration** (Aura 135, model: classic soft-focus lenses with adjustable aberration):
   ```
   PSF = (1 − η(N)) · PSF_sharp + η(N) · Halo(r; width w)          η drops when stopping down
   ```
   The sharp core stays, and a glowing veil forms around bright parts of the image. In `scene.linear` with HDR it is mainly highlights, skin and hair in backlight that glow.
2. **Apodization** (Satin 100): A filter element with a radial transmission gradient in the pupil, `T(ρ) = exp(−ρ² / 2σ²)`, gives the bokeh discs soft, Gaussian edges. This is the "creamiest" bokeh. It costs light (T-stop), which the virtual exposure takes into account correctly.
3. **Veil from weak coating:** `L' = L + g · L̄ + stray light kernel`. The shadows are lifted and the contrast drops, depending on the scene (backlight!).
4. **Diffusion filter in front of the lens** (Flou, models: fog and black fog filters, nylon stocking):
   ```
   PSF = (1 − s) · δ + s · K_long          K_long: sum of Gaussian kernels or power-law tail
   ```
   The dark variant **Flou Noir** has less veil share and keeps the contrast. Strengths ⅛, ¼, ½, 1.

**Preset "Dreamy Portrait":** Satin 100 + slight glow + some veil, at open aperture.

### 5.4 Further Lens Properties

- Vignetting: natural (cos⁴) and mechanical, aperture-dependent
- Distortion (barrel/pincushion), computed together with lateral chromatic aberration as one warp (§6.4)
- Sharpness falloff toward the edge (field-dependent MTF)
- Coating eras: uncoated (before approx. 1940), single-coated, multi-coated
- **Aperture flares (lens flares):** physically based after Hullin et al. (2011), only when a bright source is in or near the image (phase 3)

## 6. Chromatic Aberration (Block: Add & Remove)

The operator `nlg.op.chromatic` has two modes and is used in several places:

| Mode | Location | Purpose |
|---|---|---|
| `remove` | slot SENSOR (lateral chromatic aberration, before demosaicing) and start of slot OPTICS (residual color fringes) | remove color aberrations of the smartphone lens, for a clean base |
| `add` | end of slot OPTICS | generate color aberrations of a virtual lens. Lens presets set its values, but it can also be used alone |

### 6.1 Physics in Brief

The refractive index of glass depends on the wavelength (dispersion). Two errors follow:
- **Lateral chromatic aberration:** The magnification depends on λ. Color fringes arise that vanish toward the image center and grow toward the edge, visible at edges transverse to the radial direction. Stopping down does not help.
- **Longitudinal (axial) chromatic aberration:** The focus position depends on λ. Fringes also occur in the image center, typically magenta/violet in front of and green behind the plane of focus. Stopping down reduces them (blur diameter ≈ Δz / N).

**The color of the fringes depends on the degree of correction:**
- *uncorrected* (single lens): blue/yellow-red, monotonic over the spectrum
- *achromat* (two wavelengths brought together): the "secondary spectrum" with green and magenta fringes, typical of classic lenses
- *apochromat*: barely visible

**Purple fringing at the sensor** looks similar (microlenses, blooming at blown-out edges). It is handled along with the removal.

### 6.2 Removing (Smartphone Lens)

Camera2 corrects color aberrations only in processed outputs (`COLOR_CORRECTION_ABERRATION_MODE`). Raw data stays uncorrected, so the correction is our job.

1. **Lateral chromatic aberration before demosaicing** (slot SENSOR): The red and blue planes of the Bayer mosaic are resampled radially against green, with `r' = r · (1 + a₁r² + a₂r⁴)` per plane. This happens before demosaicing because shifted color planes would otherwise create demosaicing artifacts (color moiré, zipper). For the parameters there are three combinable sources:
   - **Calibration** per camera module and focus distance (device database, measured on a dot-grid chart). It is preferred.
   - **Image analysis:** Color edges are brought into alignment and the radial polynomials are estimated robustly, with the calibration as the starting value.
   - **DNG opcodes:** `WarpRectilinear` with coefficients per color plane, if an imported DNG brings them.
2. **Residual color fringes** (start of slot OPTICS, `scene.linear`): Longitudinal chromatic aberration and sensor purple fringing cannot be shifted away.
   - *Detection:* high-contrast edges, proximity to (reconstructed) highlights, hue in the violet or green range, correlated gradients of the color channels.
   - *Correction:* The color is reconstructed from the surroundings (edge-preserving chroma filter), the brightness stays unchanged.
   - *Protection:* Real violet or green objects are protected via a confidence.
3. **Limit:** Within the passband of a color filter (e.g. blue, approx. 400–500 nm) a small smear remains that cannot be separated with three channels.

**Target:** residual lateral chromatic aberration ≤ 0.3 px in the image corners (test chart).

### 6.3 Adding (Virtual Lens)

If the three RGB channels are simply shifted against each other, hard double contours arise. That is the typical fake effect. Real color fringes are a continuous gradient across the spectrum. Therefore the computation is spectral:

```
For each pixel x and each band k = 1 … N (400–700 nm):
  1. Lateral error:  source position x'_k = shifted radially by Δr(λ_k, r),   Δr(λ, r) = Q(λ) · (r / r_edge)^p
  2. L_k        = spectral value at x'_k   (sample XYZ there → spectral upsampling, 02 §2.1)
  3. Longitudinal error: additionally blur L_k with a small disc kernel, diameter |Δz(λ_k)| / N_v
  4. Exposure:  Hᵢ(x) += S'ᵢ(λ_k) · Δλ · L_k        (directly into the film layers, 02 §2.2)
```

Each film layer sums many slightly shifted bands. This produces a soft, continuous fringe whose color follows from the spectral sensitivity of the film, like real glass on real film.

| Parameter | Unit | Meaning |
|---|---|---|
| Lateral error Q_max | µm at the image edge (virtual format) | largest deviation over 450–650 nm. Width of the fringes at the edge |
| Field dependence p | – | how fast the fringes grow toward the edge |
| Longitudinal error Δz_max | µm | largest focus difference across the spectrum. Acts via the aperture |
| Correction type | uncorrected / achromat / apochromat | shape of the curves Q(λ) and Δz(λ), determines the color of the fringes. For ray-traced lenses the curves come directly from the lens lab (§7) |
| Decentering | mm, angle | asymmetric fringes, as with aged or decentered optics |
| Strength | factor 0–2 | scales all color aberrations together (basic control) |

Basic controls are strength and correction type, everything else is an expert value. Like every value, everything can be changed individually. The photo then counts as "adjusted" (01, §2).

Free use without a lens preset, e.g. in the recipe:
```json
{ "plugin": "nlg.op.chromatic@1.0.0", "slot": "optics",
  "values": { "mode": "add", "correction": "achromat",
              "lateral": { "maxUm": 8, "fieldExponent": 2 },
              "longitudinal": { "maxUm": 30 }, "decenter": { "mm": 0 } } }
```

### 6.4 Interplay with Other Blocks

- **Bokeh:** Outside the plane of focus the bokeh renderer computes the longitudinal error because it knows the defocus (§4.1). In the plane of focus, which the renderer passes through unchanged, the CA block takes over. The compiler distributes the responsibilities based on the active blocks so that nothing is computed twice. Without bokeh the CA block computes the longitudinal error everywhere as fringes in the plane of focus.
- **Distortion:** Lateral error and distortion are both radial mappings and run as one shared warp per band.
- **Film:** The fringes then go through halation, gradation and grain.
- **Without film** (e.g. future digital looks): The bands are converted back to XYZ exactly (`XYZ = Σ_k L_k · cmf(λ_k) · Δλ`).

### 6.5 Cost & Preview

- `scene.spectral` is as a rule **not stored**. The compiler merges color aberration and exposure into one pass with N samples per pixel. The memory demand stays at 3–4 channels.
- Final: N = 12 bands. Preview: N = 4–6, longitudinal error simplified.

## 7. Lens Lab (Offline, Desktop)

1. **Lens data:** Radii, thicknesses, glass types (n_d, v_d or Sellmeier), aperture position and mechanical mount diameters from patents and technical literature. Mount diameters are, if necessary, re-measured on real specimens.
2. **Spectral sequential ray tracing** (7–9 wavelengths) over image field × defocus × aperture yields PSFs and the color-aberration curves Q(λ, r) and Δz(λ). It runs forward only (object → lens → sensor), not backward from the sensor point via the aperture to a virtual front surface (docs/39 §14, point 8). No lookup table for the app arises from it. Instead parameters of the pupil model are fitted. For fast evaluation *Polynomial Optics* (Hullin et al. 2012) comes into question.
3. **Fit:** parametric model (§5), radial intensity profile, vignetting, distortion, color aberrations and MTF over the field.
4. **Validation** against photos of real specimens: dot-light grid or string lights in the background, test chart, same distances.
5. **Export** as a lens preset with data assets in a pack.

```yaml
# presets/norma50.yaml (excerpt). Shipped presets contain no original names (see 06).
preset: nlg.lens.norma50
version: 1.0.3
kind: lens
name: "Norma 50/1.4"
lens: { focalLengthMm: 50, apertureMax: 1.4, apertureMin: 16, coating: single }
spectral: { glassTransmission: asset:data/glass_transmission.csv }   # spectral modifier

chain:
  - plugin: nlg.op.bokeh@^1
    group: bokeh
    values:
      blades: 9
      bladeRoundness: 0.3
      sphericalAberration: { sign: under, profile: asset:data/sa_profile.csv }
      apodization: none

  - plugin: nlg.op.glow@^1
    group: glow
    values: { strength: 1.0, haloByAperture: asset:data/halo.csv }

  - plugin: nlg.op.vignette@^1
    group: geometry
    values: { strength: 1.0, curve: asset:data/vignetting.csv }

  - plugin: nlg.op.veil@^1
    group: contrast
    values: { glare: <g> }

  - plugin: nlg.op.chromatic@^1                # §6.3
    group: color-fringes
    values:
      mode: add
      strength: 1.0
      correction: achromat
      lateral: { maxUm: <Q>, fieldExponent: <p>, curve: asset:data/lateral_color.csv }
      longitudinal: { maxUm: <Δz>, curve: asset:data/axial_color.csv }
      decenter: { mm: 0.0, angleDeg: 0 }

  - plugin: nlg.op.distortion@^1
    group: geometry
    values: { model: brown, k: [<k1>, <k2>] }

  - plugin: nlg.op.field-mtf@^1
    group: sharpness
    values: { mtf: asset:data/mtf_field.csv }
```

The order in `chain` is only the list of values. The compiler orders the plugins according to the fixed order of the OPTICS slot (§2).

## 8. Starter Lens Catalog

| Preset | Model (internal only) | Key features | Wave |
|---|---|---|---|
| **Norma 50/1.4** | modern 35 mm prime | round discs, visible longitudinal chromatic aberration wide open | 1 |
| **Aura 135/2.8** | soft-focus lenses with adjustable aberration | adjustable glow | 1 |
| **Flou ⅛ – 1, Flou Noir** | fog and black fog filters | glow only around lights | 1 |
| **Satin 100/2.8** | apodization lenses | creamy discs, T-stop | 2 |
| **Perle 100/2.8** | L-02 (triplet 100/2.8, overcorrected spherical aberration) | soap-bubble bokeh | 2 |
| **Patina 35/2.8** | single-coated vintage wide-angle | veil, flares, edge falloff, clear color fringes | 2 |

## 9. Validation

- **Lenses:** Comparison with real specimens, same scene, same distances. Bokeh shapes across the field and glow are checked.
- **Removing color aberrations:** Residual lateral chromatic aberration ≤ 0.3 px in the corners on all top devices. No false desaturation on a test set with real violet and green edges (blossoms, foliage, textiles).
- **Adding color aberrations:** Fringe width and color at several field positions against shots of the real model and against the ray-tracing values.
- **Depth failure catalog:** Hair, glasses, glass, fences, branches, transparent fabrics. There is an automated test set with ground-truth depth for this (synthetic scenes and stereo datasets).
- Blind tests as with film (02, §8).

## 10. Literature

- M. Hullin et al. (2011): *Physically-Based Real-Time Lens Flare Rendering.* SIGGRAPH.
- M. Hullin et al. (2012): *Polynomial Optics: A Construction Kit for Efficient Ray-Tracing of Lens Systems.* EGSR.
- L. Yang et al. (2024): *Depth Anything V2.*
- J. Nagy, D. O’Leary (1998): *Restoring Images Degraded by Spatially Variant Blur* (basis of the basis-PSF decomposition).
- H. H. Nasse (2010): *Schärfentiefe und Bokeh* (relationship between spherical aberration and bokeh profile).
- *DNG specification* (opcode `WarpRectilinear` for distortion and lateral chromatic aberration per color plane).
