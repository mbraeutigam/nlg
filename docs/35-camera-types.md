# 35 – Camera Types

Plan of 8.11.2026, at the user's request: in addition to the film presets, there is a separate processing step "Kamera" (camera). It emulates the optics and body of real analog cameras, separate from the film.

**Basis:**
- docs/03 (lens simulation, lens lab, bokeh)
- docs/33 (lens blocks N1/N2, switching steps off, parity test)
- docs/34 (Simple and Pro, look card)
- docs/06 (names), docs/27 (strength), docs/32 (speed and battery), docs/07 (depth)

**Status:** Draft. All numbers for camera types are **starting values to be calibrated** against the ray tracing (§4) and against our own test captures. Open items are in §13.

## 1. Goal

1. **Separate film and camera.** Today lens values sit in the film preset. Afterwards, a film preset describes only the film and its development, and a camera only glass and body.
2. **Camera types instead of controls.** In simple mode, the user picks a camera (rangefinder, single-use, pinhole …). Bokeh, color fringing, lateral chromatic aberration, vignette and fog come from physical models, not from taste.
3. **Sources open and free.** The data comes from expired patents, public-domain literature and CC0 glass data (§12). No brand or product names in the product (docs/06).
4. **As before:** The lab calculates references, the engine follows with a parity test. Viewfinder and photo show the same. In the viewfinder it is an approximation.

## 2. Current state

- **Built (docs/33 N1/N2):** these effects:
  - lateral chromatic aberration (`lateral_ca`, also in the center)
  - color fringing (highlights or all edges, hue)
  - vignette (strength, shape)
  - color crossover, register offset, fading, yellowing, paper texture, dust/scratches
- **Where they sit:** up to 25 numbers in the `lens` part of the film settings (`Viewfinder.FilmSettings`, recipe key `lens`), i.e. in the film preset or own preset.
- **Where the shader calculates it:** `lens()` in the film shader (`engine/shaders/film_common.glsl`), on the scene light before the film. Viewfinder and photo use the same shader.
- **Strength (docs/27):** leaves the lens untouched today ("lens stays").
- **Light sources** (Leuchten) are a separate pass (`modules/scene_optics/prepass/scene_optics.cpp`, `optics_tex`).
- **Partly built (9.11.2026):** bokeh from the depth map in the darkroom (Pro mode, docs/03 §4.4).
- **Bokeh in the viewfinder built (10.11.2026):** an approximation with 5 fixed depth layers (2 per side plus focal plane). Since 11.11.2026 it has 9 layers, 4 per side, with hard assignment (finding from docs/39 §17.6). It has longitudinal chromatic aberration as in the photo. The depth comes from the app's model on the CPU (§5.2).
- **Look card (docs/34):** The character "Lichtleck" (light leak) sets aging "Handschuhfach, 3 Sommer" (glove compartment, 3 summers). It also sets the blocks light leak back wall and burn edges. These are part of the film look.

**Technical assignment of the built blocks:**

| Block | Belongs to | Consequence |
|---|---|---|
| Lateral chromatic aberration, color fringing, vignette | Camera (lens) | move into the camera |
| Color crossover, register offset, fading, yellowing, paper texture, dust/scratches | Film, lab, print | stay in the film look |

## 3. Principle and chain

Scene → **camera** (lens, then body) → film → development → scan/print.

1. **The camera acts on the linear scene light (HDR) before the film.** This is how real glass acts on real film (docs/03 §1). Halation, curve and grain therefore process specular highlights only afterwards.
2. **No film values in the camera, no camera values in the film preset.**
3. **The preset strength acts only on the film.** The camera has its own controls (§8).
4. **The camera stays when you change the film.** You change the film and keep the camera (and vice versa).
5. **"Ohne" (none) is the default:** no camera step, result as today.

## 4. Data object and recipe

### 4.1 `CameraProfile`

New data object in the pack, one file per type, signed like all packs.

| Part | Content |
|---|---|
| Header | id, version, name (own name according to docs/06), format and image circle |
| Lens (description) | construction type, focal length, aperture (fixed or range), blade count, coating era |
| Lens (precomputed) | vignette curve, distortion k1/k2, spectral lateral chromatic aberration Q(λ,r), longitudinal chromatic aberration Δz(λ), spherical aberration (profile, sign), coma, fog g, ghost set |
| Body | light leak (location, color, probability/strength), image window mask, film path curvature, body stray light |
| Origin | per value: from ray tracing or by hand, with source reference (internal) |

- Every value can be changed individually in Pro (§9).
- Values with effect 0 cost nothing (§6).

### 4.2 Recipe

- The recipe stores `camera`: id, version and changed values. It stays separate from the film look.
- The darkroom can change the camera afterwards because the DNG contains the scene.
- **Old recipes without `camera`:** The app reads their `lens` values as "own camera" (profile "Ohne" plus these values). The result is bit-identical to today.

### 4.3 Migration of the lens blocks

- Lateral chromatic aberration, color fringing and vignette move from the film preset into the camera.
- The remaining six blocks (§2) stay with the film as their own part of the film look.
- Own presets with lens values: see decision 2 (§13).

## 5. Physical models

The models are brief. The derivations are in the sources (§12) and in the lab.

### 5.1 Possible without depth

| Effect | Model | Note |
|---|---|---|
| Vignette | V(r) = cos⁴θ · (1 − m(r)) | m(r): mechanical shading by the mount, decreases when stopping down |
| Distortion | r′ = r · (1 + k1·r² + k2·r⁴) | barrel k1 < 0, pincushion k1 > 0 |
| Lateral chromatic aberration | M(λ) = M0 · (1 + ε(λ)·r²) | spectral in 8–16 bands instead of RGB offset, yields continuous fringes |
| Fog | I′ = I + g · ⟨I⟩ | g: uncoated 3–6 %, single-coated 1.5–3 %, multi-coated < 1 % |
| Coma | offset ∝ r · ρ² | comets on lights at the edge (highlight mask) |
| Glow | spherical aberration, undercorrected | soft glow on lights in focus |
| Diffraction | Airy radius r = 1.22 · λ · N | pinhole: optimal hole d ≈ 1.9 · √(f · λ) |
| Light leak, image window | masks | red-orange fog at an edge or shape of the image boundary |
| Ghosts, flares | after Hullin et al. 2011 (§12) | own wave K7 |

### 5.2 With depth (wave K6)

| Effect | Model |
|---|---|
| Defocus | Point image = image of the entrance pupil. Circle of confusion according to docs/03 §2 |
| Blades | Polygon with n corners when stopped down, rounding selectable |
| Soap bubbles | spherical aberration overcorrected. Bright edge in the background bokeh |
| Bokeh profile | Radial profile as a mixture of disc, edge ring and Gaussian. The sign of the spherical aberration determines the weights |
| Longitudinal chromatic aberration | Δz(λ): magenta in front of, green behind the focal plane (achromat). Own kernel per channel (photo and viewfinder) |

**State (9.11.2026):**
- The lab model `nlg.op.defocus` exists (preset Norma 50, values estimated). The design rules are in docs/39 §14 and docs/03 §4.0.
- Engine (CPU and GPU) and app include it since 9.11.2026 (darkroom, Pro, characters Klar, Seifenblase, Weich). Details and measured values are in docs/03 §4.4.
- **Viewfinder (10.11.2026):** bokeh built live, as an approximation under the same design rules (docs/39 §14.2).
- **Since 11.11.2026** the lenses from docs/42 are in photo and viewfinder (details and deviations: docs/42 §11).
- Since 11.11.2026 there are 31 more lenses from docs/43 (21 new lenses and ten fantasy bokehs).
- Final state: 49 lenses in five groups, identical in debug and release. Centra is a lab preset only. Details are in docs/43 §11.

- **Depth:** The app continuously estimates the depth from the detection images of the viewfinder (320 px) with the depth model (Depth Anything V2 Small, 518 × 518). It smooths the depth over time (share 0.5). The model runs on the CPU, about 550 ms per estimate. The GPU delegate (LiteRT) needed over 5 minutes on the first start on the Pixel 11 Pro, and the bokeh would stay off for that long. The GPU code was removed on 22.12.2026 with the update to LiteRT 2.5, which no longer has the GPU delegate. Focus is the tapped point, otherwise the face, otherwise the center.
- **Layers:**
  - The engine (`engine/src/film/view_bokeh.cpp`, shader `vfbokeh_*`) calculates 9 fixed depth layers (`kSideLayers` = 4 per side plus focal plane, until 11.11.2026 5 with 2 per side).
  - It convolves each layer as a whole with the kernel from `develop::bokeh_kernel`. The grid is at least ¼ of the output size. The kernel radius is at most 4 px on the downscaled grid.
  - It composites the layers from back to front, with the sharp plane at full resolution.
  - Since 11.11.2026 the assignment of pixels to the layers is hard (entirely to the nearest layer, finding from docs/39 §17.6). With 5 layers this gave a visible edge between sharp and blurred (jump of about 9 px blur). With 9 layers there are stepped transitions.
  - The compute time rises to about twice as many layer passes. It is not measured on the Pixel.
  - The engine recreates layers and kernels only at a clearly different range (steps of 25 %) or a different lens. It copies a new depth into the command buffer of the frame without waiting.
- **Longitudinal chromatic aberration as in the photo:** The longitudinal chromatic aberration has its own kernel per channel (red, green, blue). Color and share therefore stay separate per channel (two targets, over per channel).
- **Sequence:** `vfbokeh_prep` calculates scene light and position in the layers once at ¼. For each blurred layer these steps follow in this order: `vfbokeh_layer` (share, ¼), `vfbokeh_down` (chain up to the factor 4·2^k), `vfbokeh_conv` (kernels per channel) and `vfbokeh_comp` (over per channel into a sum behind or in front of the focal plane). Last, `vfbokeh_norm` assembles the back, sharp plane and front at full resolution and divides by the share.
- **Integration:** The steps hang in the light-source prepass before the blocks (slot OPTIK). The bokeh part (`ViewBokeh`) belongs to the viewfinder and survives film changes and new baking. The old film cross-fades without bokeh.
- **Measurement on the Pixel 11 Pro (cool, 10.11.2026):**
  - Without bokeh: 17–20 ms per viewfinder frame.
  - With bokeh "Weich" initially 50–65 ms. The bottleneck was forming the layers (each read the full image, about 33 ms).
  - After the rework: 25 ms at 30 fps. Bokeh on the GPU takes about 9 ms (layer 3, convolution 2.5, sums 1, finish 3).
  - At thermal level 3 everything rises (without bokeh then 25 ms). Then the frame rate control switches to 15 fps.
  - Measured values in context: docs/32 §13.
- **Operation:** Chip "Bokeh" in the header (Pro): off, Klar, Seifenblase, Weich, aperture f/1.4 to f/4. On release, the recipe gets the entry "bokeh". The development service then calculates the depth map (also with "Tiefe speichern" (store depth) off) and develops the photo with bokeh once more.

**Depth from the capture:** The app must store depth with every raw capture (wish of the user of 8.11.2026, own plan). It stores the depth image of the camera where the device provides one. Otherwise it stores an estimated depth map. The user can switch this off in the settings. The default is on. With the stored depth the darkroom can calculate bokeh afterwards too.

**Pitfalls of depth:**
- Halos at depth edges: guided upsampling, layers, gather with depth comparison.
- Flicker: smooth over time.
- Hair and glass: the depth model delivers errors there.

### 5.3 Body

| Part | Decision |
|---|---|
| Focal-plane shutter | Distortion of moving subjects: hardly relevant for the still image, **not simulated** |
| Leaf shutter | irrelevant to the image |
| Light leak | Back wall/seal: red-orange fog at an edge |
| Image window | Shape of the mask |
| Stray light in the body | goes into the fog |
| Parallax | not image-relevant |

## 6. Camera types

Starting values **to be calibrated**, 35 mm equivalent, values at the edge. The column "Model (internal)" names only the type. Product names appear neither here nor in the product (docs/06).

| Name (app) | Character | Construction | Model (internal) | Starting values (to be calibrated) |
|---|---|---|---|---|
| **Ohne** (none) | neutral | no camera step | today's behavior | – |
| **Messsucher** (rangefinder) | neutral, fine, edge slightly soft | double-Gauss descendant, 50 mm | 35 mm rangefinder of the 50s/60s with a standard lens | Vignette 0.5–1 EV at f/2, lateral chromatic aberration 2–5 µm, fog 0.5–1 %, k1 ≈ −0.01 |
| **Spiegelreflex** (SLR) | crisp | double-Gauss 50 mm, 6–7 blades | 35 mm SLR of the 70s with 50/1.4 | Vignette 0.7–1.5 EV at f/1.4, lateral chromatic aberration 3–6 µm, slight glow when open |
| **Mittelformat** (medium format) | gentle, square, slight soap-bubble tendency | triplet or four-element lens (triplet with cemented rear element), 80 mm | twin-lens medium format camera | Vignette ≈ 1 EV at f/3.5, edge blur 1.5 × center, longitudinal chromatic aberration |
| **Faltkamera** (folding camera) | soft, dark corners, flat | meniscus or simple triplet, uncoated | old box and bellows camera | Vignette 1.5–2.5 EV, fog 4–6 %, edge point image ≈ 3 × center, k1 ≈ −0.05, light leak possible |
| **Kompakt** (compact) | decent, edge weakness, ghosts in backlight | triplet or four-element lens, 35 mm | compact camera of the 80s/90s | Vignette 1–1.5 EV, lateral chromatic aberration 6–12 µm, k1 ≈ −0.03, fog 1–2 % |
| **Einweg** (single-use) | soft at the corners, plain | plastic meniscus f/10, curved film path | single-use plastic camera (patents internal: US5604639, US5278597, US5701207) | Vignette 1.5–2 EV, lateral chromatic aberration 10–20 µm, fog 3–5 %, edge point image 2–3 × center, k1 ≈ −0.06 |
| **Spielzeug** (toy) | blurry, hard vignette, light leaks | plastic meniscus without pressure plate | simple plastic toy camera | Vignette 2–3.5 EV, edge point image 4–6 × center, lateral chromatic aberration 15–30 µm, strong light leak |
| **Lochkamera** (pinhole) | diffraction softness, infinite depth of field, no color aberration | hole ≈ 0.25 mm at 50 mm (f/200) | pinhole camera | Vignette 1–2 EV (cos⁴) |

- **Reserve for later:** panning panorama (cylindrical projection), large format (movements only with depth).
- **Not camera:** half frame and instant picture belong to format and material.
- **Switching off (docs/33 §4.2):** A profile with effect 0 costs nothing. "Ohne" means: no pass.

## 7. Camera lab

Extension of the lens lab from docs/03 §7. The lab stays Python (`lab/nlglab`, plugins such as `optics_special.py`, light sources in `modules/`).

1. **Prescription** from the patent: radii, thicknesses, glass, aperture position (§12, source 1).
2. **Glass** from refractiveindex.info (CC0, §12), old glasses approximated via (nd, νd).
3. **Spectral ray tracing** with rayoptics or optiland, 7–9 wavelengths, over field × aperture (later × defocus for K6).
4. **Fit** of the compact parameters from §4.1.
5. **Export** as `CameraProfile`.

- **Check of every prescription:** focal length and spot diagram against the patent figures. This catches OCR errors.
- **Without a prescription** (plastic toy, light leak): parameters by hand, physically justified, with source reference.
- **Validation:** against lensfun values (internal only, nothing is embedded) and against our own test captures.
- **Only numbers go into the app,** no code and no files of the tools.

## 8. Engine

A separate camera step before the film. In the viewfinder and in the photo it runs, if possible, in the same shader (like `lens()` today).

| Effect | Implementation | Viewfinder |
|---|---|---|
| Distortion and lateral chromatic aberration | one shared radial warp with N bands | 4–6 bands (photo 12) |
| Vignette | formula | same |
| Edge blur | field-dependent blur | pyramid, ¼ resolution |
| Fog | coarse mip level | same |
| Coma, glow | highlight mask, reuse the existing light-source pyramid | same |
| Light leak, image window | masks | same |
| Bokeh (K6) | own pass with depth, first in the photo | Approximation since 10.11.2026: 9 depth layers (since 11.11.2026), convolved downscaled (§5.2). Photo: GPU path in the darkroom since 9.11.2026 (docs/03 §4.4) |

- Effect 0 costs nothing. "Ohne" is no pass (docs/33 §4.2).
- A separate strength of the camera is open (decision 4, §13). The preset strength acts only on the film.

## 9. Operation

### 9.1 Simple

- **Look card:** New section "Kamera" at the very top, before "Film". Same visual language as the card (docs/34 §4.1): illustrated tiles per camera type, spring animation.
- **Strength of the camera:** at most one row, beads 0 · 50 · 100 · 150 %. Optional, see decision 4.
- **Viewfinder:** small camera chip in the header or footer. Tapping the chip opens the tile selection as a sheet.
- **Switching:** The viewfinder cross-fades in 150 ms, as with a preset switch.
- **Language:** no technical values in simple mode (docs/34 §7).
- **Separation:** The camera stays when you change the film.

### 9.2 Pro

- **Factory:** new tab "Kamera" before "Film".
  - Type choice, aperture (where the profile has a range)
  - all parameters, grouped by lens and body
  - origin per value (ray tracing or by hand)
  - "Zurücksetzen" (reset)
- **Tab "Bausteine" (blocks):** keeps only film and lab blocks.
- **Darkroom:** new section "Kamera".
- **Lens presets from docs/03** (Norma, Aura, Satin, Perle, Patina): lenses selectable in Pro within a camera type.

### 9.3 Names

- Own descriptive names according to docs/06: Messsucher, Spiegelreflex, Mittelformat, Faltkamera, Kompakt, Einweg, Spielzeug, Lochkamera, Ohne.
- Models only in the internal column (§6).
- Illustrations in our own design, no imitated body designs (trade dress).

## 10. Waves

| # | Wave | Content | Effort |
|---|---|---|---|
| K1 | Separation | `CameraProfile`, recipe `camera`, migration of the three lens blocks, profile "Ohne" (bit-identical), engine step with the existing effects | small to medium |
| K2 | Camera lab | Ray tracing, glass import, fit, export. First prescriptions from patents (meniscus, triplet, double Gauss) | medium to large |
| K3 | New effects without depth | Distortion, spectral lateral chromatic aberration, edge blur, fog, light leak and image window, coma and glow, diffraction (pinhole), each in engine and lab | large |
| K4 | Simple UI, first types | Einweg, Spielzeug, Faltkamera, Kompakt, Lochkamera, Ohne | medium |
| K5 | Pro UI, more types | Tab Kamera, darkroom. Messsucher, Spiegelreflex, Mittelformat (initially without bokeh) | medium |
| K6 | Depth and bokeh | docs/03 §3–4: soap bubbles, longitudinal chromatic aberration in the bokeh. Photo first, viewfinder according to performance (docs/32). **Partly done (9.11.2026):** soap bubbles and longitudinal chromatic aberration in the photo of the darkroom. **Viewfinder (10.11.2026):** bokeh built live as an approximation, with longitudinal chromatic aberration. Measurement on the Pixel done (§5.2, docs/32 §13) | large |
| K7 | Ghosts and flares | after Hullin 2011, after a short patent search | large |

## 11. Tests

- **Lab:** References per effect with edge chart, dot grid and gray wedge.
- **Values:**
  - lateral chromatic aberration offset at the edge against ray tracing ± 0.1 px
  - vignette curve against ray tracing and formula
- **Engine parity (as docs/33 §5):** ΔE2000 mean ≤ 0.5 for the photo, ≤ 1.0 in the viewfinder.
- **Bit identity:** "Ohne" and old recipes without `camera` deliver the same result as today.
- **JVM:** profile parsing and migration of the `lens` values.
- **Device** (via `am instrument`, only affected tests):
  - camera change without restarting the camera
  - compute time per step (docs/32 phase 0)
- **Visual comparison** against our own test captures of real cameras.
- **Pixel:** check on the device, then close the app (AGENTS.md).

## 12. Sources and legal situation

Principle: Only numbers and our own calculations go into the app. No texts, images or code of third parties. The lab keeps sources and origin internally, not in the product (docs/06).

| # | Source | License / status | Use |
|---|---|---|---|
| 1 | Expired patents: Google Patents https://patents.google.com, DEPATISnet, Espacenet | Numbers are facts. US patents are in the public domain. For DE/GB this is plausible, still to be confirmed | Fetch lens prescriptions (radii, thicknesses, glass, aperture position) ourselves from the patent documents. Do not copy third-party recalculation collections (the compilation may be protected). Check every prescription by focal length and spot diagram (OCR errors) |
| 2 | Glass data: https://refractiveindex.info, data paper https://www.nature.com/articles/s41597-023-02898-2 | Database CC0 1.0. The code is GPL | only the data, not the code. Manufacturer catalogs (Schott, Ohara, Hoya): only individual coefficients after a check of the terms. Approximate old glasses via (nd, νd) |
| 3 | Ray tracers: rayoptics https://github.com/mjhoptics/ray-optics (BSD-3), optiland https://github.com/HarrisonKramer/optiland (MIT) | BSD-3 or MIT | Tool in the lab (reads .zmx/.seq, AGF catalogs). Only numbers go into the app |
| 4 | Hullin, Eisemann, Seidel, Lee: "Physically-Based Real-Time Lens Flare Rendering", SIGGRAPH 2011, https://resources.mpi-inf.mpg.de/lensflareRendering, Polynomial Optics (Hullin, Hanika, Heidrich 2012) | Publications. Rendering methods may be patented | Method for ghosts and flares (K7). Before a 1:1 implementation, a short patent search |
| 5 | Moritz von Rohr: "Die Bilderzeugung in optischen Instrumenten" (1904, HathiTrust); the author died 1940 | public domain | Background for aberrations and prescriptions |
| 6 | H. H. Nasse (2010): "Depth of Field and Bokeh" | copyrighted texts | only as a source of facts (relationship between spherical aberration and bokeh profile). Take nothing over |
| 7 | lensfun (data CC BY-SA 3.0); camera-wiki.org | CC BY-SA 3.0 (share-alike) | lensfun only for validation, **do not embed**. Read camera-wiki.org only as a source of facts, no texts or images |

**Open legal questions (assess yourself before delivery):**
1. Terms of use of DEPATISnet.
2. Public-domain status of the DE and GB patents.
3. Manufacturer catalogs for glass data.
4. Patents on rendering methods (K7, K6).
5. EU database right for lensfun (validation only, no embedding).

## 13. Decisions (user, 8.11.2026)

All adopted as recommended:

| # | Question | Decision |
|---|---|---|
| 1 | Camera and preset | Camera independent of the preset (stays when you change the film). An own preset can optionally "save it along" (switch when saving, default off) |
| 2 | Lens values in own presets | on first load, the app automatically creates an own camera "<preset name> Objektiv" (lens). The result is bit-identical |
| 3 | Light leak | Character "Lichtleck" stays with the film (aging). A real body light leak only via the camera type |
| 4 | Scope in simple mode | 8 types + "Ohne", no strength row for the camera |
| 5 | Aspect ratio | a camera type only suggests the format. It does not set it |
| 6 | Bokeh wave K6 | decide after measuring the compute time (docs/32 phase 0, docs/38). The app already stores depth with every capture (docs/37). Photo part built (9.11.2026, docs/03 §4.4). Viewfinder approximation built (10.11.2026, §5.2). Measurement on the Pixel open |
