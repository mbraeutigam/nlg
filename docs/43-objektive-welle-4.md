# 43 – 21 More Lenses and 10 Fantasy Bokehs (Plan and State)

Plan and implementation of 11.11.2026 (state of the implementation: §11).

**Note on the version:** After the first draft, the user made decisions on 11.11.2026 (§9). The ten fantasy bokehs go in the group Kreativ (creative). The debug and release builds use the same lens list: **49 lenses in five groups**. This text describes the final state. The changes are in §11.2.

**Occasion:** The user's request to extend the selection of 19 lenses by 21 more lenses and 10 "not quite real life" bokehs. Everything is to be freely usable commercially, nothing patented. Then implementation and tests.

**Basis:**
- docs/42: wave 3. Framework and design rules apply unchanged.
- docs/39: patent review (§14 design rules, §16 short search wave 3, §17 short search for this plan).
- docs/03: lens simulation, bokeh renderer.
- docs/06: names.

**Note: search log and technical classification, not legal advice.** It is not a freedom-to-operate review.

## 1. Result in brief

- **21 lenses and 10 fantasy bokehs:** The selection grows from 19 to 49 lenses (18 older, 21 new, 10 fantasy bokehs), identical in debug and release. All lenses calculate with **one pupil for the whole image**.
- **Own code, no third-party license:** parametric models from textbook optics. No third-party code, no third-party model, no measurement data.
- **Ten fantasy bokehs in the group Kreativ:** ten fixed masks without a real-world model in one lens, without blades and without aberrations. "Fantasy bokehs" is only the designation of these masks. There is no group "Fantasie" in the app.
- **Short search (11.11.2026), part A (fantasy masks):** For none of the ten shapes did the search find an active independent claim that claims exactly this kernel shape as a calculated blur effect. Individual risk low, for spiral and rings low to medium (Samsung application, §8.1).
- **Short search, part B (blocks):** For polygon, saw blade, star, one-sided bright core, mirror with struts and anamorphic, the search found no claim on the block itself (§8.3). It found two critical items:
  - **SK hynix US 2024/0185397 A1** (application only): kernel per color channel and profiles by side of the focal plane. Watch, check status before the sales start (P19).
  - **Huawei US 11,943,419 B2:** concerns the existing layer renderer, not the new shapes. To P15.
- **Overarching finding:** Snap US 11,087,513 B1 concerns all shape kernels, including the 19 existing ones (P17, §8.2).
- **Honest overall statement:** For the ten fantasy shapes and the shape and profile blocks, nothing relevant was found. The risks lie with the basic method (Snap, Huawei, Samsung, Lite-On). The risks in the basic method also affect the existing set. "Nothing patented" cannot be guaranteed by a short search. P14, P15, P17 and P19 are assessed by the operator themselves.
- **Costs:** no additional passes. 16 px kernels (about 4-fold convolution) for Mobilis, Aranea, Zonula and eight of the ten fantasy bokehs, otherwise unchanged.
- **Built and checked** on 11.11.2026 (§11), also after the decisions of the user. Not checked on the Pixel.

## 2. Framework: what release-ready means

As docs/42 §2. In brief:

- **License:** own code, parametric models from textbook optics. No third-party code, no third-party model, no measurement data. `dataStatus: estimate`.
- **Design rules** from docs/39 §14 and docs/03 §4.0 apply unchanged (depth layers, shape fixed from the preset, no light source detection, no highlight boosting, no camera-lens profiles).
- **Focal length in the name** is only a character designation. The calculation is with 50 mm.
- **Names** are working titles, and the trademark search is pending (docs/06 §4). Penta and Sonor are called Quinta and Lenis in the app since 11.11.2026 (§7, docs/06 §3). The choice of names avoided these names because they resemble lens brands or rejected names from docs/06 §3: Hexa, Nocta, Vario, Quadra, Spectra, Obliqua, Linea, Latera.
- **Models** are noted descriptively from general expertise. Years were not looked up.
- **One pupil for the whole image.** Only these four kinds are allowed:

| Kind | What is changed | Comparison |
|---|---|---|
| (a) | a different pupil shape, the same everywhere | like the blade count today |
| (b) | a different profile of the disc | like the switch from Klar (clear) to Seifenblase (soap bubble) |
| (c) | a separate kernel per color channel | like the longitudinal chromatic aberration |
| (d) | a shift of the focal plane per image location | Fascia and Bifo (strip diopter and split lens) |

## 3. The 21 lenses

Models are descriptive only and internal only. Risk according to the search: docs/39 §17 (summary: §8).

### 3.1 Klassisch (classic) (9)

| No. | Name (working title) | Model (internal) | Look | Values | New block | Kind |
|---|---|---|---|---|---|---|
| 1 | Favus 50/1.8 | SLR standard lenses with six straight blades | stopped down: hexagons with a slightly bright edge | blades 6, roundness 0, ring 0.12, spherical −0.1, lca 50, openF 1.4 | preset only | (a) |
| 2 | Septima 85/1.8 | modern portrait lenses with seven rounded blades | soft heptagons, calm background | blades 7, roundness 0.5, soft 0.05, spherical −0.3, lca 25, openF 1.4 | preset only | (a) |
| 3 | Trigon 45/2.8 | simple cameras with a three-blade aperture | triangles with the tip pointing up | blades 3, roundness 0.15, rotationDeg −30, ring 0.1, lca 70, openF 1.4 | `rotationDeg` in app and viewfinder (lab and engine already supported it) | (a) |
| 4 | Rhombus 38/2.8 | viewfinder cameras with a two-blade aperture | rhombuses at every aperture | blades 4, roundness 0.1, rotationDeg 45, ring 0.2, soft 0.05, spherical 0.2, lca 90 | `rotationDeg` | (a) |
| 5 | Serra 55/1.2 | fast standard lenses whose blades overlap in steps | circular saw blades | blades 6, roundness 0.3, bladeSkew 0.28, ring 0.1, spherical −0.2, lca 60, openF 1.4 | new `bladeSkew` | (a) |
| 6 | Purpura 200/4 | long telephoto lenses without special glass | strong color fringes in front of and behind the focus | blades 8, roundness 0.6, ring 0.05, spherical −0.1, lca 220 | preset only | (c) |
| 7 | Vesper 50/1 | ultra-fast lenses | soft, bright edges in the background, color fringes | soft 0.2, spherical 0.35, lca 150 | preset only | (b)(c) |
| 8 | Mobilis 35–70/3.5 | standard zooms | busy discs with an edge and fine rings | blades 7, roundness 0.4, ring 0.3, spherical 0.15, lca 50, onion 0.12 / 6 rings, 16 px kernel | preset only | (b) |
| 9 | Tinctura 85/1.4 | fast lenses with spherochromatism | colored disc edges, warm behind the focus, cool in front | ring 0.15, spherical −0.15, lca 30, sphericalChroma 0.4 | new `sphericalChroma` | (c) |

### 3.2 Weich (soft) (5)

| No. | Name (working title) | Model (internal) | Look | Values | New block | Kind |
|---|---|---|---|---|---|---|
| 10 | Nimbus 90/2.8 | soft-focus portrait lenses with strong spherical aberration | bright core with a wide halo | soft 0.35, spherical −0.3, lca 60, coreAmount 3 | new `coreAmount` | (b) |
| 11 | Bulla 100/2.8 | triplet projection lenses | thin, sharp soap-bubble ring | ring 0.75, ringPower 14, spherical 0.2, lca 20 | new `ringPower` | (b) |
| 12 | Duplex 28/2.8 | wide-angle with double-line bokeh | bright edge in front of and behind the focus | blades 6, roundness 0.6, ring 0.55, lca 40 | preset only | (b) |
| 13 | Pupilla 135/2 | lenses with zonal spherical aberration | discs with a bright point in the middle and a bright edge | ring 0.45, lca 30, coreAmount 2.5 | preset only (uses `coreAmount`) | (b) |
| 14 | Orbis 85/2 | soft-focus attachment with concentric rings | soft discs with a few wide rings | soft 0.3, lca 20, onion 0.45 / 3 rings | preset only | (b) |

### 3.3 Form (shape) (6)

| No. | Name (working title) | Model (internal) | Look | Values | New block | Kind |
|---|---|---|---|---|---|---|
| 15 | Aranea 200/5 | mirror systems with secondary-mirror struts | rings with four dark spokes | mask `spider` (central obstruction 0.35, 4 struts, width 0.1), 16 px kernel | new mask `spider` | (a) |
| 16 | Oblonga 50 A | anamorphic cinema lenses, 2x | narrow, tall ovals | squeeze 2.0, soft 0.05, spherical −0.2, lca 60 | preset only | (a) |
| 17 | Zonula 400/4 | telephoto lenses with a diffractive or stepped lens | many fine rings | ring 0.2, lca 5, onion 0.45 / 10 rings, 16 px kernel | preset only | (b) |
| 18 | Devia 50/2 | decentered lens element | discs brighter on one side, mirrored in front of the focus | ring 0.1, spherical −0.1, lca 40, skew 0.85, skewAngleDeg 35 | new `skew`, `skewAngleDeg` | (b) |
| 19 | Tricorn 45/3.5 | central shutter that is also the aperture | three-pointed stars | blades 3, bladeCurvature −0.6, rotationDeg −30, spherical −0.1, lca 40, openF 1.4 | `rotationDeg` | (a) |
| 20 | Rotula 58/1.4 | fast standard lenses whose curved blades overlap in steps | stopped down: twisted five-pointed stars, fully open (f/1.4) round | blades 5, roundness 0, bladeCurvature −0.35, bladeSkew 0.3, ring 0.05, spherical −0.15, lca 50, openF 1.4 | preset only | (a) |

### 3.4 Schärfeebene (focal plane) (1)

| No. | Name (working title) | Model (internal) | Look | Values | New block | Kind |
|---|---|---|---|---|---|---|
| 21 | Fascia 50/2 | Strip diopter from cinema | one band in the image is in focus closer | like Bifo (9 blades, 0.35 dpt), splitBand 0.3, splitWidth 0.12 | new `splitBand` | (d) |

### 3.5 Notes on individual lenses

- **Fascia:** The band is symmetric around the dividing line. `splitBand` is its half width. At 0, the image half applies as with Bifo.
- **Devia:** The profile is multiplied by 1 + s · position in the pupil along the direction, limited to 0 from below. In front of the focal plane it is mirrored.
- **Purpura, Tinctura, Vesper:** The color fringe comes from the kernel per color channel, not from post-processing.
- **Tricorn, Rotula:** Points through negative blade rounding (star), like Stella from docs/42. Rotula is fully open and round at f/1.4.
- **Pupilla:** The bright point in the middle comes from `coreAmount`, the bright edge from `ring`.

## 4. The ten fantasy bokehs

In the group Kreativ. "Fantasy bokehs" designates these ten masks, not a group of the app. They are fixed masks without a real-world model in one lens, no blades, no aberrations. Kind (a), for Trichroma and Iris (c).

| No. | Name | Mask and values | Look | Kernel |
|---|---|---|---|---|
| F1 | Trichroma | `trichroma`: three holes, radius 0.45, at distance 0.5, offset by 120°, one per color channel, red at the top | Out-of-focus areas split into a red, a green and a blue image, sharp areas stay color-neutral | 8 px |
| F2 | Iris | `chromarings`: blue inside up to 0.58, green in between, red outside from 0.82, overlap 0.1 | Rainbow discs | 8 px |
| F3 | Cochlea | `spiral`: 2.5 turns, open share 0.45, 1 arm | Spirals | 16 px |
| F4 | Turbina | `spiral`: 0.5 turns, open share 0.5, 6 arms | Pinwheel with six curved blades | 16 px |
| F5 | Tessella | `checker`: 6 fields across the diameter | Checkerboard | 16 px |
| F6 | Cyclos | `rings`: 4 rings, open share 0.5 | Target | 16 px |
| F7 | Crux | `spokes`: half width 0.13, 2 slits | Cross | 16 px |
| F8 | Flora | `phyllo`: 21 points, radius 0.1, golden angle | Sunflower dot pattern | 16 px |
| F9 | Tigris | `stripes`: 5 stripes, share 0.5, wave height 0.12 | wavy stripes | 16 px |
| F10 | Fractus | `carpet`: Sierpinski carpet, depth 3, half edge length 0.9, the holes are open | Square with ever smaller squares | 16 px |

- **Mirroring:** In front of the focal plane, all masks appear point-mirrored (like Luna).
- **Rule:** Shapes arise only from the pupil. No boosting of bright pixels, no light source detection, no brightness weights in the kernel (reason: §8).
- **Sharing a mask:** Pinwheel and spiral both use `spiral`, with different values.

## 5. Deliberately not included

- **Subject stencils** (heart, snowflake, star as a stencil) and shapes drawn by the user, as docs/42 §5. The engine continues to reject unknown mask names. The Kotlin test checks that there is no mask "herz/heart/snowflake/star".
- **Tilt.**
- **Lemon shape** from two overlapping circles (two-blade aperture).
- **Astigmatism and coma** (shape per image region).
- **Light streaks and star filters:** own block, own search.
- **Color-dependent kernel size** as a separate parameter: not built.
- **Own group "Fantasie":** not built, the ten masks are in the group Kreativ (§9).

## 6. Implementation

### 6.1 New parameters

The same names and meanings on three levels: parameters of `nlg.op.defocus` (lab) = fields of `BokehOptions` (engine) = keys in the adjustment JSON.

| Parameter | Meaning |
|---|---|
| `bladeSkew` (0–0.6) | The radius of each blade edge falls linearly over its sector by this share and jumps back. |
| `ringPower` (1–32, default 6 = previous profile) | Profile (1 − ring) + ring · (p + 2)/2 · ρ^p. The light quantity of the edge stays the same at every width. |
| `coreAmount` | Profile times 1 + a · exp(−ρ²/(2 · 0.25²)). |
| `skew`, `skewAngleDeg` | Profile times 1 + s · position in the pupil along the direction, limited to 0 from below. Mirrored in front of the focal plane. |
| `sphericalChroma` | Surcharge to the spherical aberration for red, opposite for blue, green unchanged. |
| `splitBand` | half width of the near band around the dividing line. 0 = image half as with Bifo. |
| `maskC` | third number of the mask. |

- **Ten new masks** in `BokehMask`, after the eight old ones: spider, trichroma, chromarings, spiral, checker, rings, spokes, phyllo, stripes, carpet. 18 in total.
- **Range extended in the lab:** `maskB` up to 32.
- **Defaults:** The defaults of all new values leave the 19 older lenses calculating unchanged.

### 6.2 Engine, GPU, viewfinder

- **GPU path of the photo:** unchanged. The kernels come as before from `bokeh_kernel`, per channel.
- **Viewfinder:** `nlg_viewfinder_set_bokeh` now takes 32 values. The new ones are appended, positions 0 to 23 are unchanged.
- **Shader** `vfbokeh_common.glsl`: Only the band of the strip diopter (`p.row1.w`) sits in a previously free position of the push constants. No new passes.

### 6.3 Kernel resolution and costs

- 16 px kernels (about 4-fold convolution) for Mobilis, Aranea, Zonula and eight of the ten fantasy bokehs. Otherwise unchanged.
- **In the viewfinder** (kernel at most 4 px), these appear simplified: Mobilis, Orbis, Aranea, Zonula, Cochlea, Turbina, Tessella, Cyclos, Flora, Tigris, Fractus (plus, as before, Velum, Asphera, Reticula). The selection sheet contains the note.

### 6.4 Order of work

- Lab first (reference), then engine CPU, GPU, viewfinder, app, as in docs/42 §6.4.

## 7. App and groups

`BokehLens` has **49 lenses** in five groups, identical in debug and release.

| Group | Count | Lenses |
|---|---|---|
| Klassisch | 12 | Klar, Quinta, Lenis, Favus, Septima, Trigon, Rhombus, Serra, Purpura, Vesper, Mobilis, Tinctura |
| Weich | 10 | Weich, Seifenblase, Satin, Velum, Monokel, Nimbus, Bulla, Duplex, Pupilla, Orbis |
| Form | 10 | Anulus, Ovalis, Stella, Asphera, Aranea, Oblonga, Zonula, Devia, Tricorn, Rotula |
| Schärfeebene | 2 | Bifo, Fascia |
| Kreativ | 15 | Gemini, Rima, Luna, Chroma, Reticula (five older ones) and the ten fantasy bokehs Trichroma, Iris, Cochlea, Turbina, Tessella, Cyclos, Crux, Flora, Tigris, Fractus |

- Total: 12 + 10 + 10 + 2 + 15 = 49 (18 older, 21 new, 10 fantasy bokehs). The group `BokehGroup.FANTASY` and the text `darkroom_bokeh_group_fantasy` no longer exist.
- Tiles with kernel image, hint texts in German and English: `darkroom_bokeh_<id>`, `_hint`.
- **Display names:** "Penta" and "Sonor" are called "Quinta" and "Lenis" since 11.11.2026. Reason: "Sonor" sounds like a lens name on our own blocklist, and "Penta" is the beginning of the name of a camera manufacturer (both an assessment without search). The ids `penta` and `sonor` (app) as well as `nlg.lens.penta50` and `nlg.lens.sonor50` (lab) stay per docs/06 §2, so that recipes remain valid. Quinta and Lenis are working titles without a trademark search.
- **Fascia** has the same controls in the darkroom as Bifo (direction, position of the dividing line). In the viewfinder the default applies (vertical band in the image center).
- **Lab:** 31 new presets in `lab/presets/lens`: favus50, septima85, trigon45, rhombus38, serra55, purpura200, vesper50, mobilis35, tinctura85, nimbus90, bulla100, duplex28, ocellus135, orbis85, aranea200, oblonga50, zonula400, devia50, tricorn45, rotula58, fascia50, trichroma50, iris50, helix50, turbina50, tessella50, cyclos50, crux50, flora50, tigris50, fractus50.

## 8. Patent situation

Short search of 11.11.2026 in two parts. The full log is in docs/39 §17. All statements according to the source, not checked against the register. Search log, not legal advice.

### 8.1 Part A: fantasy masks

| Item | Finding | Consequence |
|---|---|---|
| ten shapes | For none was an active independent claim found that claims exactly this kernel shape as a calculated blur effect. Individual risk low. | implementable |
| spiral and rings | low to medium because of the pending Samsung application WO 2026/029334 A1 / KR 10-2026-0017936. Claim 1 requires a luminance map of higher bit depth and luminance weights in the geometric kernel. A dependent claim names spiral and donut shape. | do not add brightness weights in the kernel, watch the application |
| color-coded apertures | Samsung US 9,872,012 (lapsed), Toshiba US 10,785,412 (active), Sony US 9,639,947 (lapsed). They concern capture and depth estimation, not rendering. | applies to Trichroma and Iris as long as only rendering is done |
| "Coded aperture" | MERL US 7,792,423 and Kodak US 8,330,852 (both lapsed), Lytro/Google US 8,749,620 (active). They concern capture, deconvolution, depth or light fields. | no relation to rendering |

### 8.2 Overarching findings

**Finding 1: Snap US 11,087,513 B1 (new, concerns all shape kernels, including the 19 existing ones).**
- Filed 2018, according to Google Patents active until 2039, USA only.
- Content: mobile device with CPU and GPU. The CPU determines the subject and segments a mask. The GPU traverses, for every background pixel in parallel, an area in "custom shape". Brightness only in the dependent claim.
- Proximity according to the search medium to high.
- Distance of the app: depth layers from a depth map instead of a subject mask.
- **Proposal, new measure P17:** assess claim 1 itself against the GPU path. No subject segmentation as the basis of the blur.

**Further marginal findings:**
- Qualcomm US 12,579,619 B2 (ISP, two blur shapes on two frames): low to medium.
- TCL CN 114626992 A (pending, CN only).

**Side findings on the basic renderer, take to P15:**
- **Lite-On/NTU US 9,412,170** (active according to the source). Background and foreground blur by depth with edge handling. The claim was read only as a paraphrase.
- **Huawei US 11,943,419 B2** (26.3.2024, part B): per depth plane, a depth mask via a smoothly varying differentiable function of the distance to the plane, masked image, convolution with kernel, assemble partial images. Concerns the existing layer renderer, not the new shapes. Fact about the engine: the layers are assigned with a tent weight (piecewise linear, 1 − |position − layer|). Whether this falls under "smoothly varying differentiable function" is a matter of interpretation. The operator assesses it themselves. The engine implements the hard assignment (§11.3a). So far this is the most weighty finding on P15.

**Still valid from docs/42:** P14 (preset switching, Xiaomi US 12,136,198 B2) and P15 (layer renderer, Samsung US 11,094,041 B2, now extended by Huawei and Lite-On). The test `bokeh_lens_change_reuses_nothing` applies to all 49 lenses.

### 8.3 Part B: lens blocks

Polygons, profiles, spherochromatism, struts, anamorphic, strip diopter. For the blocks polygon/saw blade/star, one-sided bright core, mirror with struts and anamorphic, no claim on the block itself was found.

| No. | Block | Risk | Most important finding | Consequence for the build |
|---|---|---|---|---|
| 1 | Polygon, saw blade, star | low | Lucasfilm US 8,400,461 B1 (granted 19.3.2013, active according to Google, expiry expected 25.3.2028): convex polygon with integer corner coordinates, "polygon transfer function", dependent claims hexagon and rhombus | free as long as the engine convolves the kernel as a raster image (built this way). Saw blade and star are not convex |
| 2 | Radial profile (ring, bright core, double lines) | medium (application only) | SK hynix US 2024/0185397 A1 (priority 1.12.2022): kernel shape from distance or color information. Leica US 12,639,867 dependent claim 15 (PSF as radial profile) | built. Watch (P19) |
| 3 | one-sided bright core | low | only Apple US 11,120,528 (known) | no new consequence |
| 4 | Spherochromatism, longitudinal chromatic aberration | medium, high on grant | SK hynix: dependent claims 3 to 5 (kernel per color), independent claims 11 and 16 (distance sensor plus color information) | Tinctura stays in the release. Check the status of US 18/301,084 and the KR counterpart before the sales start (P19). Equally affects the existing longitudinal chromatic aberration and Chroma |
| 5 | Mirror lens with struts | low | 0 hits | free according to the search |
| 6 | Anamorphic 2x | low | only optics hardware. Lytro US 9,858,649 dependent claim 8 ("noncircular blur shape", lapsed according to docs/39 §16.4) | free according to the search |
| 8 | Strip diopter | low to medium | Lytro US 9,858,649 (lapsed), Adobe US 12,586,163 (change depth values of selected image parts, fused/layered depth map) | Fascia stays. Do not implement the band as a brush depth correction over a fused depth map. Watch the Samsung continuation US 2026/0278740 A1 |

**The two critical findings and what follows from them:**
- **SK hynix US 2024/0185397 A1** (application only, already listed as "watch" in docs/39 §16.2). Concerns different kernels per color channel (Tinctura and equally the existing longitudinal chromatic aberration and Chroma) and profiles that depend on the side of the focal plane. Tinctura stays in the release. Proposal P19: watch the application and check the status before the sales start.
- **Huawei US 11,943,419 B2:** see §8.2, to P15.

**Further findings from part B:**
- **Leica US 12,639,867 B2:** proximity medium for the preset concept. Claim 1 requires the profile of a full-frame camera-lens combination and quantization to PSF indices. The app uses no profiles of specific camera-lens combinations and no PSF tables (the design rule stays).
- **Lucasfilm US 8,400,461:** low as long as kernels are convolved as a raster image (this is the case).
- Further documents read that are not relevant and hits only seen: docs/39 §17.5 and §17.6.

### 8.4 Limits of the search

- Only Google Patents and web search. In part B, Google Patents blocked after about ten queries (HTTP 503), and Espacenet and other services returned 403. In part B only US claims were read systematically.
- EP and KR families of Samsung, Leica, Huawei and SK hynix not checked.
- Mostly only claim 1 read.
- CN, JP and KR only machine-translated.
- Legal status not checked against the register.
- Continuation and unpublished applications not covered.
- A negative search does not prove freedom to operate.

## 9. Decisions and open points

### Decisions (user, 11.11.2026)

After the first state of this text, the user made decisions. The decisions from docs/42 §9 continue to apply (focal length only a character designation, 50 mm).

| No. | Question | Decision |
|---|---|---|
| 2 | Group "Fantasie" or under "Kreativ"? | The ten fantasy bokehs are in the group Kreativ. The group "Fantasie" no longer exists. |
| 3 | Commit of the state | The user commits themselves. |
| 5 | Display names Penta and Sonor | Replaced by Quinta and Lenis (reasons in §7). Ids stay (docs/06 §2). Working titles without a trademark search. |

The determinations during implementation are in §11.2.

### Open

| No. | Question | Proposal |
|---|---|---|
| 1 | Names (working titles) and trademark search | Trademark search according to docs/06 §4 before the sales start |
| 2 | Subject stencils wanted? | Decision of the user. Then own patent review |
| 3 | Simple mode | Bokeh still exists only in Pro mode |
| 4 | **P17:** assess Snap US 11,087,513 B1 against the GPU path yourself (§8.2) | no subject segmentation as the basis of the blur |
| 5 | **P18:** removed (29.11.2026) | |
| 6 | **P19:** SK hynix US 2024/0185397 A1 (US 18/301,084, KR counterpart) | watch, check status before the sales start |

## 10. Tests

| Test | Checks | Where |
|---|---|---|
| Profiles and masks against the specification (17 tests on blocks and masks) | new blocks, ten new masks | Lab |
| 31 presets valid, kernels per channel and side normalized | all new presets | Lab |
| Count test | number of presets | Lab |
| Run of a fantasy mask through the whole chain | Fantasy | Lab |
| `bokeh_wave4_profiles`, `bokeh_spherochromatism_differs_per_channel`, `bokeh_strip_diopter_has_a_near_band`, `bokeh_wave4_masks`, `bokeh_parse_reads_wave4_values` | profiles, spherochromatism, strip diopter, masks, reading in the values | Engine |
| Comparison engine against lab (`bokeh_matches_lab`, 34 cases) | all new kernels | `engine/tests/test_bokeh.cpp` |
| `bokeh_lens_change_reuses_nothing` (P14) and `bokeh_options_compare_every_field` (extended by the new fields) | preset switching without intermediate results, complete comparison | Engine |
| `BokehLensTest` (10 tests) | lens list and groups, no subject mask | Kotlin (`core/media`) |

Only the affected device tests run, no full suite.

## 11. State of the implementation (11.11.2026)

All 21 lenses and all 10 fantasy bokehs were built and checked on 11.11.2026 (31 new presets). In debug and release there are 49 lenses in five groups. Not checked on the Pixel. The state applies after the decisions of the user (§9).

### 11.1 What is built

**Lab** (`lab/nlglab/plugins/optics_bokeh.py`, `lab/presets/lens/*.yaml`, `lab/tests/test_bokeh.py`, `lab/tools/make_bokeh_ref.py`):
- New parameters and ten new masks (§6.1), ranges extended.
- 31 new presets (§7). `penta50` and `sonor50` keep their ids.

**Engine** (`engine/src/develop/bokeh.{h,cpp}`, `engine/include/nlg/nlg.h`, `engine/src/core/viewfinder_api.cpp`, `engine/tests/test_bokeh.cpp`):
- `BokehOptions` with the new fields. The comparison over all fields is extended.
- Ten new masks in `BokehMask`, 18 in total.
- GPU path of the photo unchanged.

**Viewfinder** (`engine/src/film/view_bokeh.{h,cpp}`, `engine/shaders/vfbokeh_common.glsl`, `core/engine/.../Viewfinder.kt`):
- `nlg_viewfinder_set_bokeh` with 32 values, band of the strip diopter in the shader.

**App** (`core/media/.../Bokeh.kt`, `feature/darkroom/.../BokehLensPicker.kt`, `strings.xml` in `values` and `values-de`):
- 49 lenses in five groups, the fantasy bokehs in the group Kreativ, tiles and texts (§7). Display names Quinta and Lenis instead of Penta and Sonor.

### 11.2 Determinations during implementation

Made by the agent, changeable by the user:
- **Aperture** stays selectable for all lenses.
- **Open aperture:** Favus, Septima, Trigon, Serra and Tricorn are fully open and round only at f/1.4. Rhombus has the rhombus shape at every aperture.
- **Shared mask:** Pinwheel (Turbina) and spiral (Cochlea) share the mask `spiral`.
- **No glow** coupled to Nimbus or Orbis.
- **Fascia:** The text "Nah scharf: links" (near in focus: left) of the split lens controls fits only roughly, because the band is symmetric.
- **Changes after the decisions of the user (§9):**
  - The ten fantasy bokehs moved to the group Kreativ, `BokehGroup.FANTASY` removed.
- **Change after the decision on the display names (§9 no. 5):**
  - Display names Quinta and Lenis instead of Penta and Sonor (§7).
- **No new device UI test.**

### 11.3 Tests and measured values

- **Lab:** 98 tests in `lab/tests/test_bokeh.py` and 107 tests on presets, packs and schema passed (final state 11.11.2026).
- **Engine** (emulator, arm64): 16 bokeh tests passed. `bokeh_matches_lab` with 34 cases: CPU mean deviation 0.0000, GPU mean deviation ≤ 0.0004, maximum 0.003. Two darkroom tests passed.
- **P14:** `bokeh_lens_change_reuses_nothing` and `bokeh_options_compare_every_field` passed.
- **App:** `BokehLensTest` 10 tests passed.
- **APKs:** Release and debug APK built.
- **Emulator by hand:** Viewfinder with Cochlea without errors in the log.
- **Not checked:** Pixel, compute time, the darkroom by hand with a photo.

### 11.3a Addendum: hard layer assignment (11.11.2026)

- **Occasion:** The user's family research on the Huawei finding (docs/39 §17.6): EP 3931795 B1 is granted (26.11.2025). Claim 1 requires a smoothly varying differentiable function of the distance to the plane. Samsung and Lite-On have no EP/DE.
- **Implementation (decision of the user):** The assignment of pixels to the depth layers is hard everywhere. A pixel belongs entirely to the layer closest to its position (share 1) and to all others not at all (0). Places: lab `layer_mask`, engine CPU `alpha_at`, GPU `alpha_at`, viewfinder `layer_weight` and `sharp_weight`. This is a technical reading, with no certainty. Intermediate values at the mask edge come from downscaling and upscaling the layer.
- **Viewfinder:** 9 instead of 5 layers (`kSideLayers` 2 → 4), because the hard assignment with 5 layers produced a visible edge. This means about twice as many layer passes in compute time.
  - Measured on the Pixel 11 Pro (11.11.2026, debug build a7a70b7, interior under artificial light about 2800 K, film Kino Tag 200, lens Klar, f/2).
  - Without bokeh: 30 fps, mean 6.8 ms per frame, max 14.8 ms.
  - With bokeh and 9 layers: 30 fps after interaction, mean 20.5 ms per frame, max 30.7 ms, 1 frame in 5 s above 30 ms. Of this, 13.6–16.3 ms are bokeh pre-passes on the GPU.
  - The budget at 30 fps is 33 ms, and the margin is tight.
  - The depth map (518×518) needs 0.75–0.9 s and runs alongside.
  - After 10 s without interaction, the viewfinder runs as intended at 15 fps (docs/07 §9).
- **Photo:** 16 layers stay. Hard and soft look almost the same at 16 layers (mean deviation 0.053). 32 and 48 layers worsen the image.
- **Tests:** Lab 99 tests in `test_bokeh.py` passed (new: `test_layers_are_assigned_hard_without_a_soft_transition`). Engine (emulator, arm64): 16 bokeh tests against the newly generated lab reference (34 cases, no deviation from 0.02) and 2 darkroom tests passed. Debug and release APK built. Viewfinder on the emulator with Klar without errors in the log, transitions checked visually.

### 11.4 Open

- Measurement on the Pixel.
- Names and trademark search (§9 no. 1).
- Validation states of EP 3931795 B1 (can be looked up in the register yourself, docs/39 §17.6).
- Trademark search also for Quinta and Lenis (docs/06 §4).
- **P19:** watch SK hynix, check status before the sales start.
- Decision of the user on whether subject stencils are wanted (then own review).
- Simple mode still without bokeh.
