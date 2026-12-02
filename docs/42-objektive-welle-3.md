# 42 – Fifteen New Lenses for the Release Build (Plan)

Plan of 11.11.2026. Changed on 11.11.2026 following a decision by the user: Sonor instead of Inclina, focal length only as a character designation. Implemented on 11.11.2026 (§11).

**State of 11.11.2026 (later):** This text is the historical plan. The list in the release has 49 lenses (docs/43 §7). Penta and Sonor are now called Quinta and Lenis in the app (ids stay).

**Occasion:** The user's request to plan ten new lens and bokeh simulations. In the release version they are to be usable as public domain (or under a license that expressly permits commercial use). Nothing subject to patents. Addendum on the same day: five additional "creative" lenses with an unusual rendering of the bokeh.

**Basis:**
- docs/03: lens simulation, bokeh renderer (§4.0 patent boundary, §4.4 state in the app).
- docs/06: names (no manufacturer and product names of lenses).
- docs/13: creative blocks (§3.6 anamorphic light streaks, §3.7 tilt, §3.8 pinhole camera).
- docs/35: camera types.
- docs/39: patent review (§14 design rules, §16 short search for this plan).

**Note: search log and technical classification, not legal advice.** It is not a freedom-to-operate review.

## 1. Result in brief

- **15 characters:** 10 in the main catalog, 5 creative. All calculate with **one pupil for the whole image**. None changes pupil or kernel shape per image region.
- **Own code, no third-party license:** parametric pupil and profile models from textbook optics. No third-party code, no third-party model, no third-party measurement data, no third-party lens profile.
- **Short search (11.11.2026):** For none of the 15 kernel shapes was a patent found that claims exactly this shape as a calculated effect. Individual risk low.
- **Tilt dropped:** The user decided to take Inclina 90 TS out of the plan (medium risk, §5). Sonor 50/1.5 takes the place at no. 9.
- **Two overarching findings** that also affect the three existing characters:
  - Xiaomi US 12,136,198 B2 (preset switching). New design rule P14.
  - Samsung US 11,094,041 B2 (layer renderer). Separate review P15.
- **Honest overall statement:** A short search cannot guarantee "Nothing subject to patents". The documentation says this: For the 15 shapes themselves, the search found nothing relevant. All shapes comply with the design rules and are own code without a third-party license. Before the sales start in the USA, only P14 and P15 themselves remain to be assessed. The earlier tilt item is dropped.
- **Costs:** no additional passes. Shapes are just different kernels. The split lens is a per-pixel surcharge. Only three to five characters need larger kernels (16 px, about 4× convolution for these lenses).

## 2. Framework: what release-ready means

- **License:** All models are own code. There is thus no third-party license, and the MIT/Apache/ISC question does not arise. The optical models are historical designs and principles whose protection rights have expired (tables below, column "Model").
- **Names:** own names according to docs/06. Satin and Ovalis are already reserved there (preliminary search passed for Ovalis). The name Inclina stays reserved in docs/06 but is not used here (§5). All other names here, including Sonor, are working titles. The trademark search is pending (docs/06 §4).
- **Design rules** from docs/39 §14 and docs/03 §4.0 apply unchanged:
  - Depth layers, one whole convolution per layer, composited from back to front.
  - Circle of confusion directly from aperture, focal length and focus.
  - Shape fixed from the preset, not drawn by the user.
  - No light source detection, no highlight boosting.
  - Parameters estimated (`dataStatus: estimate`), not measured from specific lenses, no camera-lens profiles.
  - No model of the phone lens.
- **One pupil for the whole image:** Only these four kinds are allowed:

| Kind | What is changed | Comparison |
|---|---|---|
| (a) | a different pupil shape, the same everywhere | like the blade count today |
| (b) | a different radial profile | like the switch from Klar (clear) to Seifenblase (soap bubble) |
| (c) | a separate kernel per color channel | like the longitudinal chromatic aberration |
| (d) | a shift of the focal plane depending on the image position | like the split lens (§3.10) |

## 3. The ten lenses

Models are descriptive only and internal only. Years serve as evidence for "public domain". Risk according to the search: docs/39 §16.

| No. | Name (working title) | Model (internal) | Look | Model | New parameters | Kind | Effort | Risk |
|---|---|---|---|---|---|---|---|---|
| 1 | Satin 100/2.8 | Apodization lens (principle since the 1930s, production lens end of the 1990s) | creamy discs without an edge, equally soft front and back | Pupil transmission T(ρ) = exp(−ρ²/2σ²) | `apodization` | (b) | small | low |
| 2 | Anulus 300/5.6 | Mirror lens (Cassegrain 1672, Maksutov 1941) | rings ("donuts") instead of discs, no longitudinal chromatic aberration, fixed aperture | annular pupil with central obstruction ε | `obstruction` (0.3–0.45) | (a) | small | low |
| 3 | Ovalis 40 A | anamorphic cinema lenses (cylinder attachment, 1920s/1950s) | vertically oval discs, the same everywhere | elliptical pupil, squeeze factor 1.33 / 1.5 / 2 | `squeeze` | (a) | small | low |
| 4 | Stella 50/2 | Lenses of the 1970s with concavely ground blades | round when open, star-shaped discs when slightly stopped down | blade polygon with negative rounding | `bladeCurvature` (< 0 = star) | (a) | small | low |
| 5 | Penta 50/1.8 | simple standard lenses with 5 straight blades | pentagons when stopped down, slightly bright edge, moderate longitudinal chromatic aberration | only existing parameters (blades 5, roundness 0, ring 0.15, lca 60) | nothing | preset only | minimal | low |
| 6 | Asphera 35/1.4 | modern fast lenses with molded aspherics | hard, bright discs with fine concentric rings ("onion rings"), hardly any chromatic aberration | radial profile times (1 + a · cos(2π · n · ρ²)) | `onionAmount` (0–0.3), `onionRings` (6–12) | (b) | small to medium | low |
| 7 | Velum 120/4.5 | Soft-focus lens with sieve aperture (around 1930) | sharp core with glow. Discs with center point and ring of dots | pupil = central opening plus ring of small holes, plus the glow block (like Aura 135) | `sieveHoles` (12–20), `sieveShare` | (a) | medium | low |
| 8 | Monokel 80/4 | single-element meniscus (Wollaston 1812) | very soft, strong color fringing in front of and behind the focus | only existing parameters (soft 0.5, spherical −0.9, lca 300 µm) plus glow | nothing | preset only | minimal | low |
| 9 | Sonor 50/1.5 | fast standard lenses of the 1930s, protection rights expired | soft background, harder foreground | only existing parameters (11 blades, round, soft 0.1, spherical −0.45, lca 80 µm) | nothing | preset only | minimal | low |
| 10 | Bifo 50/2 | Split lens and split diopter (cinema, 1960s/70s) | two focus zones in the image (e.g. near on the left, far on the right), soft transition | Focus disparity d_f switches along a line between two values | `splitPos`, `splitAngle`, `splitDiopter`, `splitWidth` | (d) | small | low |

### 3.1 Satin 100/2.8

- **Model:** The transmission falls off bell-shaped toward the pupil edge. Discs have no edge.
- **Light loss:** The virtual exposure compensates or displays the T-stop.
- **Check:** σ = 0 (off) gives the normal bokeh.

### 3.2 Anulus 300/5.6

- **Model:** Annular pupil. ε is the ratio of center to outer edge.
- **Mirror:** no longitudinal chromatic aberration, `lca_um` = 0. Aperture fixed.
- **Check:** ring inner radius = ε.

### 3.3 Ovalis 40 A

- **Model:** Elliptical pupil, the same everywhere. The squeeze is the factor `squeeze`.
- **Not part of this plan:** the horizontal light streaks from docs/13 §3.6. They need their own short search and their own block (see §8: conceivable only as a convolution of the whole image).
- **Check:** aspect ratio of the kernel = squeeze factor.

### 3.4 Stella 50/2

- **Model:** Blade polygon, edges curved inward (negative rounding). Round when open, star when stopped down.
- **Rule:** The star arises only from the pupil shape, not from boosting saturated pixels (see §8, Motorola and Adobe).

### 3.5 Penta 50/1.8

- Pure preset, no new code in the engine. First wave (W1).

### 3.6 Asphera 35/1.4

- **Model:** Radial profile with cosine modulation over ρ². `onionRings` counts the rings.
- **Kernel resolution:** needs a 16 px kernel radius (§6.3). In the viewfinder, the disc appears simplified.

### 3.7 Velum 120/4.5

- **Model:** The pupil consists of a central opening and a ring of small holes. `sieveShare` is the light share of the ring. The existing glow block provides the glow.
- **Kernel resolution:** 16 px (§6.3).

### 3.8 Monokel 80/4

- Pure preset from existing parameters plus glow.

### 3.9 Sonor 50/1.5

- Pure preset from existing parameters, no new code in the engine. First wave (W1).
- **Model:** 11 blades, round, soft 0.1, spherical −0.45, lca 80 µm. Soft background, harder foreground.
- **Check:** Background discs softer than foreground discs (sign of spherical).

### 3.10 Bifo 50/2

- **Model:** d_f switches along a line (position `splitPos`, angle `splitAngle`) between two values (`splitDiopter`). The transition is soft (`splitWidth`).
- **Classification:** Two image zones with different focus distance are a known method of image synthesis (split diopter, docs/39 §16.5). The pupil stays a single one.

## 4. The five creative lenses

All five are fixed pupil masks from the preset, the same everywhere in the image, kind (a) or (c). Numbers 11 to 15 follow the search (docs/39 §16.3).

| No. | Name | Model (internal) | Look | Model | New parameters | Kind | Effort | Risk |
|---|---|---|---|---|---|---|---|---|
| K1 (11) | Gemini 50/2 | Two-hole aperture (Scheiner disc, 1619) | Out-of-focus areas appear doubled instead of soft. In the focal plane the images coincide | Pupil of two holes (spacing, hole size, rotation angle) | mask `twin`, `maskSize`, `maskAngle` | (a) | not estimated | low |
| K2 (12) | Rima 85/2 | Slit aperture | Blur as streaks in one direction (wipe), almost sharp across it | Slit (width, angle) | mask `slit` | (a) | not estimated | low |
| K3 (13) | Luna 85/2 | Crescent aperture (half-covered pupil) | Crescents. In front of the focal plane they are mirrored relative to behind it | Circle minus offset circle | mask `crescent` | (a) | not estimated | low |
| K4 (14) | Chroma 50/2 | Color-split aperture (red/cyan halves, principle of the color filter aperture) | colored double fringes in the blur, swapped front and back. Focal plane color-neutral | a different pupil half per color channel | mask `chroma` | (c) | not estimated | low |
| K5 (15) | Reticula 50/1.4 | Mesh or grid in front of the lens | Discs with honeycomb or grid structure | Pupil times grid pattern | mask `mesh`, `meshCount`, `meshBar` | (a) | not estimated | low |

- **K1 Gemini:** In the focal plane, the two images coincide. Double images arise only in the blur. A 16 px kernel is sensible.
- **K2 Rima:** The slit acts like a directional wipe blur. A 16 px kernel is sensible.
- **K3 Luna:** Physically correct for an asymmetric pupil: the kernel for the foreground is point-mirrored (sign of `signed_r`). Own test (§10).
- **K4 Chroma:** The engine convolves per channel with its own kernel anyway. Patents on color-coded apertures concern depth measurement (capture and depth estimation), not rendering. This holds as long as the app only does rendering (docs/39 §16.3).
- **K5 Reticula:** The grid needs a 16 px kernel (§6.3). In the viewfinder, the disc appears simplified.

## 5. Deliberately not included

- Freely selectable subject masks (heart, star as a stencil) and shapes drawn by the user.
- Anything with light source detection (US 8,824,821).
- Pinhole and zone plate (Pertusa 50): already in docs/35 K3 and docs/13 §3.8.
- Anamorphic light streaks (docs/13 §3.6): own block, own short search.
- **Inclina 90 TS (tilt, tilted focal plane):** Medium patent risk according to the short search (docs/39 §16.4). The nearest US patents have lapsed, and reinstatement is possible. A Chinese application from 2024 is close in content. Decision of the user of 11.11.2026. The name stays reserved in docs/06. Replacement: Sonor 50/1.5 at no. 9.

## 6. Implementation

### 6.1 Current state of the engine

- `BokehOptions` (engine/src/develop/bokeh.h): blades, roundness, rotation_deg, ring, soft, spherical, lca_um, layers = 16. Kernel at most 8 px (`kBokehMaxKernelPx`), larger blur on a downscaled grid.
- `bokeh_kernel()` rasterizes the kernel with oversampling from `inside_aperture(u, w, …)` times radial profile. This is the place for new pupil masks and profiles.
- GPU (`bokeh_gpu.cpp`, `bokeh_*.comp`) and viewfinder (`film/view_bokeh.cpp`, kernel at most 4 px) use the same kernel. New shapes arrive there without new passes.
- Kotlin: `BokehLens` in core/media/.../Bokeh.kt (today Klar, Seifenblase, Weich), `bokehEngineJson`, `BokehControls` in DarkroomScreen.kt, `ViewfinderBokeh.kt`.
- Lab: plugin `nlg.op.defocus` (lab/nlglab/plugins/optics_bokeh.py), reference `lab/tools/make_bokeh_ref.py`, comparison `engine/tests/test_bokeh.cpp` (CPU 0.0000, GPU ≤ 0.002).

### 6.2 Pupil mask block and parameters

- `BokehOptions` gets `mask` (disc, annulus, sieve, twin, slit, crescent, chroma, mesh) with two or three numbers (`mask_a`, `mask_b`, `mask_angle_deg`).
- In addition `squeeze`, `blade_curvature`, `apodization`, `onion_amount`, `onion_rings`.
- `bokeh_kernel()` gets the color channel as an argument (different only for `chroma`).
- Focal plane: `split_*` enter the calculation of the circle of confusion per pixel.

### 6.3 Kernel resolution

- With a kernel radius of at most 8 px, onion rings, sieve dots and mesh cannot be represented.
- For Asphera, Velum, Reticula (and sensibly for Gemini, Rima), the app raises the maximum radius per lens to **16 px** (field `max_kernel_px`).
- **Cost:** convolution about 4× for these lenses, otherwise unchanged.
- **Viewfinder** (≤ 4 px): These characters appear simplified there (ring or disc). The app text states this.
- **Cost otherwise:** no additional passes (§1).

### 6.4 Order of work

- **Lab first** (reference), then engine CPU, GPU, viewfinder, app.
- For each character, a lab test of the shape and the comparison engine against lab as today (§10).

### 6.5 App operation

- With 3 + 16 characters, the chip row is no longer enough.
- Selection as a **list with groups** and a small kernel image as a preview:

| Group | Characters |
|---|---|
| Klassisch (classic) | Klar, Penta, Sonor |
| Weich (soft) | Weich, Seifenblase, Satin, Velum, Monokel |
| Form (shape) | Anulus, Ovalis, Stella, Asphera |
| Schärfeebene (focal plane) | Bifo |
| Kreativ (creative) | Gemini, Rima, Luna, Chroma, Reticula |

- The assignment is a proposal. Asphera could also be listed under "Klassisch".
- Only the split lens needs its own controls (angle, position).
- Simple mode: open, decision of the user (§9).

### 6.6 Recipe and focal length

- **Recipe:** `RecipeBokeh.lens` stays the id. New fields for the split lens.
- **Focal length:** Today the app calculates with a fixed 50 mm (`BokehLens.FOCAL_MM`). Decided (user, 11.11.2026, §9): The focal length in the name is only a character designation. The blur continues to calculate with 50 mm, `BokehLens.FOCAL_MM` = 50 stays.

### 6.7 Side finding: `DarkroomSession::update_bokeh`

Only reported, not changed. `DarkroomSession::update_bokeh` (engine/src/develop/develop.cpp) does not compare all fields in `same`. Two lenses that differ only in those would not be recalculated in the darkroom preview. With the new parameters, the comparison must be complete, best as `operator==` on `BokehOptions`.

**State (11.11.2026):** Done. `BokehOptions` has `operator==` over all fields, `update_bokeh` compares completely with it (§11).

## 7. Order (waves W1–W5)

| Wave | Content | Characters | New code in the engine |
|---|---|---|---|
| W1 | presets only | Penta 50, Monokel 80, Sonor 50 | no |
| W2 | radial profile and simple masks | Satin 100, Anulus 300, Ovalis 40 A, Stella 50 | yes, small |
| W3 | focal plane | Bifo 50 | yes, small |
| W4 | fine masks, 16 px kernels | Asphera 35, Velum 120 | yes |
| W5 | creative | Gemini, Rima, Luna, Chroma, Reticula | yes |

## 8. Patent situation

Summary of the short search of 11.11.2026. The full log is in docs/39 §16. Evidence levels there: [A] claim read, [Z] summary only, [S] hit only. Search log, not legal advice.

### 8.1 Per variant

| Variant | Risk | Most important finding | Consequence for the build |
|---|---|---|---|
| 1 Satin (apodization) | low | nothing relevant | implementable |
| 2 Anulus (ring) | low | nothing relevant | implementable |
| 3 Ovalis (oval) | low | Adobe US 8,824,793 (only with highlight boosting) | implementable, one kernel for the whole image |
| 3b Light streaks (not part of the plan) | low to medium | NVIDIA US 9,418,400. Huawei WO 2018/032783 | only as a convolution of the whole image. No bright-pass regions, no special frequency-domain path |
| 4 Stella (star) | low | Motorola US 12,450,701 (only with highlight boosting) | implementable. Do not couple the star with boosting saturated pixels |
| 5 Penta (pentagon) | low | US 8,400,461 unread | implementable. Read US 8,400,461 when the opportunity arises |
| 6 Asphera (onion rings) | low | nothing | implementable |
| 7 Velum (sieve aperture) | low | nothing | implementable |
| 8 Monokel (meniscus) | low | US 10,664,953 (neural network) | implementable. Calculate the kernel per color channel classically |
| 9 Sonor (standard lens) | low | nothing relevant | implementable |
| 10 Bifo (split diopter) | low | nothing. Lytro (lapsed) only marginal | implementable |
| 11 Gemini (two-hole) | low | nothing | implementable |
| 12 Rima (slit) | low | nothing | implementable |
| 13 Luna (crescent) | low | US 12,412,315 (neural network only) | implementable |
| 14 Chroma (color-split) | low | only patents on depth estimation | implementable as long as only rendering is done |
| 15 Reticula (mesh, grid) | low | nothing | implementable |
| Overarching: preset shape masks | **high (USA), low (EP/DE)** | Xiaomi US 12,136,198 B2. EP 4297421 B1 narrower | assess claim 1 itself against the preset switching (P14). No automatic effect selection |
| Side finding basic renderer | medium | Samsung US 11,094,041. Google US 9,639,945 (active) | review separately against the layer renderer (P15) |

### 8.2 The two overarching findings

**Finding 1: Preset selection (Xiaomi US 12,136,198 B2).** It concerns the preset architecture as a whole, including the three existing characters.
- Claim 1 [A]: selection of one of several preset blur algorithms that simulate lens effects. When the user switches from effect 1 to effect 2, the method fetches "processing data" from the first pass and reuses it in the second.
- Risk USA high. The operator assesses the interpretation themselves. Distribution without the USA (docs/36 §13.9).
- The EP version (EP 4297421 B1, 4.3.2026) additionally requires the **automatic** choice of the effect from focus distance, ambient brightness, subject and light spot detection. Risk EP/DE low as long as the user chooses.
- **State in the code:** `DarkroomSession::update_bokeh` discards the old result on switching and recalculates from the scene light. `apply_bokeh` also rereads the depth map in the process. The app reuses nothing from the pass of the previous character.
- **New design rule (P14):** When the user switches the lens, the app reuses no intermediate results of the previous blur pass (no layer or kernel cache across the switch). The app does not choose the lens automatically from focus distance, brightness, subject or light spots.
- **Open (own assessment):** Do the precomputed, lens-independent depth map and, in the viewfinder, the persistent depth texture count as "processing data"?

**Finding 2: Layer renderer (Samsung US 11,094,041 B2).** It concerns the existing renderer.
- Filed 29.11.2019, status not checked.
- Claim 1 [A]: The method determines the depth-of-field range. From it, the method forms several layers with different disparity ranges via a circle-of-confusion curve from maximum and minimum disparity. It blends the layers, with at least a foreground, in-focus range and background layer.
- Proximity medium, review separately (P15).
- In addition Google US 9,639,945 B2 (active, mask with soft transition between two depths for image effects such as exposure, contrast, color): proximity low to medium. The patent is relevant only for depth-dependent tone or color effects.

### 8.3 Tilt

- Dropped, see §5. Findings and assessment (medium) are in docs/39 §16.4.
- P16 applies only if the tilt is taken up again.

### 8.4 Limits of the search

- Google Patents blocked after a few queries, Espacenet throttled.
- Legal status documented for only three patents from legal events.
- CN, JP and KR not read in the original wording.
- Applications of the last roughly 18 months partly still unpublished.
- A negative search does not prove freedom to operate. Details: docs/39 §16.9.

## 9. Decisions and open points

### Decisions (user, 11.11.2026)

| No. | Question | Decision |
|---|---|---|
| 1 | No. 9 in the catalog | Sonor 50/1.5 takes the place of Inclina 90 TS. The tilt drops out of the plan (§5). |
| 2 | Focal length in the name only character or also for the blur? | Only character designation. The blur continues to calculate with 50 mm (§6.6). |
| 3 | Thread pool in development (docs/32 §14) | Stays in until measured on the Pixel. |

### Open

| No. | Question | Proposal |
|---|---|---|
| 1 | Names (working titles, now including Sonor) and trademark search | Trademark search according to docs/06 §4 before the sales start |
| 2 | Creative lenses only in Pro mode or also in Simple mode? | open, decision of the user. State of 11.11.2026: bokeh still exists only in Pro mode, and the implementation did not change that (§11) |

## 10. Tests

| Test | Checks | Where |
|---|---|---|
| Aspect ratio of the kernel = squeeze factor | Ovalis | Lab, engine |
| Ring inner radius = ε | Anulus | Lab, engine |
| Crescent mirrored in front relative to behind (`signed_r`) | Luna | Lab, engine |
| Shape per character (mask and profile against the specification) | Velum, Asphera, Gemini, Reticula | Lab |
| Comparison engine against lab (today CPU 0.0000, GPU ≤ 0.002) | all new kernels | `engine/tests/test_bokeh.cpp` |
| Comparison in `update_bokeh` complete (`operator==`) | all parameters | Engine |
| Preset switch without intermediate results of the predecessor (P14) | all characters | Engine |

Only the affected device tests run, no full suite.

## 11. State of the implementation (11.11.2026)

All waves W1–W5 were built and checked on 11.11.2026: the fifteen lenses (15 presets).

### 11.1 What is built

**Lab** (`lab/nlglab/plugins/optics_bokeh.py`, `lab/presets/lens/*.yaml`, `lab/tests/test_bokeh.py`, `lab/tools/make_bokeh_ref.py`):
- New parameters of `nlg.op.defocus`: `bladeCurvature` (< 0 = star), `squeeze`, `apodization` (σ of the bell in pupil radii), `onionAmount`, `onionRings`, `mask` (disc, annulus, sieve, twin, slit, crescent, chroma, mesh) with `maskA`, `maskB`, `maskAngleDeg`, `splitDiopter`, `splitAngleDeg`, `splitPos`, `splitWidth`, `maxKernelPx` (8 or 16). The range of `lcaUm` (±400) is extended.
- 15 presets in `lab/presets/lens`: penta50, monokel80, sonor50, satin100, anulus300, ovalis40, stella50, bifo50, asphera35, velum120, gemini50, rima85, luna85, chroma50, reticula50 (`dataStatus: estimate`). Velum and Monokel additionally have the glow block in the lab preset.
- In front of the focal plane, the pupil mask appears point-mirrored (Luna, Chroma).
- Split lens: surcharge on the focus depth per image location with a soft transition (smoothstep). The pupil stays the same everywhere.

**Engine** (`engine/src/develop/bokeh.{h,cpp}`, `bokeh_gpu.cpp`, `develop.cpp`, new shader `bokeh_conv_big.comp`):
- `BokehOptions` has the new fields (`blade_curvature`, `squeeze`, `apodization`, `onion_amount`, `onion_rings`, `mask`, `mask_a`, `mask_b`, `mask_angle_deg`, `split_*`, `max_kernel_px`, `orientation`) and `operator==` over all fields. `DarkroomSession::update_bokeh` compares completely with it.
- `bokeh_kernel()` gets the color channel (different only for `chroma`). The shape stands upright in the photo: `orientation` (EXIF orientation) rotates the kernel into the orientation of the sensor image. This affects Ovalis, Rima, Luna, Chroma and the split lens for photos taken in portrait.
- 16 px kernels (`max_kernel_px` = 16) for Asphera, Velum, Reticula, Gemini, Rima.
  - GPU: own convolution shader `bokeh_conv_big.comp` (one pixel per thread, 50 × 50 tile in shared memory, kernels directly from the buffer). The previous shader cannot hold 35 × 35 kernels in its shared memory.
  - The parameter buffer now holds 4096 values (kernels from channel · 1280, Gaussian weights from 3840).
- Design rule P14 as a test: `bokeh_lens_change_reuses_nothing`. The result for a lens is bit-identical whether the engine calculated another one before (CPU and GPU).
- Kernel image for the app: `nlg_bokeh_kernel` (C API), `NlgEngine.bokehKernel` (Kotlin).

**Viewfinder** (`engine/src/film/view_bokeh.cpp`, shader `vfbokeh_common.glsl`):
- All values of the lenses go to the viewfinder (`nlg_viewfinder_set_bokeh` now takes 24 values). The kernels stay at most 4 px there. Fine masks (sieve, grid, onion rings) therefore appear simplified. A note in the selection sheet states this (Velum, Asphera, Reticula).
- Split lens in the viewfinder: surcharge on the circle of confusion per pixel in the shader. If the phone is held in landscape, the viewfinder rotates shapes and dividing line the way they stand in the upright photo.

**App** (`core/media/.../Bokeh.kt`, `feature/darkroom/.../BokehLensPicker.kt`, `DarkroomScreen.kt`, `feature/viewfinder/.../ViewfinderBokeh.kt`, `ViewfinderController.kt`):
- `BokehLens`: 18 lenses in the release (3 old and 15 new) in five groups:
  - Klassisch (Klar, Penta, Sonor)
  - Weich (Weich, Seifenblase, Satin, Velum, Monokel)
  - Form (Anulus, Ovalis, Stella, Asphera)
  - Schärfeebene (Bifo)
  - Kreativ (Gemini, Rima, Luna, Chroma, Reticula)
- Selection as tiles with a kernel image (calculated by the engine, shown stopped down at f/4) in groups. The same selection exists in the darkroom (tab "Foto" (photo)) and in the viewfinder (the chip "Bokeh" now opens a sheet instead of a menu). Under the selection is a sentence about the chosen lens.
- Split lens (Bifo): the darkroom has the controls "Nah scharf" (near in focus) (direction in steps of 15°) and "Trennlinie verschieben" (move dividing line). New recipe fields: `splitAngleDeg`, `splitPos` in `RecipeBokeh`. In the viewfinder the default applies (near on the left), without controls.
- Texts in German and English in `feature/darkroom/src/main/res/values{,-de}/strings.xml`.

### 11.2 Deviations from the plan

- **Aperture:** For all lenses the aperture stays selectable, also for Anulus (§3.2: "aperture fixed"). Reason: The calculation is with 50 mm (decision §6.6). With a fixed aperture of f/5.6, hardly any blur would remain.
- **Penta and Stella** are fully open and round only at f/1.4 (field `openF` in `BokehLens`). From f/2 the blade shape applies, so that it is visible at the default f/2.
- **Glow of Velum and Monokel:** coupled with the glow block only in the lab preset. In the app, the user still selects the glow separately as a block. The lens does not switch it on.
- **Names:** In the app the short names without focal length appear (e.g. "Satin"), because the focal length is only a character designation.
- **Chroma:** The per-channel kernels act on the three channels of the scene light (like the longitudinal chromatic aberration). The fringes are therefore not purely red and cyan.
- **Ovalis:** The squeeze is fixed at 1.5 (the plan names 1.33 / 1.5 / 2 as options).
- **No new device UI test:** The interface was checked by hand on the emulator.

### 11.3 Tests and measured values

- **Lab:** 45 tests in `lab/tests/test_bokeh.py` passed (15 old, 30 new: per lens shape or profile, split lens, 16 px kernels, all 15 presets valid).
- **Engine:** Comparison against the lab (`engine/tests/test_bokeh.cpp`, `bokeh_matches_lab`) now 18 cases (6 old, 12 new: satin, anulus, ovalis, stella, asphera, velum, bifo, gemini, rima, luna, chroma, reticula). CPU mean deviation 0.0000. GPU mean deviation ≤ 0.0004, maximum ≤ 0.003. Measured on the emulator (arm64). 11 bokeh tests of the engine passed, plus the darkroom tests.
- **App:** `BokehLensTest` (7 tests, `core/media`) passed.
- **Viewfinder:** Checked on the emulator (visual check, no Vulkan error in the log). Not checked and not measured on the Pixel. The device was not connected.

### 11.4 Open

- Measuring the compute time on the Pixel (16 px lenses in the photo, viewfinder with the new shapes).
- Simple mode (§9 no. 2): bokeh still exists only in Pro mode.
- Names and trademark search (§9 no. 1).

### 11.5 Addendum (11.11.2026)

Since 11.11.2026 (docs/43) the list has 49 lenses. Penta and Sonor are now called Quinta and Lenis in the app, the ids stay. The text above is unchanged the state of wave 3.
