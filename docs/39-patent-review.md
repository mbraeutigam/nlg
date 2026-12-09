# 39 – Patent Review of the Rendering Methods

As of 9.11.2026. Measure C9 from docs/36 §9. First examined were Hullin flares (K7) and the grain model, then film simulation, halation, bokeh and sharpening. A second round (P6, P7) is in §11 and §12: families outside the USA, burst merge, guided filter, dehalo, sharpening. Where §1 to §10 and §11 to §12 differ, the newer classification applies (§1).

**Note: search log, not legal advice.** It is not a freedom-to-operate review. There is no lawyer review (hobby project, decision of the user 11.11.2026). The assessments are our own. The legal status comes from Google Patents and is expressly an assumption there. We did not read the claims in the original wording in most cases. We only inferred them from the abstract and page excerpt.

## 1. Result in brief

| Method | Risk | Core |
|---|---|---|
| Hullin flares (K7) | low to medium | The Hullin application is abandoned or withdrawn. An active US patent of a co-author (Lee) covers a different method (paraxial plus pattern blending). |
| Grain model, texture bank in the pack (implementation until 9.11.2026) | **medium to high (USA only)** | An active US patent claims the blending of a grain background image whose visibility depends on the brightness. |
| Grain model, cell grain `cells-v1` (since 9.11.2026, untested on the device) | low | No grain background image, no blending. The density arises from grains counted at the location. We read the Boolean-model patent US 12,705,810 (Northwestern University, 2026) in the wording. The features "constant regions in the photo", "second-order statistics" and "synthesis as correlated noise" are missing (§11.5). Rule P10. |
| Film simulation: raw → spectrum → film output | low to medium (USA and Japan) | We read the claim. The core feature does not apply to NLG. It calculates the conversion from the comparison of a digital capture with a reversal film capture of the same subject. The patent has a counterpart in Japan (JP 6264288) and there a divisional application with unknown claims. Rule for the future: docs/40 §3a. |
| Lenses: bokeh from depth map (K6), flares (K7) | medium (no longer USA only) | Several active US patents on depth map blur. One on lens simulation by PSF table is close to our PSF atlas. New: an optics manufacturer family on image synthesis with lens data (DE/JP/KR/CN, EP application), a patent on ray tracing with vignetting (US/KR) and a profile patent for camera-lens combinations (US 11,893,668). The EP application 4068745 is documented as withdrawn since 10.11.2026. We must review the claims before we build K6/K7 (P11). |
| Sharpening with halo protection (lab, not shipped) | **high if taken over into the app this way (USA only)** | US 7,809,208 (active until about 2029) claims limiting the sharpened image to window min/max. The lab `sharpen` does exactly that. For the app, rule P9 applies (§12.5). |
| Dehalo of the dynamic range mapping (lab) | low to medium | Limiting to min/max concerns the tone value adjustment, not sharpening (§12.5). |
| Burst merge, exposure bracketing, guided filter, exposure fusion (§12) | low | No Wiener filter, no feature points, no reliability weights. Not secured (search gaps). |
| Denoising (rule 5a/5b/5c, four or at night for color seven stages) | low | Wavelet thresholds with à-trous stages. The night denoising of the color (rule 5c) was removed on 13.11.2026. It has been active again since 15.11.2026, with k = 8, upper limit 6 and seven stages. We comply with the rules R1 to R6 in §19.5 (P21). |
| Halation, density model, tone values | low | Nothing relevant found or only expired old patents. |
| Colored bloom/glow (§21) | low | No claim found, prior art from 1995. Rule P23 |

The findings of the first round with risk from "medium" are US patents without found parallels in EP/DE (§11.3). Exceptions: the lens topic (K6/K7, see above) and the film simulation patent with a family in Japan. Decision of the user of 9.11.2026: The app avoids the patents found ("switch to patent-free"). It does not exclude the US distribution. We switched the grain (§5.3, P4). The same applies to K6 and K7 as soon as we build them (§4.3, §7.3). Before that, we must read the claims of the new findings (P11). For sharpening rule P9 applies, for grain rule P10. Caveat: Espacenet and DEPATISnet were not retrievable in the second round either, see §2 and §11.2.

## 2. Method and limits

| Item | Procedure |
|---|---|
| Sources | Web search (US search index only), Google Patents (page excerpts), paper pages of the authors |
| Not queried | Espacenet and DEPATISnet directly (not retrievable in the second round either, §11.2), JPO, CNIPA, patent class search (CPC), citation networks |
| Search terms | Titles, inventor and holder names, keywords per method |
| Status | from Google Patents ("Active", "Expired", "Abandoned"). According to the page this is not a legal statement. Payments of annual fees are not officially checked. |
| Claims | mostly not read in the wording. We read in the wording: US 9,609,235 (part), US 12,705,810 (USPTO scan) and US 7,809,208 (almost completely). The proximity assessment is based on title, abstract and description of the invention. |
| Completeness | A negative search ("nothing found") does not prove that there is no patent. Patent families in Asia are hardly covered. |
| Term | Rule of thumb 20 years from filing. The expiry dates given in Google are estimates with extensions. |

## 3. State of our own implementation

Source: docs/02, 03, 10, 11, 20, 35 and code (`engine/`, `lab/nlglab/`).

| Method | Implementation today | Planned |
|---|---|---|
| Grain | **Cell grain `cells-v1` (since 9.11.2026, untested on the device):** The density of each pixel arises from counted developed grains (Poisson process with clumps, probability p = D/Dmax per sublayer, mass per grain, clouds as Gaussian mean over neighboring cells). The randomness comes from a counter-based hash per cell, layer and image. No grain image, no texture (`engine/shaders/film_common.glsl`, lab mirror `lab/nlglab/grain_cells.py`). Until 9.11.2026: grain bank texture (256 × 256 texels, 4 µm, mip levels). The shader read it with a random offset and scaled it by σ(density) (docs/20). | Reference campaign for mass and clumping (docs/40) |
| Film simulation | Raw → spectrum (Jakob/Hanika upsampling) → layer exposure → density (datasheet curves) → dyes → output. Chain of plugins, with baked LUTs (docs/02) | Reference measurements |
| Halation | two Gaussian kernels, red stronger (`modules/halation/prepass/halation_blur.frag`, `modules/halation/prepass/halation.cpp`) | Ring shape from night captures |
| Flares, ghosts | not present | K7 after Hullin 2011 (docs/35) |
| Bokeh | Scene optics in the viewfinder (glow, diffusion). Renderer with depth not present | K6: PSF atlas from lab ray tracing, eigen-PSF decomposition (docs/03 §4) |
| Sharpening, dehalo, dynamic range | Lab: exposure fusion, local Laplacian filter, guided filter (`lab/nlglab/tone.py`). Denoising and multi-frame merge in the engine (`engine/src/develop`) | Dehalo, sharpening according to docs/10 (sharpening: rule P9, §12.5) |

## 4. Hullin flares (K7)

### 4.1 Findings

| No. | Title | Holder | Filing | Status | Countries | Link |
|---|---|---|---|---|---|---|
| US 2014/0210844 A1 (US application 14/114,747) | Method and system for real-time lens flare rendering | Saarland University, Max Planck Society (inventors Hullin, Lee, Seidel, Eisemann) | 29.4.2011 | **abandoned** (3.2.2016, no response to office action). No patent granted. | US, EP, WO | https://patents.google.com/patent/US20140210844A1/en |
| EP 2702565 A1 | same title | same | 29.4.2011 | **withdrawn** | EP | https://patents.google.com/patent/EP2702565A1/en |
| WO 2012/146303 A1 | same title | same | PCT/EP2011/056850 | Application, no national phase beyond US/EP found | WO | https://patents.google.com/patent/WO2012146303A1/en |
| US 9,595,132 B2 | Methods and apparatuses of lens flare rendering using linear paraxial approximation, and methods and apparatuses of lens flare rendering based on blending | Sungkyunkwan University (inventor Lee) | 18.6.2014, priority KR 10.9.2013 | Google: "Expired – Fee Related" | US, KR (priority) | https://patents.google.com/patent/US9595132B2/en |
| US 10,074,195 B2 (division of 9,595,132) | same title | Sungkyunkwan University | 23.1.2017 (priority 2013) | **active**, granted 11.9.2018, expiry per Google approx. 18.6.2034 | US | https://patents.google.com/patent/US10074195B2/en |
| US 10,713,836 B2 | Simulating lenses | Microsoft | 25.6.2018 | active, expiry approx. 25.6.2038 | US, WO | https://patents.google.com/patent/US10713836B2/en |

Not found: patents on *Polynomial Optics* (Hullin, Hanika, Heidrich 2012), on its follow-up works (Hanika/Dachsbacher 2014, Schrade et al. 2016, Bodonyi et al. 2024) and from NVIDIA, an image editing manufacturer or the animation studio that uses the method in productions. The project page on Hullin 2011 says "patent pending" (state of the page). The application is dead by now. Individual hits (Google "Cited by") concern hardware (lens attachments) and image correction, not rendering.

### 4.2 Proximity to our own implementation

| Patent | Proximity | Reasoning |
|---|---|---|
| Hullin family | low | Abandoned or withdrawn, no protection exists. As soon as no patent exists, anyone can rebuild the method (ray paths with two reflections, ray grid, interpolation) freely as knowledge from the publication. |
| US 10,074,195 (Sungkyunkwan) | low to medium | Described: linear paraxial approximation via matrices, sprites from the projected positions, blending of prerecorded nonlinear ghost patterns by ray angle. We plan K7 differently (ray tracing in the lab, eigen-PSF/atlas). We have not checked the breadth of the claims. |
| US 10,713,836 (Microsoft) | medium | Ray tracing generates a lookup table from the PSF of a lens, which later acts on new images without renewed ray tracing. This resembles the PSF atlas (docs/03 §4, K6/K7). Applies to K6 more precisely (§7). |

### 4.3 Recommendation

1. Implement K7 after the Hullin method. No known obstacle from the Hullin family.
2. **Do not** rebuild the combination of paraxial matrices, sprite placement and blending of prerecorded nonlinear patterns (circumvention).
3. Before starting K7: read the claims of US 10,074,195 and US 10,713,836 yourself and assess the proximity to the planned implementation yourself. **Done on 8.12.2026, see §4.4.**
4. Claim nothing about patents in the entry in "Über NLG".

### 4.4 Claim check of 8.12.2026

The independent claims of both patents were read in their wording on Google Patents on 8.12.2026 (US 10,074,195 B2: claims 1, 11, 18; US 10,713,836 B2: claims 1, 9, 17). This is a technical comparison with the modules `lens_ghosts` and `anamorphic` (docs/47), not legal advice. It is our own assessment.

| Patent | Proximity | Reasoning |
|---|---|---|
| US 10,074,195 (Sungkyunkwan; on 8.12.2026 Google Patents shows the status "Expired - Fee Related", anticipated expiration was 18.6.2034; the tables above still give the earlier state "active") | low | Claims 1 and 18 need a non-linear ghost pattern that is generated in advance over the incident angle of the ray (ghost detected from the reflections of a lens system), stored in a look-up table and combined with a linear pattern. Claim 18 adds a second pattern from camera pictures or video. Claim 11 needs a look-up table with a pattern from simulation and a pattern from camera capture. `lens_ghosts` has none of these: no look-up table, no pattern over the incident angle, no ghost detection from a lens system, no camera-captured patterns. It uses five fixed magnifications on the scene image. The tint comes from the thin-film reflectance at normal incidence. |
| US 10,713,836 (Microsoft, status active, expiry approx. 25.6.2038) | low (none) | Every independent claim needs a PSF of the lenses, ray tracing of a raster image (claim 17: of a pinhole image made from it) and a look-up table of the contributions of input pixels to output pixels, applied to later images. None of the new modules (`lens_ghosts`, `anamorphic`, `haze`, `motion_blur`, `zoom_burst`, `prism` and the others) has a PSF, ray tracing or such a table. |

`anamorphic` is a horizontal exponential kernel sampled at quantile positions. It has no look-up table, no ray tracing, no PSF and no light source detection.

Rule for later changes: `lens_ghosts` and `anamorphic` get no pre-computed angle-dependent ghost patterns in a table, no camera-captured flare patterns, no PSF ray tracing into a look-up table and no detection of light sources (US 8,824,821). Any such extension needs a new check of the claims.

## 5. Grain model

### 5.1 Findings

| No. | Title | Holder | Filing | Status | Countries | Link |
|---|---|---|---|---|---|---|
| US 8,885,953 B2 | Grain effect | Apple | 1.9.2012 | **active**, fees paid up to year 8, expiry per Google approx. 1.1.2033 | US only | https://patents.google.com/patent/US8885953 |
| US 9,438,821 B1 and US 9,692,987 B2 | Method for applying multi-layered film grain and texture mapping to a digital video image | Individual (Parker) | Priority 11.4.2014, filed 10.4.2015 or 30.8.2016 | active, expiry approx. 10.4.2035 | US only | https://patents.google.com/patent/US9438821B1/en |
| US 11,240,521 B2 | Method for image processing and apparatus for implementing the same | Ateme | 4.5.2021 (priority EP 4.5.2020) | active, expiry approx. 4.5.2041 | US | https://patents.google.com/patent/US11240521B2 |
| US 2024/0179330 A1 (granted as US 12,452,441 B2) | Metadata signaling and conversion for film grain encoding | Dolby | 31.3.2022 (priority 2.4.2021) | active | US | https://patents.google.com/patent/US20240179330A1/en |
| US 12,705,810 B2 | Real time film grain rendering and parameter estimation | Northwestern University | 18.3.2024 (provisional 16.3.2023) | **active**, granted 11.8.2026, term extension 143 days | US only found | https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/12705810 |
| US 8,238,613 B2 | Technique for bit-accurate film grain simulation | Thomson Licensing (now InterDigital) | 12.10.2004 | **expired** (Google: 2026) | US, EP, JP, KR, CN etc. | https://patents.google.com/patent/US8238613B2 |
| US 8,447,127 B2 | Film grain simulation method | Thomson Licensing | 7.10.2005 | **expired** (approx. 2025) | US, EP, JP, KR, CN etc. | https://patents.google.com/patent/US8447127B2 |
| US 9,098,916 B2 | Bit-accurate film grain simulation method based on pre-computed transformed coefficients | Thomson Licensing | 26.10.2005 (priority 2004) | Google: "Expired – Fee Related" | 18 countries | https://patents.google.com/patent/US9098916B2 |
| US 7,945,106 B2 and further family (US 8,014,558, 8,023,567, 8,472,526) | Film grain simulation (mosaic of precomputed patterns, playback devices, low complexity) | Thomson Licensing | 2003 to 2005 | The timeframe corresponds to expired family members. We did not check the individual status. | several | https://patents.google.com/patent/US7945106 |
| US 5,641,596 A | Adjusting film grain properties in digital images | Film manufacturer (holder see link) | 5.12.1995 | **expired** (2015) | US | https://patents.google.com/patent/US5641596A |

Not found in the first round: a patent on the Boolean model of grain synthesis. The second round found US 12,705,810 B2 (Northwestern University, real-time grain and parameter estimation, granted 11.8.2026). It names the filtered Boolean model in dependent claims (§11.4, §11.5). Not found: a patent on Gaussian texture synthesis after Galerne. The IPOL paper names users (software companies) but no patents. AV1 Film Grain Synthesis (autoregressive model, Norkin/Birkbeck 2018): the AOMedia license governs the patent situation for AV1 for decoder and encoder. NLG does not implement AV1-FGS and does not encode AV1. Dolby and Ateme concern video codecs and are not relevant for still image rendering without a codec.

### 5.2 Proximity to our own implementation

| Patent | Proximity | Reasoning |
|---|---|---|
| US 8,885,953 (Apple) | until 9.11.2026 **medium to high**. After the switch to cell grain **low** | Claim (paraphrased from the Google excerpt): A subject image and a provided grain background image are blended. The grain visibility depends on the brightness. Until 9.11.2026, NLG read a grain bank (background image) and scaled it by the density (= brightness). Since the switch there is no grain background image and no blending. Each pixel counts developed grains (randomness from a hash, probability p = D/Dmax). The density arises directly from this count. A claim feature is thus missing (the provided image and the blending). The prior art (old patent of 1995 with grain strength per brightness, expired) can narrow the scope of protection additionally. USA only. No legal advice. |
| US 9,438,821 / 9,692,987 | low to medium | Claim: divide the image into brightness masks, a different grain asset per mask, then merge. NLG does not divide into masks but evaluates σ(density) and sublayers continuously. Wording of the claims not checked. USA only, video-related. |
| Thomson family | none | expired. Methods (blocks of Gaussian randomness, selection by block mean, DCT) are free after expiry but in any case not part of NLG. |
| Dolby, Ateme | low | Codec or SEI-related, not still image rendering. |
| US 12,705,810 (Northwestern University) | low | Read in the wording. The independent claims require constant image regions, second-order statistics derived from them, and synthesis as correlated, signal-dependent noise. All three features are missing in `cells-v1` (§11.5). USA only. |
| Boolean model after Newson | low | The method is public as a paper. The analytic integration in docs/11 is our own further development. The patent US 12,705,810 builds on it (citation Newson 2017) but does not affect `cells-v1`. |

### 5.3 Recommendation

1. **Implemented on 9.11.2026 (untested on the device):** Cell grain `cells-v1` generates the grain from grains counted at the location. There is no grain background image and no blending, so a feature of the Apple claim is missing. The packs without a grain bank are smaller (2.7 MB instead of ≈ 9 MB). Checking appearance and runtime on the device is pending (estimate: viewfinder ≈ 1 to 2 ms, photo at 12 MP ≈ 30 to 100 ms).
2. The earlier transition phase with a texture bank in the pack has ended. We no longer ship an old pack version with a grain bank.
3. The density dependence of the grain stays documented as physically justified (Selwyn, sublayers), not as a "brightness control for an overlay".
4. Offer no function "grain overlay with brightness mask".
5. **Design rule P10 (US 12,705,810):** Never estimate grain parameters from the user's photo (no analysis of uniform image regions). Do not generate grain as noise from variance and correlation. The grain masses continue to come from the datasheet. We calibrate them at pack export on a synthetic gray field.

## 6. Film simulation (spectral/density model), halation, density

### 6.1 Findings

| No. | Title | Holder | Filing | Status | Countries | Link |
|---|---|---|---|---|---|---|
| US 9,609,235 B2 (US 2015/0350564 A1) | Digital camera, information processing method, and computer program | Camera manufacturer (holder see link) | 3.9.2013 (priority 3.9.2012) | active, expiry approx. 3.9.2033 | US only found | https://patents.google.com/patent/US9609235 |
| EP 0587128 A1 | Method for digital processing of color negative images (target sensitivity, conversion of integral to analytical density, characteristic curve) | Photo manufacturer (not determined, application in 1993) | 1993 | expired due to age | EP | https://data.epo.org/publication-server/rest/v1.2/patents/EP0587128NWA1/document.pdf |
| US 5,920,831 A | Film digitization using dye density estimates | not determined | 1996/97 | expired due to age | US | https://patents.google.com/patent/US5920831 |

Not found: patents on halation simulation (highlight, threshold, tint red, blur). The search delivered only a patent on flash in the pupil that has nothing to do with film. Software manufacturers describe halation in articles without naming a patent. Not found: patents on spectral upsampling (Jakob/Hanika), on density curves + dye matrix as an own calculation chain. Open-source projects (SIGGRAPH poster 2025, a spectral simulator) implement similar chains. This is prior art from 2025, not a patent.

### 6.2 Proximity to our own implementation

| Patent | Proximity | Reasoning |
|---|---|---|
| US 9,609,235 (camera manufacturer), JP 6264288 | low to medium (USA and Japan) | Claim read: A digital camera converts raw color values into a logarithm, from it into density parameters and then into the output image. The conversion information must have been calculated from the hue of a digital capture and the hue of a reversal film capture **of the same subject**. NLG calculates from individual quantities of the datasheets (characteristic curves, sensitivities, dyes). There is no calibration via comparison captures of digital image and reversal film. The core feature thus does not apply. No rework needed. Rule for the future: Calculate no conversion from the comparison of a digital capture with a film capture of the same subject (docs/40 §3a, patent boundary). §11.3 and §11.5 cover the Japanese patent JP 6264288 (active, approx. 2033) and the divisional application JP 2018-074607 (claims unknown). No legal advice. |
| Old patents (1990s) | none | expired |
| Halation | low | Nothing found. The effect is physical (base, backing layer) and widely known. |

### 6.3 Recommendation

1. US 9,609,235: claim read (see §6.2), core feature does not apply. Comply with the rule from docs/40 §3a. If the sources of the conversion change, the assessment is to be reviewed again.
1. US 9,609,235: claim read (see §6.2), core feature does not apply. Comply with the rule from docs/40 §3a. If the sources of the conversion change, review the assessment again.
3. Halation: no action needed.

## 7. Bokeh, lens PSF (K6) and depth

### 7.1 Findings

| No. | Title | Holder | Filing | Status | Countries | Link |
|---|---|---|---|---|---|---|
| US 11,501,413 B2 and US 11,869,172 B2 | Kernel reshaping-powered splatting-based efficient image space lens blur | Image editing manufacturer (holder see link) | 17.11.2020 | active, expiry approx. 18.5.2041 | US only found | https://patents.google.com/patent/US11501413B2 |
| US 11,120,528 B1 | Artificial aperture adjustment for synthetic depth of field rendering | Apple | 10.9.2019 (priority 11.9.2018) | active, expiry approx. 18.11.2039 | US | https://patents.google.com/patent/US11120528 |
| US 8,824,821 B2 | Method and apparatus for performing user inspired visual effects rendering on an image | Sony | 28.3.2011 | active, expiry per Google approx. 12.5.2033 | US | https://patents.google.com/patent/US8824821 |
| US 10,713,836 B2 | Simulating lenses | Microsoft | 25.6.2018 | active, expiry approx. 25.6.2038 | US, WO | https://patents.google.com/patent/US10713836B2/en |
| US 12,412,315 and US 12,450,701 | Dual-pixel synthesis or bokeh from sensor data (kernel of fixed shape) | not determined | new | Status not checked | US | https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/12412315 |

Not found: patents on soap-bubble bokeh from spherical aberration or on longitudinal chromatic aberration in bokeh. The web search was US-heavy. We did not find a patent by Samsung or Google on the kernel shape, but we cannot rule it out either. Note: The K6 description names halo protection at depth edges (guided upsampling). Guided filter methods are papers. We did not research a patent.

### 7.2 Proximity to our own implementation

| Patent | Proximity | Reasoning |
|---|---|---|
| Image editing manufacturer (splatting) | low to medium | We plan a gather with eigen-PSF decomposition (docs/03 §4), no splatting with reshaped kernels. If K6 switched to splatting, the proximity would rise. |
| Apple (artificial aperture) | low to medium | Claimed: the user's aperture value, factor to the tuning aperture, scaling of the render parameters. NLG derives the circle of confusion from aperture and focal length of the chosen lens (docs/03 §2). Whether the "tuning" idea is decisive in the claims is open. |
| Sony | low | User-defined shape, light sources from the scene, depth map. NLG takes the shape from the lens preset (blades, vignetting), not from a user shape. |
| Microsoft (lens simulation by PSF table) | medium | The claim covers, roughly, ray tracing to form a PSF lookup table and its reuse on new images. The lab generates a PSF atlas by ray tracing, the app applies it. We must check how narrowly the claim frames "table from image". |

### 7.3 Recommendation

1. K6: Keep gather with eigen-PSF decomposition instead of splatting (circumvention of the splatting family).
2. Before K6 or K7, read US 10,713,836 and US 11,120,528 yourself against the claim.
3. The depth map as input (hardware depth or model) touches none of the patents found.
4. Second round (§11.5): Before building K6/K7, read the claims of US 11,893,668 and EP 4068745, of the optics manufacturer family (DE 10 2018 118 187 etc.) and of US 12,155,936 yourself (P11). Keep the lab ray tracing separate from the device.

## 8. Sharpening, dehalo, tone values

The second round (§12) has partly superseded this table. Decisive is the column "Proximity" here, details are in §12.

| Method | Findings | Proximity | Recommendation |
|---|---|---|---|
| Unsharp mask, deconvolution (Richardson-Lucy, Wiener) | only old patents from before 2000 (prior art), no new findings | low | none |
| **Sharpening with halo protection (clamping to local min/max)** | US 7,809,208 (Microsoft), active until approx. 2029, USA only (§12.5) | **high if we take it over into the app this way**. In the lab (`sharpen`) not shipped today | Design rule P9: no clamping to window min/max, instead unsharp mask with a guided filter base, soft limiting of the detail amplitude, attenuation at strong edges |
| Dehalo of the dynamic range mapping (smooth Δ, limit L + Δ) | the same patent concerns only sharpening (§12.5) | low to medium | Read the claims yourself (P1 to P3) |
| Exposure fusion (Mertens, Kautz, Van Reeth) | no patent of the authors. A patent of a software manufacturer on pyramid fusion is unread (§12.4) | low, not secured | read the claim before taking over into the app |
| Local Laplacian filter (Paris, Hasinoff, Kautz, Aubry et al.) | no patent found. One author works at the manufacturer of an image editor, so a patent is not ruled out | low, not secured | on use in the app (currently lab only) query in Espacenet (P12) |
| Bilateral, guided filter | Bilateral: MIT patent of 2003, computationally expired. Guided filter: no patent of the authors, a patent with reliability weights expired (§12.3) | low | give no reliability or confidence maps into the guided filter until we have checked the family EP 2851867 |
| Burst merge, exposure bracketing (engine) | Patents with Wiener filter and feature points (§12.2) | low | stay in image space, no Wiener filters, no feature points |

## 9. Action list

| No. | Step | Effort |
|---|---|---|
| P1 | Read and assess claims: US 8,885,953 (grain). After the switch (P4) with cell grain no longer relevant (§5.2). Own assessment. | small |
| P2 | Read and assess claims: US 9,609,235 (raw → spectrum → film). Claim read, core feature "comparison with reversal film capture" does not apply (§6.2). Own assessment. | small |
| P3 | Read and assess claims: US 10,074,195 and US 10,713,836 (flares, PSF table) before K7/K6. **Independent claims read on 8.12.2026 for `lens_ghosts` and `anamorphic`, proximity low (§4.4). Done for these modules; a new check is needed before any extension.** | small |
| P4 | Switch the grain path to cell grain so that there is no background image. **Implemented on 9.11.2026**, untested on the device (§5.3, docs/11 §3.1) | medium |
| P5 | Plan K6 with gather instead of splatting | small |
| P6 | Add Espacenet, DEPATISnet, CPC search. Check families in EP/JP/CN/KR per finding. **Done 9.11.2026 (with limits: Espacenet/DEPATISnet not retrievable)**, result in §11. Rest in P12. | medium |
| P7 | Follow-up research: HDR+ merge, guided filter, dehalo. **Done 9.11.2026 (with limits: Espacenet/DEPATISnet not retrievable)**, result in §12. | small |
| P8 | Repeat before the sales start (new applications) and annually | small |
| P9 | **Design rule sharpening (app):** no clamping of the sharpened image to window min/max (US 7,809,208). Instead unsharp mask with a guided filter base, soft limiting of the detail amplitude, attenuation at strong edges (§12.5). Applies as soon as docs/10 §4.2 comes into the app. | small (rule), medium (implementation) |
| P10 | **Design rule grain:** Never estimate grain parameters from the user's photo (no analysis of uniform image regions). Do not generate grain as noise from variance and correlation (US 12,705,810, §5.3). | small |
| P11 | Before K6/K7: Read the claims of US 11,893,668 / EP 4068745, of the optics manufacturer family (DE 10 2018 118 187 etc.) and of US 12,155,936 (§11.5). **US wording read 9.11.2026. EP 3830796 and DE publication read 10.11.2026. We regard EP 4068745 as withdrawn** (P13). Open: DPMA status of the DE application. Claim 14 remains own assessment. | small |
| P12 | Catch up on Espacenet and DEPATISnet by hand (families, legal status in CN/KR/EP, CPC search, burst patents of the search engine manufacturer). **Done by the user on 11.11.2026 for the three findings on the layer renderer** (§17.6). Rest open. | medium |
| P13 | Before building the bokeh into the app: read the DE/EP wording of the family of US 12,008,708 (DE 10 2018 118 187, EP 3830796) and EP 4068745 (§14.4). **State 10.11.2026:** Files read. EP 4068745 is done (application withdrawn). EP 3830796 is pending, claim 1 does not apply to NLG, residual risk only via claim 14. In the app are Klar, Seifenblase and Weich (like the built-in bokeh one pupil). Open: dossier alert EP 3830796, DPMAregister (10 2018 118 187.6). | small |
| P22 | removed (29.11.2026) | |
| P23 | Comply with the rules from §21 (color only from control or preset, one kernel, no boosting, no reuse of earlier images, tint off = bit-identical). Read US 12,086,957 / EP 4036842 yourself and check the legal status | small |

Order: P4 (done) and P5 (cost nothing, improve the situation immediately), P6 and P7 (done with limits), P9 and P10 (rules, cost nothing), P12 (manual research), P1 to P3 and P11 as own assessment together with C10 (docs/36).

## 10. Open points

| No. | Question | Recommendation |
|---|---|---|
| 1 | Where is NLG distributed? The findings with risk from "medium" are predominantly US patents. Japan (film simulation), Korea and China (optics manufacturer family) have been relevant since the second round. | Decision of the user of 9.11.2026: switch to patent-free instead of a country exclusion. Distribution area stays open. |
| 2 | Expiry dates of the active patents (2033 to 2041) | Check annual fees and term yourself in the register |
| 3 | Parent patents of the families with "Expired – Fee Related" (US 9,595,132, US 9,098,916) | Check the register, do not rely on the Google assumption |
| 4 | Status of EP, CN and KR family members of the second round is not officially confirmed | Manual research in Espacenet/DEPATISnet (P12) |

## 11. P6: Families and Search in EP, DE and Asia (9.11.2026)

**Note: search log, not legal advice.** The legal status comes from Google Patents and is expressly an assumption there. We read claims in the wording only in part. Where only the abstract or search excerpt was available, the table says so.

### 11.1 Result in brief

| Question | Result |
|---|---|
| Do the US findings from §4 to §7 have families in EP, DE, JP, CN, KR? | Almost none. The critical findings (Apple grain, Microsoft lenses, image-editing splatting, Apple aperture, grain masks) are **US only**. The only exception with a family: the camera manufacturer finding (§6) has an active patent and a pending divisional application in **Japan**. |
| New findings with risk medium or higher | (a) **US 12,705,810** (Northwestern University, real-time grain with Boolean model, granted 11.8.2026, read in the wording, proximity low). (b) The **optics manufacturer family** on image synthesis with lens data (grants in US, JP, KR, CN and AU, EP pending). (c) The **lens profile family** of a camera manufacturer (US 11,893,668 with EP application). (d) The optics manufacturer application on ray tracing with vignetting (US 12,155,936, KR granted). |
| Does the assessment from §1 change? | Yes, in two points. (1) §5.1 "No patent on the Boolean model found" is no longer correct: US 12,705,810 names the filtered Boolean model in the dependent claims. The proximity to `cells-v1` is nevertheless low (§11.5). (2) "All findings from medium are US only" no longer holds for K6: There are optics manufacturer families with grants in JP, KR, CN and an EP procedure. The rest stays. |

### 11.2 Method and limits of this round

| Source | Result |
|---|---|
| Google Patents (individual pages) | retrievable, but repeatedly HTTP 503 on several retrievals in a row. The tables "Family" and "Worldwide applications" came back only for some of the pages. |
| Google Patents (JSON search, undocumented interface) | retrievable, with country filter. The hit lists are very noisy (video codecs, semiconductors). CPC classes were **not** used as a filter, only keywords. |
| Espacenet (worldwide.espacenet.com) | **not retrievable** (HTTP 403). |
| DEPATISnet | **not retrievable** (delivers only an empty header). |
| EPO Global Patent Index (data.epo.org/gpi) | only partly (individual pages, mostly 404 on direct retrieval). EPO register, JPO, CNIPA, KIPRIS **not queried**. |
| Web search | US index, delivered hints on families but no register data. |
| Consequence | The status "pending/granted/lapsed" of EP, CN and KR family members is **not officially confirmed**. A negative search proves nothing. The searches on halation, adjacency effect, vignette/lateral chromatic aberration as a film effect and viewfinder preview brought nothing relevant in EP/DE/JP/CN/KR. But the search engine was unreliable for it. |

### 11.3 Families of the findings from §4 to §7

| US finding (section) | Further countries | Status |
|---|---|---|
| US 8,885,953 Apple, grain (§5) | **none** (only US 8,885,953 and the publication US 2014/0064635). Hits in CN (CN104049855B, CN111527493A) are only citing documents. | active (US), family without foreign countries |
| US 9,438,821 / 9,692,987 Parker, grain masks (§5) | **none**. Only US (two family members). Cited by CN116612263A/B (company from Beijing, not read), US 12,705,810 and Dolby. | active (US) |
| US 9,609,235 camera manufacturer, film from raw (§6) | **JP 6264288 B2** (active, granted 24.1.2018, expiry per Google 3.9.2033), **JP 2018-074607 A** (divisional application, pending, **claims unknown**), WO 2014/034945 (lapsed). **No EP, CN, KR found.** | active in US and JP |
| US 10,074,195 Sungkyunkwan, flares (§4) | **KR 101465658 B1** (granted 2014, **lapsed due to non-payment of fees**), **KR 101658883 B1** (granted 4.10.2016, **lapsed**, non-payment since 14.9.2024), KR 2015-0144883 A (application). No EP, JP, CN. CN hits are only citing documents of other holders. | US active, KR lapsed |
| US 10,713,836 Microsoft, PSF table (§4, §7) | only **WO 2020/005514 A1** (lapsed, no national phase found). | active only in the USA |
| US 11,120,528 Apple, artificial aperture (§7) | only US (continuation US 11,682,108). Page excerpt not complete. | active (US) |
| US 11,501,413 / 11,869,172 image-editing manufacturer, splatting (§7) | only US. CN 117529751 A and WO 2024/099564 A1 are **citing** documents, not family members. | active (US) |
| US 8,824,821 Sony, user shapes (§7) | Family not shown on the page, not determined. Priority 2011, expiry computed 2031/2033. | open |
| Hullin family (§4) | EP 2702565 (withdrawn) and WO 2012/146303: state from §4, not rechecked in this round. | abandoned |
| Thomson family (§5) | JP 5400185 B2 (grain simulation for playback devices, granted 2014, priority 2004), EP 1673944 B1, EP 3678097 B1. All from the years 2004/2005, computationally expired. | expired |
| Dolby, Ateme (§5) | Codec-related, not examined in depth in this round. See also §11.4 (Dolby noise synthesis). | n/a |

**Conclusion on task 1:** For the findings with risk from "medium" from §1 (Apple grain, Microsoft PSF, image-editing splatting, Apple aperture) there are **no** parallels in EP, DE, JP, CN, KR. This supports the assumption that they have only US effect. It is not certain because of the gaps (§11.2).

### 11.4 New findings

Proximity to NLG: low, medium, high. All claims are paraphrased, except for US 12,705,810. We read US 12,705,810 in the wording. Short quotes are in quotation marks.

| No. | Title | Holder | Priority | Status | Countries | Link |
|---|---|---|---|---|---|---|
| **US 12,705,810 B2** | Real time film grain rendering and parameter estimation | **Northwestern University**, Evanston, IL (inventor Tian et al.) | Filing 18.3.2024 (provisional 16.3.2023) | **granted 11.8.2026**, term extension 143 days, 19 claims. Cites among others Newson et al. 2017 | **US only found**. Family outside the USA not found | https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/12705810 |
| **US 12,008,708 B2** and family: DE 10 2018 118 187 A1, EP 3830796 A1, WO 2020/021121, JP 7489960 B2, KR 102686182 B1, CN 112513933 B, AU 2019309552 B2 | Method and data processing system for the synthesis of images | Optics manufacturer (holder see link) | DE 27.7.2018 | **US, JP, KR, CN, AU granted**. DE pending (examination requested, DPMA status unchecked). **EP 3830796: pending, not granted, examination since 14.2.2025 (state 10.11.2026)**. CA pending. US continuation abandoned | DE, EP, WO, US, JP, KR, CN, AU, CA, NZ | https://patents.google.com/patent/DE102018118187A1/en |
| **US 12,155,936 B2** (US 2022/0247906 A1), **KR 102820618 B1**, CA 3148635 | Method for simulating an optical image representation | Optics manufacturer (holder see link) | 3.2.2021 (KR) | US granted (Nov. 2024). KR granted 13.6.2025. CA in examination. **EP/DE not determined** | US, KR, CA | https://patents.google.com/patent/US12155936 |
| **US 11,893,668 B2**, related US 12,254,644 B2, EP 4068745 A1 | Imaging system and method (…generating a final digital image via applying a profile to image information) | Licensing company of a camera manufacturer (later transferred to the camera manufacturer, holder see link) | Filing 28.3.2022 | US active (continuation US 12,639,867), CN 115150529 B. **EP 4068745: application withdrawn (EPO Form 1097 of 2.5.2023), no EP/DE protection** | US, CN (EP done) | https://patents.google.com/patent/US11893668 |
| **EP 4078526 B1**, CN 114945944 B, JP 7451710 B2, US 12,136,140 B2, WO 2021/127628 | Noise synthesis for digital images | Dolby | 19.12.2019 | EP granted 15.11.2023. CN granted 19.8.2025. JP and US granted. **KR not listed** | EP, CN, JP, US, WO | https://patents.google.com/patent/CN114945944B/en |
| EP 1861998 B1 (WO 2006/104666, US 7,274,428, AU, CA) | Emulation of film image's tonescale and color | Patent exploiter (formerly film manufacturer, holder see link) | US 24.3.2005 | EP granted 11.11.2015, **computationally lapsed on 10.3.2026** (age limit) | EP, US, AU, CA | https://patents.google.com/patent/EP1861998B1/en |
| KR 101450105 B1 | Image processing apparatus and method for controlling the same (grain and scratches on video) | Camera manufacturer (holder see link) | 24.12.2010 | **lapsed** (non-payment of fees) | KR | https://patents.google.com/patent/KR101450105B1/en |
| US 7,667,880 B2, US 8,654,192 B2, CN 101433076 B | Method and apparatus for previewing digital motion picture content (inter-image effect array…) | not determined, listed in the hit list as a software manufacturer | 10.2.2006 | CN granted 21.9.2011. **Term ends computationally Feb. 2026/2027**. EP member not determined | US, CN | https://patents.google.com/patent/CN101433076B/en |
| EP 3614336 B1 | Image processing method… (reshape defocus blur by network) | Camera manufacturer (holder see link) | 24.8.2018 | EP granted 14.1.2026. Expiry computationally 2039 | EP | https://patents.google.com/patent/EP3614336B1/en |
| EP 4677858 A1, CN 120712784 A | Image processing with adjustable bokeh effect | Chip manufacturer | 8.3.2023 | pending | EP, CN | EP: https://patents.google.com/patent/EP4677858A1/en |
| EP 4562591 A1 | Learnable point spread functions for image rendering | Smartphone manufacturer | 10.11.2022 | pending | EP | https://patents.google.com/patent/EP4562591A1/en |
| DE 10 2024 120 738 A1 | Generating a non-destructive synthetic lens blur… | Image-editing manufacturer | 26.9.2023 | pending | DE (others unknown) | https://patents.google.com/xhr/query?url=q%3D%22synthetic%2Blens%2Bblur%22 (search hit, page not read) |
| JP 7238381 B2 (US 11,928,794 B2, WO 2020/129280) | Image processing device… (refocus microscope, blur from focus stack) | Camera manufacturer (holder see link) | 21.12.2017 | JP active. Expiry approx. 18.12.2038 | JP, US, WO | https://patents.google.com/patent/JP7238381B2/en |
| EP 4770097 A1 | Film grain processing method and apparatus (parameter sets, video) | Network equipment supplier | 2024 | pending | EP | https://eureka.patsnap.com/patent-EP4770097A1 |

Not found (EP, DE, JP, CN, KR): patents on halation, on adjacency effects after Eberhard (only technical articles), on bokeh with soap-bubble effect, on density curves plus dye matrix as a film model in the camera, on viewfinder preview with real-time film (except US 7,667,880 and relatives). Hits with "film simulation" in DE/JP/CN concerned the screen layout of digital cameras (display arrangement, icon for the film simulation), not the rendering.

### 11.5 Assessment of the relevant findings

| Finding | Core feature of the main claim (paraphrased) | Proximity | Reasoning | Recommendation |
|---|---|---|---|---|
| **US 12,705,810** (Northwestern University) | **Checked in the wording** (USPTO scan, read on 9.11.2026). The independent claims 1 (method) and 12 (system) require **all** six features: (a) receive a first image. (b) Model film grains for the image. (c) Identify one or more regions of the first image with constant value. (d) Derive the second-order statistics of the grains on the basis of these regions. (e) Synthesize the grains on the basis of this statistics as correlated, signal-dependent noise. (f) Render a second image that corresponds to the first and contains the grains. Dependent claims: variance, correlation, assumption of a constant image, formulas for parameter estimation with constant grain radius, filtered Boolean model, uniform distribution, Poisson centers with density parameter, independently distributed radii. | **low** (USA only) | Features (c), (d) and (e) are missing in `cells-v1`. NLG does not look for constant regions in the photo, derives no statistics from the photo and synthesizes no noise from variance and correlation. We calibrate the grain masses at pack export from the datasheet value (RMS graininess) on a synthetic gray field. The density arises from counted grains. The dependent claims presuppose the independent claims. | Design rule P10: Never estimate grain parameters from the user's photo (no analysis of uniform image regions). Do not generate grain as noise from variance and correlation. Make the assessment together with P1 yourself. |
| **Optics manufacturer family DE 10 2018 118 187** (US 12,008,708, JP 7489960, KR 102686182, CN 112513933) | The method determines entrance pupil, field of view and ray properties from the lens data of a first image sequence. With them it generates or adapts a second image sequence. Described: ray tracing, vignetting, bokeh, lateral chromatic aberration, PSF. | low to medium | Purpose: adapt rendered or later-shot images to the lens of an original footage (VFX). NLG removes the smartphone optics and applies a virtual lens. The disclosure is however broad, and there are grants in four Asian countries. | Read the claims for K6 yourself (with P3). EP file and DE publication read (state 10.11.2026). Check DPMA status. |
| **US 12,155,936 / KR 102820618** (optics manufacturer) | Brightness contribution of an image point from a simulated scene through a lens: data set on the refraction of light, data set on the point of incidence, virtual front surface, transformation rule for ray location and direction. In the description: vignetting via shading surfaces. | medium (for the lab ray tracing only), low for the app | The lab traces rays through lens designs to generate PSF and vignetting. The app reads only the finished atlas. The claim form "virtual front surface" is narrow. | Keep the lab ray tracing separate from the device. Assess the claim scope yourself. Note the KR grant if distribution in Korea. |
| **US 11,893,668 / EP 4068745** (camera manufacturer licensing company) | The method obtains the profile of a camera-lens combination. It processes image data of a sensor in a mobile device with depth information. A final image (including bokeh) arises from the profile. **Claims not read.** | **medium to high (concept)** | Same basic idea as NLG: smartphone sensor, depth, profile of a "full frame" lens. NLG builds the profile from ray tracing (PSF atlas), not from a capture calibration. Whether that distinguishes depends on the claims. | US claims read (§14.1, no. 6). EP 4068745 is withdrawn (state 10.11.2026). For the USA it remains an own assessment alongside P1 to P3. Distribution without the USA. |
| **JP 6264288 / JP 2018-074607** (camera manufacturer, film from raw) | As in §6.2: conversion information from comparison of the digital capture with a reversal film capture of the same subject. | low (JP main patent), **unknown (divisional application)** | The core feature does not apply. The divisional application may have different claims. | Check the claim of the divisional application. Rule docs/40 §3a continues to apply. Note distribution in Japan. |
| **Dolby EP 4078526 / CN 114945944** | Several noise block patterns and an empty noise image. Per pixel a random value. If a threshold test is passed, the method places a random block with a fixed anchor point on the pixel. | low | NLG places no blocks. The density comes from grains counted at the location. The pattern "block per pixel after random threshold" is not part of `cells-v1`. | Do not build a function that randomly distributes prefabricated noise blocks. Otherwise no action. |
| **EP 1861998** (patent exploiter) | The method converts scan-only film into a film look via linear and nonlinear transformations (color matrix, tone, look) with reference to scanned densities of a target film. | low | Computationally lapsed. Input film scan, not smartphone raw. | none |
| **US 7,667,880 / CN 101433076** | Preview of film material with a database of film properties and a synthetic grain pattern (according to web search excerpt). Not read. | low to medium | Similar to the viewfinder with film model, but for motion picture post-production. Term presumably ends 2026/2027. | Check the expiry date in the register. After that free. |
| **Chip manufacturer EP 4677858**, **smartphone manufacturer EP 4562591**, **image-editing DE 10 2024 120 738** | Adjustable bokeh effect, learnable PSF, blur without quality loss. Claims not read. | low to medium (K6) | Pending applications. NLG uses no networks for the PSF. | Watch (P8). At the start of K6, check the claims of the versions then granted. |
| **Camera manufacturer EP 3614336**, **JP 7238381** | Bokeh reshaping by neural network. Refocus from focus stack and deconvolution. | low | Different input and different method. | none |
| **KR 101450105** | Random crop from 2D grain data and scratch pattern on video. | low | Lapsed. Texture approach that NLG no longer uses. | none |
| **Sungkyunkwan KR 101465658 / 101658883** | As US 10,074,195, flares by paraxial matrix. | none | Both KR patents lapsed due to unpaid fees. Only US 10,074,195 lives. | No change to §4. |

### 11.6 Changes to the assessment from §1

| Area | Until now | After P6 |
|---|---|---|
| Grain model (`cells-v1`) | low, "no patent on the Boolean model" | **low**. We read US 12,705,810. Features (c), (d), (e) are missing. The Apple claim stays low. Design rule P10. |
| K6/K7 lenses | medium, US only | **medium, no longer US only**: optics manufacturer family in DE/JP/KR/CN (EP application), ray tracing in US/KR, in addition the lens profile patent US 11,893,668 with EP application (medium to high, unread). We must review before we build K6/K7 (P11). |
| Film simulation raw → film | low to medium (USA only) | **low to medium (USA and Japan, JP 6264288)**. The core feature still does not apply. The JP divisional application is unknown. |
| Dehalo and sharpening (lab) | low | **high if we take it over into the app this way** (US 7,809,208, §12.5). Design rule P9. |
| Halation, adjacency effects | low | unchanged, nothing found. |
| Viewfinder with film model | not assessed | low to medium. The old family (2006) is expiring. |
| Statement "All findings from medium are US only" | applies | **no longer** applies to lens simulation. |

### 11.7 Recommendations from P6

1. Own assessment (P1 to P3): in addition US 11,893,668 together with EP 4068745, DE 10 2018 118 187 together with US 12,008,708, US 12,155,936 (P11). Optionally include US 12,705,810. The review is already done.
2. Obtain and read the claims yourself before you build K6: EP 4068745 (register), US 11,893,668 (USPTO full text).
3. Grain path: no rework needed. Comply with design rule P10 (§5.3).
4. Clarify the distribution area (open point 1): Japan (camera manufacturer patent and divisional application), Korea and China (optics manufacturer grants) became relevant in this round.
5. P8 (repetition): watch the applications of a chip manufacturer and a smartphone manufacturer as well as the pending DE application of the image-editing manufacturer. In addition EP 3830796 for grant.
6. Repeat the research in a database with reliable access (Espacenet or DEPATISnet by hand in the browser) (P12). There, families and legal status for CN and KR can be checked, which were missing here.

### 11.8 Limits of the research

- Espacenet and DEPATISnet were not retrievable, JPO, CNIPA, KIPRIS and the EPO register were not queried. The status of EP, CN and KR members is therefore not officially confirmed.
- Google Patents temporarily delivered HTTP 503. Several pages were read only partly (family tables were missing or truncated).
- We did **not** read the claims of US 11,893,668, EP 4068745, EP 3830796, KR 102820618, CN 101433076 and of the applications of the chip manufacturer, the smartphone manufacturer and the image-editing manufacturer in the wording.
- The search engine was very noisy for keywords in EP/JP/CN/KR. CPC filters (G06T 5/00, G06T 11/00, G06T 15/50, H04N 1/60, H04N 23/80, H04N 5/262, G03C) were not applied.
- Holders that are film or camera manufacturers have neutral names. The links lead to the respective entry.
- A document not found does not mean that none exists.

### 11.9 Sources

- US 12,705,810, full text (USPTO scan, read on 9.11.2026): https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/12705810. Related paper: Zhang, Wang, Tian, Pappas (2023), https://unpaywall.org/10.1145%2F3592127
- US 8,885,953: https://patents.google.com/patent/US8885953B2/en
- US 9,609,235 and JP 6264288: https://patents.google.com/patent/US9609235B2/en, https://patents.google.com/patent/JP6264288B2/en
- US 10,713,836, WO 2020/005514: https://patents.google.com/patent/US10713836B2/en, https://patents.google.com/patent/WO2020005514A1/en
- US 10,074,195, KR 101465658, KR 101658883: https://patents.google.com/patent/US10074195B2/en, https://patents.google.com/patent/KR101465658B1/en, https://patents.google.com/patent/KR101658883B1/en
- US 9,438,821: https://patents.google.com/patent/US9438821B1/en
- US 11,501,413: https://patents.google.com/patent/US11501413B2/en
- US 11,120,528: https://patents.google.com/patent/US11120528B1/en
- US 8,824,821: https://patents.google.com/patent/US8824821B2/en
- DE 10 2018 118 187: https://patents.google.com/patent/DE102018118187A1/en, EP 3830796 A1 (GPI): https://data.epo.org/gpi/EP3830796A1
- US 12,155,936: https://patents.google.com/patent/US12155936, claim 1 from https://ipiq.io/patents/1956525, Canada: https://brevets-patents.ic.gc.ca/opic-cipo/cpd/eng/patent/3148635/summary.html
- US 11,893,668: https://patents.google.com/patent/US11893668, https://patents.justia.com/patent/11893668
- Dolby CN 114945944: https://patents.google.com/patent/CN114945944B/en
- EP 1861998: https://patents.google.com/patent/EP1861998B1/en
- KR 101450105: https://patents.google.com/patent/KR101450105B1/en
- EP 3614336: https://patents.google.com/patent/EP3614336B1/en
- JP 7238381: https://patents.google.com/patent/JP7238381B2/en
- Search result lists: Google Patents JSON search (undocumented interface) with country filter EP, DE, JP, CN, KR, retrieved 9.11.2026.
- Not retrievable: https://worldwide.espacenet.com (HTTP 403), https://depatisnet.dpma.de (empty page).

## 12. P7: HDR Merge, Guided Filter, Dehalo (9.11.2026)

Search log, not legal advice. Same limits as in §2: web search (US index), Google Patents pages, status only as a Google assumption. We did not query Espacenet and DEPATISnet. For findings with risk from "medium", we read only the page excerpt, not the whole claim document. Several Google Patents pages delivered HTTP 503 in the end. Below, we mark the affected findings as "not read".

### 12.1 Result in brief

| Method | Implementation | Risk | Core |
|---|---|---|---|
| Burst merge (tiles, robust weight) | Engine + lab | low | No hit from the search engine manufacturer found. An active US patent of a smartphone manufacturer claims a Wiener filter with feedback. NLG averages in image space without a Wiener filter. |
| Exposure bracketing (noise weights, ghost factor) | Engine + lab | low | Only expired or different methods (HSI color space, feature points). |
| Exposure fusion (Mertens) | lab only, not in the app | low | No patent of the authors found. We have not read a patent of a software manufacturer on fusion by pyramid. |
| Guided filter (He, Sun, Tang) | lab only | low | No patent of the authors found. A patent on the extension with reliability values expired and does not apply. |
| Bilateral (Durand, Dorsey) | lab only | low | MIT patent of 2003, expired by rule of thumb (status not checked). |
| **Sharpening with halo protection (limiting to local min/max)** | lab only (`lab/nlglab/tone.py`, `sharpen`), not shipped. Planned for the app in docs/10 §4.2 | **high if we take it over into the app this way (USA only)** | Active US patent of Microsoft (US 7,809,208, active until approx. 2029) claims exactly this limiting. It applies only if the sharpening from docs/10 §4.2 comes into the app. Contradicts the previous classification "low" in §8. Design rule P9. |

The classification "low" for "de-halo and halo-free sharpening (local min/max)" in §8 and the row "Halation, density model, dehalo, sharpening" in §1 is therefore **to be corrected**. For sharpening, high applies (if we take it over into the app this way). For the dehalo of the dynamic range mapping (smoothing Δ), low to medium applies (§12.5).

### 12.2 HDR merge

#### How NLG does it

Sources: `engine/src/develop/merge.cpp`, lab mirror `lab/nlglab/sources/merge.py` and `hdr.py`, docs/16, `core/camera/.../HdrPolicy.kt` (choice of the method).

**Burst of equal exposure (M1, series, also M3 stage 1):**

1. N raw frames (Bayer, linearized). One frame is the reference (the one at the release time).
2. Gray-value quads: mean per 2×2 Bayer quad. Pyramid of 2×2 means, 4 levels.
3. Global alignment on the central image half, coarse to fine, search window ±4 or ±1, measure sum of absolute differences, differences clipped to 3 × median.
4. Alignment per tile (32 × 32 raw pixels, grid 16): integer search around the global shift, even raw pixel shift (Bayer phase stays).
5. Weight per tile and frame: w = c·σ² / (c·σ² + max(msd − σ², 0)). msd is the mean squared difference in the raw image, σ² = 2·(S·m + O) the expected noise from the NoiseProfile.
6. Composite in **image space**: per tile (reference + Σ w·frame) / (1 + Σ w), overlapping tiles with a raised-cosine window.
7. No frequency domain, no Wiener filter, no DFT. N_eff from the weights for the NoiseProfile of the result.

**Exposure bracketing (M2) and series plus short frames (M3):**

1. Normalize every frame with s = e_ref / e_i (time × gain).
2. Valid per quad: no value ≥ 0.95 · white level.
3. Weight per pixel: inverse noise, Var = s²·(S·quad mean + O). Invalid quads weight 0.
4. Alignment as above, but on normalized quads clipped at saturation. Tiles with less than 25 % valid reference take the global shift. A local shift only on a clear gain.
5. Ghost factor per tile (same formula as above) on the pixels valid in both frames.
6. Composite per pixel Σ g·w·s·x / Σ g·w, tiles blended. If nothing is valid: shortest frame, marked as blown out.
7. M3: Reference is the merged series. The short frames count only with α = smooth(0 … 1) between 80 % and 95 % of the quad maximum of the series.
8. Scaling to 16 bit, factor as BaselineExposure in the DNG.

**Choice of the method (`HdrPolicy`):** Thresholds from share of blown pixels, quantiles and gyro. No evaluation of image features in the sense of a claim.

#### Findings

| No. | Title | Holder | Priority | Status | Countries | Link |
|---|---|---|---|---|---|---|
| US 11,216,923 B2 | Apparatus and method for successive multi-frame image denoising | Smartphone manufacturer (electronics group, Korea) | 23.5.2018 | active (Google assumption), expiry per Google 19.6.2039 | US, priority applications KR, CN, TW | https://patents.google.com/patent/US11216923B2/en |
| US 9,531,962 B2 (application US 2016/0028967 A1) | Image set alignment and combination processing | same manufacturer | 24.7.2014 | active (Google assumption), expiry per Google 9.4.2035 | US | https://patents.google.com/patent/US20160028967A1/en |
| US 8,699,821 B2 (WO 2012/006252 A1) | Aligning images | Smartphone manufacturer (computer and phone manufacturer, USA) | 5.7.2010 | "Expired – Fee Related" | US, WO | https://patents.google.com/patent/US8699821/en |
| US 9,626,760 B2 | System and method to align and merge differently exposed digital images to create a HDR image | PathPartner Technology (India) | 30.10.2014 (IN) | expired (fees not paid, 18.4.2021) | US | https://patents.google.com/patent/US9626760B2/en |
| US 8,705,890 B2 | Image alignment | Los Alamos National Security (now Triad) | 2.5.2011 | "Expired – Fee Related" | US | https://patents.google.com/patent/US8705890B2/en |
| US 2017/0064204 A1 | Systems and methods for burst image deblurring | not collected | not collected | not collected | US | https://patents.google.com/patent/US20170064204A1/en |
| US 2021/0304359 (super-resolution with natural handheld motion) | Super-Resolution Using Natural Handheld-Motion Applied to a User Device | not confirmed (third-party site ipiq.io) | not collected | not collected | US | https://ipiq.io/patents/2236118 |

Not found: a patent of the search engine manufacturer that published burst photography (Hasinoff et al. 2016, Wronski et al. 2019). The searches by inventor names and titles yielded only the papers and blog posts. This does not mean that there are none: the search service finds Google Patents hits only via keywords, not via inventor or holder search. This is the biggest gap in this research (see 12.6).

#### Feature by feature

| Feature of the main claim (paraphrased) | US 11,216,923 | NLG |
|---|---|---|
| Subtractor forms the difference between input image and second input | yes | no: difference only as a metric (msd) per tile, no signal path |
| Wiener filter filters the incoming frame | yes | **no**: no Wiener filter, no frequency representation |
| Adder combines filter output with input or second filter | yes | no: weighted mean in image space |
| Multiplier with a factor less than 1 | yes | no |
| Frame delay feeds the estimate back (recursive, frame by frame) | yes | no: reference plus all frames at once, not recursive |
| Proximity | | **low** |

| Feature of the main claim (paraphrased) | US 9,531,962 | NLG |
|---|---|---|
| Find feature points in the first image and search for them in the others | yes | **no**: tile block comparison, no feature points |
| Choose a subset of the points that represents the camera motion | yes | no: global shift from the central image half by block comparison |
| Align images with this subset | yes | different alignment |
| Choose a reference image | yes | yes (usual) |
| Detect moving objects per frame against the reference | yes | yes, as tile weight (weight falls with difference above noise) |
| Weight per pixel location, falling with motion | yes | yes, per tile instead of per pixel |
| Combine reference with weighted images | yes | yes |
| Proximity | | **low to medium**: The last four features belong to the prior art and apply. Decisive is the alignment step via feature points, which NLG does not use. We read the whole claim only in the excerpt. |

| Patent | Proximity | Reasoning |
|---|---|---|
| US 8,699,821 (HDR alignment by bitmap pyramid) | low | Expired. Described are median-threshold bitmaps and hierarchical offset search. NLG uses absolute differences on gray-value quads. Claim not read. |
| US 9,626,760 | low | Expired, US only. Requires HSI color space and a weight map for color purity and sharpness. |
| US 8,705,890 | low | Expired. Requires DFT per tile and selection of the most distinctive tiles. |
| Burst deblurring (US 2017/0064204) | low | Fourier fusion with consistency map according to search hit. NLG does not fuse in the frequency domain. Status not checked. |

#### Exposure bracketing: classification

Authors published weighting by inverse noise (Granados et al. 2010), Debevec/Malik radiance and normalization by exposure ratio over 15 years ago. We found no active patent that claims the combination of noise weight, saturation mask per quad and tile-wise ghost factor. Proximity: low. Not secured (see limits).

#### Recommendation

1. Keep burst merge in image space. **Do not** switch to Wiener filters in the frequency domain or recursive frame filtering as long as US 11,216,923 is active. For NLG this is at the same time the simpler variant.
2. Keep alignment by block comparison, introduce **no feature points** (corners, descriptors) (US 9,531,962).
3. No action needed for exposure bracketing, M3 and `HdrPolicy`.
4. Before the sales start: repeat the search for the burst method of the search engine manufacturer. Search in Espacenet/DEPATISnet by CPC (H04N 23/80, G06T 5/50, G06T 7/30) and by inventor names.

### 12.3 Guided filter

#### How NLG does it

Source: `lab/nlglab/tone.py`, `guided_filter`. **Lab only**, not in engine or app (no hit in `engine/` and `core/`). Planned for the app in docs/10 §3.2 and §5.2.

1. Standard form after He, Sun, Tang: means of guide and source in a box window (radius r), variance and covariance. a = cov / (var + ε), b = mean(src) − a · mean(guide).
2. Output = mean(a) · guide + mean(b).
3. Use 1, method "guided": guide and source are both the log luminance L (self-guidance). The code compresses the smoothed base around the median (factor 0.4). Detail stays.
4. Use 2, dehalo: The code smooths the adjustment Δ (source) with the input luminance (guide), radius r_base/4, ε = 0.002, after a joint bilateral step.
5. No weighting by reliability values, no multi-channel guide, no gain-map upsampling in the code (only planned in docs/10 §5.3).

#### Findings

| No. | Title | Holder | Priority | Status | Countries | Link |
|---|---|---|---|---|---|---|
| US 9,286,663 B2 | Method and apparatus for filtering an image using a guidance image | Thomson Licensing | 20.9.2013 (EP) | expired (fees not paid 2020). EP, JP, KR applications, CN 104463819 B granted 2019 (status not checked there) | US, EP, JP, KR, CN | https://patents.google.com/patent/US9286663B2/en |

A patent of the authors He, Sun, Tang (Microsoft Research Asia, Chinese University of Hong Kong) on the guided filter was not found. The publication (ECCV 2010, TPAMI 2013) names none, OpenCV and MATLAB contain the filter. With the search method (keywords), it is not confirmed that there is none.

#### Feature by feature

| Feature of the main claim (paraphrased) | US 9,286,663 | NLG |
|---|---|---|
| Obtain image, guidance image and reliability value per element | yes | **no**: no reliability value |
| Derive filter input from image and reliability | yes | no |
| Linearity of the guide in the window, coefficients from **reliability-weighted** means | yes | **no**: unweighted box means |
| Output result | yes | yes |
| Proximity | | **low** (also expired in the USA) |

#### Recommendation

No circumvention needed. Do not weight with reliability or confidence maps as long as nobody has checked the CN/EP/JP/KR family. For example, do not feed weights from the burst ghost map into the guided filter. When taking over into the app, query Espacenet for the family EP 2851867.

Note (13.11.2026): The filter itself is free. However, it must not be applied to the color with Y as guide for denoising (Cista US 12,671,781, §19). The denoising in NLG therefore uses no guided filter.

### 12.4 Dynamic range mapping (exposure fusion, bilateral, Laplacian)

In addition to §8. Source: `lab/nlglab/tone.py` (`exposure_fusion`, `bilateral_base`, `local_laplacian`). All lab only.

**How NLG does it:** Exposure fusion: five synthetic exposures (−2 … +2 EV) via the output curve. Weights from the absolute value of the Laplacian filter and exposedness (Gaussian around 0.5), no saturation. Then Gaussian pyramid of the normalized weights, Laplacian pyramid of the images, sum, collapse. Bilateral: grid-based filter (k = 12 levels). The base is compressed around the median, detail stays.

| No. | Title | Holder | Priority | Status | Link |
|---|---|---|---|---|---|
| US 7,146,059 B1 | Method of performing fast bilateral filtering and using the same for the display of high-dynamic-range images | MIT (Durand, Dorsey) | Filing 5.3.2003 | Expired by rule of thumb (20 years), **status not checked** (page delivered HTTP 503) | https://patents.google.com/patent/US7146059B1 |
| US 8,885,976 B1 | Systems and methods for performing image fusion | Software manufacturer | not collected | **not read** (page delivered HTTP 503) | https://patents.google.com/patent/US8885976 |

| Method | Proximity | Reasoning |
|---|---|---|
| Bilateral base/detail | low | The patent expired by filing date. NLG uses a bilateral grid that resembles the patent. As long as the patent is expired, there is no obstacle. |
| Exposure fusion | low, not secured | We found no patent by Mertens, Kautz, Van Reeth. The patent of the software manufacturer describes pyramids of images and weights. Claim not read. If the fusion comes into the app, read the claim yourself. |
| Local Laplacian filter | low, not secured | No patent found (search yielded only papers). Authors work at an image-editing manufacturer and a search engine manufacturer, so a patent is not ruled out. |

**Recommendation:** Before taking over into the app, query Espacenet for pyramid fusion and Laplacian remapping. Until then no change.

### 12.5 Dehalo, sharpening

#### How NLG does it

Source: `lab/nlglab/tone.py` (`dehalo`, `sharpen`), `lab/nlglab/plugins/scan.py`. **Lab only**. docs/10 §4.2 and §5.2 describe the target for the app. Nothing of it is implemented in `engine/`.

**Sharpening (`sharpen`, algorithms "usm" and "edge-aware"):**

1. Lift the luminance into a perceptually close form (^1/2.2).
2. Detail = value − Gaussian filter (radius from micrometers on the film).
3. "edge-aware": multiply the detail by an edge mask derived from the grain-free density (gradient/(gradient + 75 % quantile)).
4. Output = value + strength · detail. **Halo protection:** Limit the result for **all pixels** to [minimum − 0.02, maximum + 0.02] of the 3×3 neighborhood of the **input**. Then back to linear.

**Dehalo of the dynamic range mapping (`dehalo`):**

1. Smooth the adjustment Δ with joint bilateral (guide = input luminance, σ_s = 4 · r_base, σ_r = 0.1).
2. Guided filter on the result (radius r_base/4, ε = 0.002).
3. Limit the result to [minimum, maximum] of the 5×5 neighborhood of L plus Δ, extended by 10 % of the range.
4. Blend by `dehalo` share.

Not in lab or engine: Richardson-Lucy, Wiener deconvolution, gradient limiting (docs/10 §5.2 step 4), gain-map upsampling.

#### Findings

| No. | Title | Holder | Priority | Status | Countries | Link |
|---|---|---|---|---|---|---|
| **US 7,809,208 B2** (application US 2008/0298712 A1) | Image sharpening with halo suppression | Microsoft (inventor Kang) | 30.5.2007 | **active** (Google assumption), expiry per Google 4.8.2029 | US only in the family | https://patents.google.com/patent/US7809208B2/en |
| US 9,445,007 B1 | Digital zoom methods and systems | Qualcomm | 25.2.2015 | "Expired – Fee Related" | US, applications EP, JP, CN, WO | https://patents.google.com/patent/US9445007B1/en |
| US 12,541,826 | Texture-preserving halo suppression for imaging systems | not collected | not collected | not read | US | https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/12541826 |
| US 8,957,999 | Method of selective aperture sharpening and halo suppression using chroma zones in CMOS imagers | not collected | not collected | not read | US | https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/8957999 |

#### Feature by feature: US 7,809,208

| Feature of claim 1 (paraphrased) | US 7,809,208 | NLG `sharpen` |
|---|---|---|
| Computer method for halo reduction when sharpening a camera image | yes | yes (purpose) |
| **Before** sharpening: window neighborhood around each edge pixel, determine maximum and minimum of the values | yes, only for edge pixels | **yes**, 3×3 minimum/maximum of the input, for all pixels (includes the edge pixels) |
| Sharpen the image | yes (any method) | yes (USM, edge mask) |
| After sharpening: set value above window maximum to the maximum, below window minimum to the minimum | yes | **yes**, with tolerance ±0.02 (claims 5 to 12: tolerance values. Claim 12 names "about 5 to 20" on a different value scale) |
| Window size | claim 3/4: 3×3 to 9×9, 5×5 | 3×3 |
| All pixels instead of only edge pixels | claim 6/14 | yes |
| Color per channel | claim 2/8/16 | no (luminance only) |
| Proximity | | **high**, claim similar in the wording. The only difference from claim 1: edge-pixel restriction (NLG takes all pixels. The dependent claims 6 and 14 name exactly this). Interpretation open. Own assessment. |

The dehalo of the dynamic range mapping (`dehalo`) does not limit the **sharpened** image to window min/max but L + smoothed Δ. This is a tone value limiting, not sharpening. Proximity to US 7,809,208: **low to medium**. The limiting to local min/max in step 3 is the same technique, but here applied to tone value adjustment instead of sharpening. The claim speaks only of "sharpening".

#### Design rule for the app (P9)

It applies as soon as the sharpening comes into the app (currently lab only, nothing shipped). Goal: The patent claims limiting the sharpened image to the minimum and maximum of a window. This limiting does not occur in the app.

1. **No clamping of the sharpened image to window min/max.** Neither on edge pixels nor on all pixels, in no window size.
2. **Unsharp mask with a guided filter base.** Detail = value − edge-preserving base filter (guided filter with self-guidance, radius corresponding to the USM radius) instead of value − Gaussian filter. An edge-preserving filter produces no overshoot at steps. The guided filter is already in the lab (§12.3).
3. **Soft limiting of the detail amplitude.** Pass the detail through a nonlinear curve (for example d / (1 + |d|/t) with threshold t from the local standard deviation). There is no check against window extrema.
4. **Attenuation at strong edges.** Scale the strength with 1 / (1 + gradient/g0) (invert the existing edge mask). Then the fringes do not arise at all.
5. Read the complete claims of US 7,809,208 yourself (see P1 to P3 in §9).

The lab sharpening (`sharpen`) may stay as it is until then. It is not shipped. On adoption, P9 applies. A lab test must show that halos continue to stay below 1 L* (docs/10 §5.4).

Duration of the effect: Per Google 4.8.2029, annual fees not checked. The distribution area is open (§10). The patent applies only in the USA.

The finding does **not** affect the previous state of the app: Today the sharpening runs only in the lab.

### 12.6 Sub-measures (assignment to the list in §9: P7a = P9, P7c = P12)

| No. | Step | Effort |
|---|---|---|
| P7a | Sharpening: before adoption into the app, implement design rule P9 (§12.5). Lab test that halos continue to stay below 1 L* (docs/10 §5.4). | medium |
| P7b | Read the claim text of US 7,809,208 and US 9,531,962 completely yourself | small |
| P7c | Close the gap: search for burst patents of the search engine manufacturer via Espacenet/DEPATISnet (CPC H04N 23/80, G06T 5/50, G06T 7/30, inventor names from the paper authors) | medium |
| P7d | Clarify the status of unread findings: US 7,146,059, US 8,885,976, US 12,541,826, US 8,957,999, US 2017/0064204 | small |
| P7e | Check the EP/JP/KR/CN family of US 9,286,663 (EP 2851867, CN 104463819 B) before anybody weights the guided filter with reliability values | small |

### 12.7 Sources

- US 7,809,208 B2: https://patents.google.com/patent/US7809208B2/en
- US 9,531,962 B2 / US 2016/0028967 A1: https://patents.google.com/patent/US20160028967A1/en
- US 11,216,923 B2: https://patents.google.com/patent/US11216923B2/en
- US 8,699,821 B2: https://patents.google.com/patent/US8699821/en
- US 9,626,760 B2: https://patents.google.com/patent/US9626760B2/en
- US 8,705,890 B2: https://patents.google.com/patent/US8705890B2/en
- US 9,286,663 B2: https://patents.google.com/patent/US9286663B2/en
- US 9,445,007 B1: https://patents.google.com/patent/US9445007B1/en
- US 7,146,059 B1 (via search hit only): https://patents.google.com/patent/US7146059B1
- US 8,885,976 B1 (via search hit only): https://patents.google.com/patent/US8885976
- Hasinoff et al. (2016), Burst Photography: https://research.google/pubs/burst-photography-for-high-dynamic-range-and-low-light-imaging-on-mobile-cameras/
- Burst pipeline explained (Brooks): https://www.timothybrooks.com/tech/hdr-plus/
- Wronski et al. (2019), Handheld Multi-Frame Super-Resolution: https://research.google/pubs/handheld-multi-frame-super-resolution/
- He, Sun, Tang, Guided Image Filtering: https://people.csail.mit.edu/kaiming/publications/pami12guidedfilter.pdf
- Mertens, Kautz, Van Reeth, Exposure Fusion: https://www.jankautz.com/publications/exposure_fusion.pdf
- Paris, Hasinoff, Kautz (2011): https://people.csail.mit.edu/sparis/publi/2011/siggraph

### 12.8 Limits

- The search service finds patents via keywords, not via inventor or holder. The burst patents of the search engine manufacturer are therefore not documented as absent.
- We read the claims only in the excerpt (US 7,809,208 completely except for the last ~14,000 characters of the page, US 11,216,923 claim 1, US 9,531,962 claim 1, US 9,286,663 claim 1). Of US 8,699,821, US 8,705,890 and US 9,445,007 we read only the description.
- After several retrievals, Google Patents delivered HTTP 503. US 7,146,059, US 8,885,976 and the US status of US 12,541,826 remained unread.
- No check of annual fees, assignment or litigation. Expiry per Google is an estimate.
- We did not query Espacenet, DEPATISnet, JPO and CNIPA.
- A negative search does not prove freedom to operate.

## 14. Bokeh (K6): Claims Read and Design Rules (9.11.2026)

On 9.11.2026 we read the claims of eight US patents in the wording from USPTO scans. This is a short version of the reading, not legal advice. Initially we read only the US wording. On 10.11.2026 we added the EP files and the DE publication. We have not read JP, KR and CN.

### 14.1 The nine points

| No. | Patent (holder) | Term | Core of the claim | What we avoid |
|---|---|---|---|---|
| 1 | US 10,713,836 (Microsoft) | until approx. 6/2038 | Precomputation: fetch PSF, ray trace an input raster image (or pinhole image) with the PSF, form from it a lookup table with contributions per source location. Runtime: apply the table to new images. | Ray tracing an image into a table |
| 2 | US 11,120,528 (Apple) | until approx. 11/2039 | Artificial aperture value. Adjustment factor from this and a tuning aperture value ("tuning aperture"). Use it to rescale standard SDOF parameters and render. Dependent: highlight threshold. | A reference aperture at which values are tuned and converted |
| 3 | US 11,682,108 (Apple, continuation) | until approx. 9/2039 | Image with blur map. Candidate pixels based on the blur value of the output pixel. Weight whether the output pixel lies in the bokeh shape of the candidate. Output value from it. This covers the usual "scatter-as-gather". Dependent: squeezed shape aligned to the image center, distortion by distance to the center. | Gather with a per-pixel-pair test "lies in the shape of the neighbor". Safe path: depth layers, one whole convolution per layer, composite from back to front. |
| 4 | US 11,501,413 and US 11,869,172 (image-editing manufacturer) | until approx. 2041 | Splatting/aggregating with "reshaped kernel gradients" from disparity maps, integration over gradient fields. | Kernel gradients with integration, reshaped by edges |
| 5 | US 8,824,821 (Sony) | until approx. 5/2033 | User inputs with shape definition. Scene analysis with point light source. Highlight and size pixels in the shape depth-dependently. | A user-drawn shape together with light source detection. The shape comes fixed from the lens preset. No step searches or boosts lights. |
| 6 | US 11,893,668 (camera manufacturer, EP family EP 4068745) | until approx. 3/2042 | Profile of a combination of full-frame camera and lens, applied to a phone image with depth, only together with a fixed chain of 12 steps. The steps include, among others: guided upscaling of the radius map, quantizing to PSF indices, front and rear neighbor PSF with interpolation, linearizing and tone curve back, mixing the sharp foreground back. | Profiles of specific camera-lens combinations. Do not rebuild the chain. EP 4068745 is withdrawn, US family and CN 115150529 B remain. US 12,254,644 (same holder) concerns depth from several images plus a second sensor, not bokeh. |
| 7 | US 12,008,708 (optics manufacturer, DE 10 2018 118 187, EP 3830796, JP, KR, CN) | until approx. 7/2039 | Ray properties of a first and additionally a second lens. Claim 14: exit pupil (size, shape, position) for image point groups, object space function, generate PSF, image with the properties of both lenses. | Model of the phone's taking lens in the bokeh. DE/EP wording read. |
| 8 | US 12,155,936 (optics manufacturer) | until approx. 2/2042 | Ray tracing from the sensor point via an aperture point (second surface) to a virtual front surface with transformation rule, store brightness contribution. Dependent: vignetting by a shading surface. | Concerns the lens lab (docs/03 §7), not the bokeh on photos. In the lab, no backward ray tracing sensor → aperture → front surface. |
| 9 | US 10,074,195 (university, flares) | until approx. 6/2034 | Ghost patterns simulated in advance depending on angle in a table plus a linear (paraxial) pattern. | For K7: do not combine both. The parent patent US 9,595,132 is unread. |

### 14.2 Blocks and clean implementation in the lab

The lab model is the plugin `nlg.op.defocus` (`lab/nlglab/plugins/optics_bokeh.py`, slot OPTIK between diffusion and glow, 15 tests in `lab/tests/test_bokeh.py`). Preset: Norma 50, values estimated (`dataStatus: estimate`). Since 9.11.2026 there is a mirror in the engine (CPU and GPU) and in the app (darkroom, Pro), and only with the parts without image position: Klar, Seifenblase, Weich (docs/03 §4.4). Packs do not contain it. Since 10.11.2026 the viewfinder continues to calculate bokeh according to the design rules (depth layers, each convolved as a whole, composited from back to front with over, no light source detection). It uses an approximation with 5 fixed layers (2 per side plus focal plane, since 11.11.2026 9 layers, 4 per side, §17.6) and works on a downscaled image (docs/35 §5.2, `engine/src/film/view_bokeh.cpp`). It now has longitudinal chromatic aberration (own kernel per channel, over per channel) as in the photo. This does not change the pupil.

| Block | Clean implementation in the lab | No. |
|---|---|---|
| Depth | `ctx.extras["depth"]` in the format of the DepthMap. Without depth no effect. | 7 |
| Layers | 16 depth layers, assigned hard (since 11.11.2026, §17.6) in the space of the circle of confusion | 3 |
| Convolution | One whole convolution per layer (FFT). No test per pixel pair, no splatting, no kernel gradients. | 3, 4 |
| Occlusion | Fill in occluded background pixels only in the edge strip | 3 |
| Compositing | From back to front (over operator) | 3 |
| Circle of confusion | Directly from aperture, focal length and focus. No reference aperture, no conversion factor. | 2 |
| Shape | From the lens preset: circle, blade polygon with rounding | 2, 5 |
| Radial profile | Bright edge, soft Gaussian share, sign of the spherical aberration per side of the focal plane | 6 |
| Field errors | Longitudinal chromatic aberration as image-side focus shift | 6 |
| Lights | No light source detection, no highlight boosting | 2, 5 |
| Parameters | Estimated. Not determined from ray tracing or measurement of specific lenses, not from profiles of camera-lens combinations. | 1, 6, 7 |
| Taking lens | No model of the phone lens in the bokeh | 7 |

### 14.3 Gray area: glow

The block glow (`nlg.op.glow`) scales share and radius relative to a reference aperture `fNumberRef`. US 11,120,528 concerns the blur of the depth of field (SDOF), not a glow halo. No action needed. Nevertheless check before the sales start (P8).

### 14.4 Limits

- Read are the US wording and (10.11.2026) the EP files and the DE publication. JP, KR and CN are open.
- National claims may be framed narrower or wider. We did not check the DPMA status of the DE application 10 2018 118 187.
- The terms are estimates according to Google Patents. Annual fees and legal status are not checked.
- The reading is a technical classification, not legal advice. The assessment on P3 and P11 remains our own assessment.
- A reading does not prove freedom to operate.

## 15. Sources

- Hullin, Eisemann, Seidel, Lee (2011), project page with "patent pending" note: https://resources.mpi-inf.mpg.de/lensflareRendering
- Hullin, Hanika, Heidrich (2012), Polynomial Optics: https://www.cs.ubc.ca/labs/imager/tr/2012/PolynomialOptics/
- Bodonyi, Csoba, Kunkli (2024), ghost tracing with polynomial optics: https://link.springer.com/article/10.1007/s00371-024-03625-7
- Newson, Delon, Galerne (2017), grain model: https://diglib.eg.org/handle/10.1111/cgf13159, IPOL: https://www.ipol.im/pub/art/2017/192/article.pdf
- Norkin, Birkbeck (2018), AV1 Film Grain: https://norkin.org/pdf/DCC_2018_AV1_film_grain.pdf
- Mertens, Kautz, Van Reeth: https://www.jankautz.com/publications/exposure_fusion.pdf
- Paris, Hasinoff, Kautz (2011): https://people.csail.mit.edu/sparis/publi/2011/siggraph
- The tables above contain links to the patent pages (Google Patents, EPO, USPTO).
- See also docs/36 §6 and §9 (C9), docs/35 §12 (sources Hullin).

## 16. Short Search: Lens Shapes and Preset Selection (11.11.2026)

The occasion is the plan in docs/42: fifteen new lens characters for the release build (ten in the main catalog, five creative). This section is the search log for it and reproduces the results of the short search of 11.11.2026. It is not legal advice and not a freedom-to-operate statement. Project files were not changed during the search.

**Evidence levels:**
- **[A]** = independent claim read itself. Source is the Espacenet claim view or the USPTO PDF with local text recognition. Individual lines may be missing.
- **[Z]** = according to the abstract.
- **[S]** = seen only as a hit or snippet, not read.

### 16.1 Result in brief

For none of the 15 kernel shapes was a patent found that claims exactly this shape as a software effect. The risks lie elsewhere:

1. **US 12,136,198 B2 (Xiaomi)** claims the selection from several preset "lens effects" including the reuse of intermediate data when switching. This concerns the preset architecture as a whole, not a single shape (§16.2).
2. **Tilt:** The two nearest US patents (Lytro/Google) lapsed due to unpaid fees. A Chinese vivo application of 2024 is close in content (§16.4). State of 11.11.2026: Following the user's decision, the tilt (Inclina) is no longer in the plan (docs/42 §5).
3. **Side findings on the basic renderer:** Samsung US 11,094,041 and Google US 9,639,945 (§16.7). They were not part of the assignment.

| Variant | Risk | Most important finding | Recommendation |
|---|---|---|---|
| 1 Apodization | low | nothing relevant | implementable |
| 2 Ring | low | nothing relevant | implementable |
| 3a Anamorphic oval | low | Adobe US 8,824,793 (only with highlight boosting) | implementable, one kernel for the whole image |
| 3b Light streaks | low to medium | NVIDIA US 9,418,400, Huawei WO 2018/032783 | only as a convolution of the whole image. No bright-pass regions, no special frequency-domain path |
| 4 Star aperture | low | Motorola US 12,450,701 (only with highlight boosting) | implementable. Do not couple the star with boosting saturated pixels |
| 5 Pentagon | low | US 8,400,461 unread | implementable. Read US 8,400,461 when the opportunity arises |
| 6 Onion rings | low | nothing | implementable |
| 7 Sieve aperture | low | nothing | implementable |
| 8 Meniscus | low | US 10,664,953 (neural network) | implementable. Calculate the kernel per color channel classically |
| 9 Tilt | medium | Lytro/Google US 9,858,649 and 10,552,947 lapsed, vivo CN 118055317 A pending | assess the risk yourself before a release. No focus bracket, no orientation sensor coupling, no automatic direction detection. Watch the vivo family |
| 10 Split diopter | low | nothing, Lytro (lapsed) only marginal | implementable |
| 11 Two-hole | low | nothing | implementable |
| 12 Slit | low | nothing | implementable |
| 13 Crescent/half | low | US 12,412,315 (neural network only) | implementable |
| 14 Color-split | low | only patents on depth estimation | implementable as long as the app only renders |
| 15 Mesh/grid | low | nothing | implementable |
| Overarching: preset shape masks | **high (USA), low (EP/DE)** | Xiaomi US 12,136,198 B2. EP 4297421 B1 narrower | read claim 1 itself against the preset switching. Open is whether a precomputed depth map or layers count as "processing data". No automatic effect selection from focus distance, brightness, subject or light spots |
| Side finding basic renderer | medium | Samsung US 11,094,041, Google US 9,639,945 (active) | review separately against the layer renderer |

### 16.2 Overarching: shape masks and preset selection

Question: Are there patents on bokeh with predefined shape masks or presets?

| Number | Holder | Year | Status according to source | Core of the independent claim | Proximity |
|---|---|---|---|---|---|
| [US 12,136,198 B2](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/12136198) | Beijing Xiaomi | Priority 2022, granted 5.11.2024 | granted. Register not checked separately | [A] See the text under the table. | **high (USA only)** |
| [EP 4297421 B1](https://worldwide.espacenet.com/patent/search?q=pn%3DEP4297421B1) (same family) | Xiaomi | Priority 2022, B1 published 4.3.2026 | granted. Opposition period and national effect not checked | [A] In addition, the effect must be chosen **automatically**: from focus distance, ambient brightness, subject recognition and light spot detection, with fixed conditions per effect. | low as long as the user chooses the preset |
| [US 12,450,701 B2](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/12450701) | Motorola Mobility | 2023 | granted | [A] All three independent claims (1, 15, 18) require boosting saturated pixels with a brightness-dependent factor and then convolving with a kernel of predefined shape. Claim 4 names heart, star, snowflake. | low (no highlight boosting) |
| [US 2024/0185397 A1](https://worldwide.espacenet.com/patent/search?q=pn%3DUS2024185397A1) | SK Hynix | Priority 2022 | pending (no B document found) | [Z] The method determines the shape of the kernel from distance or color information. | low to medium, watch |
| [US 8,824,793 B2](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/8824793) | Adobe | 2012 | granted, status not checked | [A] All independent claims require a highlight boost with upper and lower threshold. | low |
| [US 9,418,400 B2](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/9418400) | NVIDIA | 2013 | "Active" according to Patsnap page | [A] Determine target regions, convolve them in the frequency domain, transform back and blend with a blurred image. Dependent: hexagon kernel, bright-pass filter. | low |
| [US 2011/0280475 A1](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/20110280475) | Samsung | 2010 | no US grant document found | [A] Detect light spots and overlay a preset texture there. | low |
| WO 2018/032783 A1 | Huawei | 2016 | not checked | [Z] Fade in light spot images at places above a brightness threshold. | low |
| CN 113421211 A (B) | Oppo | 2021 | granted (CN) according to list | [Z] Light spot detection, sampling points from a shape template. | low |
| US 2024/0303779 A1 (B2 exists) | Qualcomm | 2023 | granted | [S] Kernel table per aperture size for cameras with variable aperture. | low |

**Xiaomi US 12,136,198, claim 1 in detail [A]:**
- The method receives a "lens effect" instruction and chooses from it one of several preset blur algorithms that simulate lens effects.
- The method blurs the image with it.
- When switching from effect 1 to effect 2, the method fetches "processing data" from the first pass and reuses it in the second.
- The effects comprise "at least one of" several named effects, including standard bokeh.
- According to the description, processing data are, for example, light spot detection, segmentation and filter intermediate results.
- Dependent claim 6: standard bokeh by dividing into at least two layers, filtering per layer and merging.
- Family according to Espacenet: CN 117319812 A, EP 4297421 B1, JP 7550825 B2, KR 102686103 B1.

**Answer to the question:** Yes, with Xiaomi US 12,136,198 there is a granted patent without the feature light source detection in the main claim. It does not aim at the shape mask, however, but at preset selection plus reuse when switching. We found pure shape library claims only in connection with highlight boosting or light spot detection.

**Open point on circumvention (own assessment):** The claim should apply only if the app reuses intermediate results from the blur pass of the previous preset when switching presets. Whether a precomputed, preset-independent depth map or layer decomposition falls under it is a matter of interpretation.

**State in the code and rule P14.**
- The darkroom (`DarkroomSession::update_bokeh`) discards the old result when the character changes and recalculates from the scene light. `apply_bokeh` also rereads the depth map in the process. The app reuses nothing from the pass of the previous character.
- **Rule P14 (proposal):** When switching the lens, do not reuse intermediate results of the previous blur pass (no layer or kernel cache across the switch). No automatic choice of the lens from focus distance, brightness, subject or light spots. Applies to the three existing and the 15 new characters.
- **State 11.11.2026:** We build the lenses from docs/42 according to the design rules. P14 is a test in the engine (`bokeh_lens_change_reuses_nothing`, CPU and GPU: result bit-identical whether the engine calculated another lens before). The release build was free of gate code (`sh tools/check_patent_gate.sh`, until 11.11.2026). Since then there is no blocked code in engine and app anymore (check via `grep`, AGENTS.md). Details: docs/42 §11. The legal assessment (P14/P15) remains open.
- Interpretation open, own assessment: Do the precomputed, lens-independent depth map and, in the viewfinder, the persistent depth texture count as "processing data"?

### 16.3 Kernel shapes 1–8 and 11–15

The same finding applies to all: **no relevant active patent found** that claims the respective shape as a calculated effect. The proximity to our own implementation is in each case **low**. Differences are in the table. The numbers follow the search. The names of the lenses are in docs/42.

| No. | Variant | Search terms | Marginal findings |
|---|---|---|---|
| 1 | Apodization | apodization/apodized + bokeh/blur + simulate/kernel, "smooth trans focus" | none |
| 2 | Mirror lens, ring | ring/annular/donut/catadioptric/reflex + bokeh/blur kernel | EP 4430567 A1 [S] treats ring halos as an error of an optic, not as an effect |
| 3a | Anamorphic, oval kernel | anamorphic + bokeh/elliptical/oval, Chinese 椭圆光斑 | Adobe US 8,824,793 mentions elliptical kernels only in the description. US 12,298,499 B2 [S] is hardware |
| 3b | Anamorphic, light streaks | anamorphic streak/flare + convolution | NVIDIA US 9,418,400 (bright pass, frequency domain, blending). Huawei WO 2018/032783 |
| 4 | Star aperture | star/polygon/blades + bokeh kernel | Motorola US 12,450,701 claim 4 (only with highlight boosting). Known: US 8,824,821 |
| 5 | Pentagon | pentagon/polygon kernel | US 8,400,461 "Polygon kernels for image processing" [S], holder not determined. NVIDIA claim 2 (hexagon, dependent) |
| 6 | Onion rings | onion ring / concentric rings + bokeh | only optics patents against the effect (US 11,079,576, US 11,860,346 [S]) |
| 7 | Sieve aperture | sieve/Imagon/perforated diaphragm + soft focus | US 9,055,232 [S]: soft focus by blending original and Gaussian blur |
| 8 | Meniscus | spherical aberration / chromatic aberration / field curvature + bokeh + simulate | US 10,664,953 B1 [S] (neural network with a circle-of-confusion map per color channel). Xiaomi "soft-focus bokeh" only via the preset claim |
| 11 | Two-hole aperture | two/double aperture + bokeh kernel | none |
| 12 | Slit aperture | slit aperture + bokeh kernel | none |
| 13 | Crescent, half aperture | half aperture / crescent + bokeh | [US 12,412,315 B2](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/12412315) (Abuolaim et al., 2021) [A]: only neural network for synthetic dual-pixel views |
| 14 | Color-split aperture | color-coded / color filter aperture + rendering + depth map | US 8,836,765 and KR 101327228 B1 [S] concern capture and depth estimation, not rendering |
| 15 | Mesh, grid | mesh/grid + bokeh kernel/aperture mask | only attachment filter utility models (KR, CN) [S] |

Two notes on this:
- **3b Light streaks:** The proximity rises to low to medium if an implementation selects bright areas by threshold and convolves them separately. A pure convolution of the whole image remains uncritical.
- **Title/abstract search in Espacenet:** "bokeh" combined with ring/annular/donut/apodization/onion/reflex/catadioptric/sieve/crescent/slit/mesh/grid gave 4 hits, none relevant.

### 16.4 Tilt

Thoroughly checked (variant 9, Scheimpflug).

| Number | Holder | Year | Status according to source | Core of the independent claim | Proximity |
|---|---|---|---|---|---|
| [US 9,858,649 B2](https://worldwide.espacenet.com/patent/search?q=pn%3DUS9858649B2) | Lytro, since 2019 Google LLC | Priority 2015 | **lapsed**, fee not paid (effective 2.1.2026) | [A] Two user inputs for two different focus depths. The method blurs foreground and background linearly proportional to the depth difference. Dependent: claim 2 depth map, 8/9 non-circular shape, 10/11 blur depending on X/Y and **tilt angle of the focal plane by user input**. | high in content, but lapsed |
| [US 10,552,947 B2](https://worldwide.espacenet.com/patent/search?q=pn%3DUS10552947B2) | Lytro, then Google | Priority 2015 | **lapsed** (11.3.2024) | [A] As above, in addition range bar with two sliders. | lapsed |
| [CN 118055317 A](https://worldwide.espacenet.com/patent/search?q=pn%3DCN118055317A) | vivo | Priority 7.2.2024 | pending (A document only) | [Z] Two cameras provide depth information. The blur strength results from a set tilt-shift plane and the depth. | **medium to high for China**, foreign family not found |
| [US 11,792,351 B2](https://worldwide.espacenet.com/patent/search?q=pn%3DUS11792351B2), EP 4096211 B1, KR 102808260 B1, JP 2023512966 A, CN 111246106 | vivo | Priority 2020 | granted 17.10.2023 | [A] N captures of the same location with different focus positions. The user specifies orientation of the target focal plane and tilt range. Compositing from the N images. | low (NLG uses one image plus depth map) |
| [US 8,831,371 B2](https://worldwide.espacenet.com/patent/search?q=pn%3DUS8831371B2) | Adobe | Priority 2012 | granted, status not checked | [A] The method combines several blur patterns with different strengths iteratively in a mask. Dependent: field, iris and tilt-shift patterns. No depth. | low |
| [US 10,003,732 B2](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/10003732) | Foodim Ltd | 2016 | not checked | [A] Blur and its falloff depend on the tilt of the device relative to gravity (orientation sensor). | low |
| [US 9,183,620 B2](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/9183620) | IBM | 2013 | not checked | [A] Operating sequence for tilt correction: choose focus point, display value range, confirm. | low |
| [US 8,958,655 B2](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/8958655), EP 2571251 A2 | Sony | Priority 2011 | not checked | [A] Miniature effect: area of attention from focus positions and focal length, the method blurs everything outside. | low |
| [US 2014/0184853 A1](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/20140184853) | Canon | Priority 2012 | no US grant document found | [A] Detects whether the distance in the image gradually increases in one direction and then blurs across it. | low |
| US 8,471,929, US 8,570,402 / 9,332,194, US 9,319,582, US 10,356,381, US 11,178,325 | Camera manufacturer, Canon for the last two according to hit list, others not determined | approx. 2009 to 2017 | not checked | [S] Diorama and miniature modes: blur bands, orientation dependence, AF frames. No tilted plane over a depth map. | low |
| JP 2011259217 A (Nikon), JP 2012027344 A (Canon), JP 2013110754 A (Casio), JP 2015185925 A, JP 2017009942 A (Canon) | – | 2010 to 2015 | not checked | [S] Titles only. Hits for "miniature/diorama + blur + distance". | unclear, Japan only |
| US 8,614,764 (Lytro, light field video, "tilted virtual focal plane"), EP 2831836 A1 (Intel, 3D rasterization), DE 10 2013 209 974 A1 (Bosch), CN 107277363 A, CN 105959534 A | – | – | – | [S]/[Z] Light field, 3D rendering, hardware tilt module or focus bracket. | low |

**Assessment tilt: medium.**
- In the USA, EP and DE, we found no active patent that claims "focus depth as a linear function of the image position, applied to a depth map".
- The claims closest in content (Lytro/Google) lapsed. Reinstatement after late payment of fees is in principle possible in the USA. The residual risk is small but not zero.
- For China, watch the vivo application, above all for depth from two cameras.
- Consequence for the build: no focus bracket, no coupling to the orientation sensor, no automatic direction detection (rule P16).

### 16.5 Split diopter

Variant 10.
- No patent found that claims two image zones with different focus distance over a depth map.
- Search terms: split diopter, split-field diopter, two focal planes, two focus distances, dual/double focus + blur + depth + region.
- Marginal findings:
  - The lapsed Lytro/Google patents concern two focus depths as a range of sharpness, not as image zones.
  - US 11,863,881 and US 9,749,549 [S] concern several sharp subjects from two captures or blending a sharp and a blurred image.
  - The Pixar RenderMan documentation describes split diopter with two focus distances and a transition band as a known technique.
- Proximity: low.

### 16.6 Historical models

Years from encyclopedia and search results. We did not retrieve patent documents.

| Model | Time | State |
|---|---|---|
| Apodization filter (Minolta) | patented in the 1980s according to Wikipedia, first lens 1999 | long expired |
| Maksutov / Bouwers meniscus mirror systems | 1940/41 | expired |
| Cassegrain | 1672 | public domain |
| Sieve-aperture soft-focus lenses (Kühn/Staeble, Rodenstock) | 1928 to 1931 | expired |
| Petzval, meniscus lens | 1840 and earlier | public domain |
| Scheimpflug | 1904 | expired |
| Scheiner disc | 17th century | public domain |
| Anamorphot (Chrétien) | 1920s | expired |

No patent document was searched for split-diopter attachment, star apertures and slit apertures. It is old hardware technology.

### 16.7 Side findings on the layer renderer

Not part of the requested variants, but relevant for the existing renderer (depth layers, convolve per layer, composite from back to front, docs/03 §4.0).

- **[US 11,094,041 B2](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/11094041), Samsung, filed 29.11.2019, status not checked.** [A]
  - Claim 1: determine the depth-of-field range. From it form several layers with different disparity ranges (via a circle-of-confusion curve from maximum and minimum disparity). Blend layers. At least a foreground, in-focus range and background layer.
  - Claim 5: additionally a scatter operation with kernel weights from the circle-of-confusion curve.
  - Proximity to the layer renderer: **medium, review separately.**
- **[US 9,639,945 B2](https://worldwide.espacenet.com/patent/search?q=pn%3DUS9639945B2), Lytro, now Google, 2015, active** (fee for the 8th year paid on 4.11.2024). [A]
  - Claim 1: A function generates from the depth map a mask with a gradual transition between two depths. The method applies an effect according to this mask.
  - The description means exposure, contrast, saturation and color. Blur is a separate step there.
  - Proximity: low to medium. It becomes relevant if we plan depth-dependent tone or color effects.
- Apple US 10,410,327 B2 and US 10,992,845 B1 [S] ("Shallow depth of field rendering", "Highlight recovery") are unread.

**Rule P15 (proposal):** Read and assess US 11,094,041 against the layer renderer yourself, clarify the legal status. Until then no change to the renderer. New characters do not change the layer formation.

### 16.8 New measures

| No. | Step | Effort |
|---|---|---|
| P14 | **Design rule preset switching:** When switching the lens, do not reuse intermediate results of the previous blur pass (no layer or kernel cache across the switch). Do not choose the lens automatically from focus distance, brightness, subject or light spots. Read Xiaomi US 12,136,198, claim 1, yourself against the preset switching. Open is whether the precomputed depth map or layer decomposition counts as "processing data" (§16.2). | small (rule), small (review) |
| P15 | Read Samsung US 11,094,041 against the layer renderer yourself. Clarify legal status. Watch Google US 9,639,945 if we plan depth-dependent tone or color effects (§16.7). | small |
| P16 | **Assess the tilt (Inclina) yourself before the release.** Until then status "only after own assessment". No focus bracket, no coupling to the orientation sensor, no automatic direction detection. Watch the vivo family (CN 118055317 A). Recheck the legal status of US 9,858,649 and US 10,552,947 before the release (§16.4). State 11.11.2026: Following the user's decision, the tilt (Inclina) is no longer in the plan (docs/42 §5). P16 applies only if we take it up again. | small |

Order: P14 before building the new characters (rule, costs nothing). P15 and P16 together with P3, P11 and P13 as own assessment, before the sales start.

### 16.9 Limits

- **Google Patents** failed after a few search queries (HTTP 503, "automated queries"), also in the built-in browser. As a result there was no full-text claim search and no status lines from there.
- **Espacenet** ran only via the normal interface and twice into throttling (HTTP 429). A direct retrieval of its data interface was declined with reference to the fair-use rules. We did not try it further. The last two queries (aberration/color channel + bokeh) remained incomplete.
- The Espacenet full-text search in claims delivered unusable hits. Only the title/abstract search was reliable. Patents that name the effect only in the description or dependent claims may be missing.
- **Not retrievable:** Justia, FreePatentsOnline, uspto.report (HTTP 403). We did not query DPMAregister, EPO register, USPTO Patent Center, CNIPA, J-PlatPat and KIPRIS. DEPATISnet showed only bibliography.
- **Status:** We documented it only for US 9,858,649, US 10,552,947 and US 9,639,945 from the Espacenet legal events. For all others, "granted" does not mean "in force".
- **Read in the wording [A]:** US 11,792,351, 9,858,649, 10,552,947, 8,831,371, 12,136,198, EP 4297421 B1 (German version), 12,450,701, 8,824,793, 9,418,400, 10,003,732, 9,183,620, 8,958,655, 11,094,041, 9,639,945, 12,412,315, US 2014/0184853, US 2011/0280475. The USPTO PDFs are scans. Individual claim lines may be missing in the text recognition.
- **Not read in the wording:** all documents marked [Z] and [S], all CN, JP and KR documents, EP 4096211 B1.
- Chinese searches (移轴, 光斑形状, 椭圆光斑) ran only via the general web search and were not very productive. Especially with Chinese phone manufacturers, further applications on lens style effects are likely.
- Applications of the last roughly 18 months are partly still unpublished.
- A negative search does not prove freedom to operate.

## 17. Short Search Wave 4: Fantasy Masks and Lens Blocks (11.11.2026)

The occasion is the plan in docs/43: ten fantasy masks and new lens blocks for the release build. This section is the search log for it, in two parts (A: masks, B: blocks). It is not legal advice and not a freedom-to-operate statement. All statements are **according to the source** (Google Patents or USPTO full text). We checked nothing against the register. "Granted" does not mean "in force". We did not change project files during the search.

**Evidence levels:**
- **[A]** = independent claim read itself (CN, KR and JP in machine translation).
- **[A*]** = claim read only as a paraphrase of the retrieval tool.
- **[Z]** = abstract only.
- **[S]** = seen only as a hit.

### 17.1 Result in brief

For none of the ten fantasy shapes did we find an active independent claim that claims exactly this kernel shape as a calculated blur effect. For the blocks (part B), we found no claim on the block itself for polygon/saw blade/star, one-sided bright core, mirror with struts and anamorphic. The risks lie elsewhere:

1. **Snap US 11,087,513 B1** (active until 2039, USA only): subject mask plus GPU loop over background pixels with any kernel shape. Concerns all shape kernels (§17.3).
2. **Huawei US 11,943,419 B2:** soft depth masks per plane, convolution, compositing. Concerns the existing layer renderer (§17.6).
3. **SK hynix US 2024/0185397 A1** (application only): kernel shape and color from distance information. Already listed as "watch" in §16.2 (§17.5).

Decision of the user 11.11.2026: no distribution in the USA (docs/36 §13.9). This takes the US findings (Snap, Huawei) out of the distribution area. It does not rule out counterparts outside the USA. The family research on the Huawei finding (11.11.2026) found a granted European patent (EP 3931795 B1). Therefore the renderer assigns pixels hard to the layers since 11.11.2026 (§17.6).

| Variant | Risk | Most important finding | Recommendation |
|---|---|---|---|
| Fantasy masks 1 to 10 | low (spiral and rings: low to medium) | Samsung WO 2026/029334 A1 (luminance weights in the kernel) | implementable. No brightness weights in the kernel |
| Coded aperture, color-coded aperture | low | only capture, deconvolution, depth | implementable as long as the app only renders |
| Any kernel shape without light spot detection | **medium to high** | Snap US 11,087,513 B1 | assess yourself (P17). No subject segmentation as the basis |
| Radial profiles, spherochromatism | medium (application only), high on grant | SK hynix US 2024/0185397 A1 | building possible. Watch, check status (P19) |
| Polygon, saw blade, star | low | Lucasfilm US 8,400,461 B1 | free as long as the kernel is convolved as a raster image |
| Strip diopter | low to medium | Adobe US 12,586,163, Lytro US 9,858,649 (lapsed) | building possible. Not as a brush depth correction over a fused depth map |
| Basic method (layers) | medium to high (interpretation) | Huawei US 11,943,419 B2, Lite-On US 9,412,170 | take to P15 |

### 17.2 Fantasy masks (part A)

Search terms in the claim field, Google Patents with country filter and general web search.

| No. | Mask | Search terms | Findings | Proximity | Consequence |
|---|---|---|---|---|---|
| 1 | RGB holes (Trichroma) | color-coded/color-filtered aperture, color channel + kernel + depth, chromatic | Samsung US 9,872,012 (2014, "Expired – Fee Related"): lens, spectrally coded aperture, sensor, disparity to depth [A]. Toshiba US 10,785,412 (2015, active): distance from point-asymmetric PSF [A]. Sony US 9,639,947 (2012, expired): depth map from color sharpness measures [A]. No rendering claim. | low | freely buildable |
| 2 | Color zones (Iris) | chromatic, rainbow, color shift + bokeh + kernel | no relevant hits | low | freely buildable |
| 3 | Spiral (Cochlea) | spiral/helical + bokeh/blurring + kernel/aperture | Samsung WO 2026/029334 A1 / KR 10-2026-0017936 (2024, pending): claim 1 requires a luminance map of higher bit depth and luminance weights in the geometric kernel [A]. A dependent claim names spiral and donut shape | low to medium | buildable. Add no brightness weighting, watch the application |
| 4 | Pinwheel (Turbina) | pinwheel, propeller, windmill, turbine, sectors | unrelated field: Oppo CN 106993112 B (expired) [A], Honor CN 113810598 B [A], Meitu CN 115564639 A [A] | low | freely buildable |
| 5 | Checkerboard (Tessella) | checkerboard, chessboard | one unrelated hit | low | freely buildable |
| 6 | Rings (Cyclos) | concentric, annular, ring-shaped, donut | only Samsung as with 3 (donut in the dependent claim) | low to medium | as 3 |
| 7 | Cross/spokes (Crux) | cross, spokes, slit | Thomson/InterDigital CN 107786808 A (light field pixel bundle) [A]. Canon US 9,451,216 (distance calculation) [S] | low | freely buildable |
| 8 | Dot pattern (Flora) | dot pattern, plurality of holes, pinholes, phyllotaxis, golden angle | Largan CN 117849924 A (bokeh filter film, hardware) [S]. MIT US 8,366,003 "Bokode" (active, optical system) [A] | low | freely buildable |
| 9 | Wavy stripes (Tigris) | stripe, zebra, wavy | nothing relevant | low | freely buildable |
| 10 | Fractal (Fractus) | fractal, Sierpinski | Xiaoying CN 111951156 B (vector graphics glow effect, not bokeh) [A] | low | freely buildable |

**Coded aperture.** All claims read concern capture, deconvolution or depth estimation, none the synthetic rendering with a pattern aperture.
- MERL US 7,792,423 (2007, expired): device of lens, sensor and mask [A].
- Kodak/Monument Peak US 8,330,852 (2010, expired): distance measurement with coded aperture [A].
- Samsung US 9,872,012 and Toshiba US 10,785,412: see mask 1.
- Lytro/Google US 8,749,620 (active): virtual apertures for stereo images from light field data [A].
- Claim search "coded aperture / aperture pattern" with render/synthetic, blur and depth: no relevant hit.

### 17.3 Any kernel shape without light spot detection

| Number | Holder | Year | Status according to source | Core | Proximity |
|---|---|---|---|---|---|
| US 11,087,513 B1 | Snap | 2018 | active until 2039, US family only | [A] Mobile device with CPU and GPU. The CPU determines the subject and segments a mask. For every background pixel in parallel, the GPU traverses an area in "custom shape". Brightness only in dependent claim 6. | **medium to high** for all shape kernels |
| US 12,579,619 B2 | Qualcomm | 2022 | active | [A] ISP with logic circuit applies two blur shapes to two frames of the same image data. | low to medium (hardware ISP) |
| CN 114626992 A | TCL | 2020 | pending, in substantive examination | [A] Disparity map, kernel radius per pixel, kernel from the light spot shape setting. CN only. | low |

- **Other technology:** Adobe US 9,905,041 (active) [A*], US 11,941,782 (active) [A], US 11,869,172 (active) [A], Qualcomm US 12,526,539 (active) [A], Unity US 11,308,586 (expired) [A].
- **Only with light spot or brightness:** vivo CN 113850739 (granted) [A], TCL CN 113052754 B [A], TCL CN 116363237 A [A], Megvii CN 112561777 A [A], Samsung US 9,554,037 (expired) [A], Samsung KR 10-1662846 (expired) [A], Samsung US 10,346,954 (expired) [A].
- **Done:** Thomson EP 3462410 (withdrawn) and US 2019/0102056 (abandoned), light field with selectable bokeh shape [A].
- **Distance of the app from Snap:** depth layers from a depth map instead of a subject mask. It would become critical if the app used a subject mask plus GPU pixel loop. You must check this yourself (P17).
- **Notes on known documents (only noted, nothing silently changed):** Google Patents shows Xiaomi EP 4297421 as granted (4.3.2026). In this run we read only the A1 version. Google Patents attributes US 8,824,821 to Sony. §16.3 names no holder.

### 17.5 Remaining lens blocks (part B)

| No. | Block | Search terms | Findings | Proximity | Consequence according to the search |
|---|---|---|---|---|---|
| 1 | Polygon, saw blade, star | aperture/diaphragm blade, polygon/hexagon/star kernel, bokeh shape | Lucasfilm US 8,400,461 B1, granted 19.3.2013, priority 25.3.2008, "Active" according to Google, expiry expected 25.3.2028 [A]. Claim 1: choose a convex polygon with integer corner coordinates. Determine via pairs of intersecting lines a "polygon transfer function" that defines image operations independently of the polygon size. Generate an image with it. Dependent claims 10 and 17: hexagon, rhombus. Parent patent US 8,203,570 B1 the same, with "cones" [A]. Snap as §17.3. | low | Free as long as the app convolves the kernel as a raster image and not via a size-independent polygon transfer function with tables. Saw blade and star are not convex. |
| 2 | Radial profile (thin ring, bright core, double lines, rings) | spherical aberration, soap bubble, onion ring, soft focus, double line, concentric rings, ring kernel | SK hynix US 2024/0185397 A1, priority 1.12.2022, application. No granted US patent found, legal status not checked [A]. Claim 1: determine kernel shape from distance or color information, blur with it. Dependent claims 5 to 7: size of outer and middle part of the kernel, Fresnel kernel. Leica US 12,639,867 dependent claim 15: PSF as one-dimensional radial profile [A]. On soap-bubble ring, double line or rings themselves: 0 hits in the US claim search. | medium (application only) | Building possible. Watch SK hynix. |
| 3 | one-sided bright core | decentered, asymmetric, gradient kernel | only Apple US 11,120,528 (known) | low | no new consequence |
| 4 | Spherochromatism, longitudinal chromatic aberration | chromatic aberration, per colour channel kernel / blur radius | SK hynix as above: dependent claims 3 to 5 kernel shape and outer part per color or wavelength. Independent claims 11 and 16 require distance sensor plus color information [A]. US 10,664,953 known. | medium, high on grant | Before the release, check the status of US 18/301,084 and the KR counterpart. |
| 5 | Mirror lens with struts | mirror/reflex lens, catadioptric, annular, spider, obstruction | 0 hits | low | free according to the search |
| 6 | Anamorphic 2x | anamorphic, elliptical/oval kernel, squeeze | only optics hardware (Cooke, Caldwell) [S]. Lytro US 9,858,649 dependent claim 8 "noncircular blur shape", depends on claim 1 [A]. | low | free according to the search |
| 8 | Strip diopter | split(-field) diopter, strip diopter, two focus distances per region | "split diopter" worldwide in Google Patents: 5 hits, none relevant [S]. US claim search 0. Lytro US 9,858,649 claim 1: two focus depths set by user input, the method blurs foreground and background linearly proportional [A]. It concerns the depth range, not image zones (lapsed, §16.4). Adobe US 12,586,163 (24.3.2026): change depth values of selected image parts, with fused/layered depth map and focal matte [A]. | low to medium | Building possible. Do not implement the band as a brush depth correction over a fused depth map. Watch the Samsung continuation. RenderMan has split diopter as prior art. |

The numbers follow the search.

**Consequence for the build:** Tinctura (kernel per color channel) stays in the release. The same pattern is in the existing longitudinal chromatic aberration and in Chroma. The SK hynix claim also concerns profiles that depend on the side of the focal plane. We watch the application and check its status before the sales start (P19).

### 17.6 Side findings on the basic method

- **Huawei US 11,943,419 B2** (26.3.2024, PCT of 21.3.2019, WO 2020/187425) [A]. Claim 1: per depth plane, a depth mask via a smoothly varying differentiable function of the distance to the plane, masked image, convolution with kernel, assemble partial images. Proximity according to the search high if the engine uses soft layer masks. EP counterpart: EP 3931795 B1 granted (see below).
  - **Fact about the engine (until 11.11.2026):** The engine assigned the layers with a tent weight (piecewise linear, 1 − |position − layer|). Whether this falls under "smoothly varying differentiable function" is a matter of interpretation. Own assessment. So far the most weighty finding on P15.
  - **Family research by the user in Espacenet (11.11.2026):**

    | Patent | Family | EP/DE | Consequence |
    |---|---|---|---|
    | Lite-On/NTU US 9,412,170 B1 | TW201631955A, TWI566601B (Taiwan, granted 11.1.2017), US2016247285A1, US9412170B1 | no EP/DE | concerns only USA and Taiwan, both outside the distribution countries (docs/36 §13.9) |
    | Samsung US 11,094,041 B2 | US2021166353A1, US11094041B2, KR20210067864A, KR102908501B1 (South Korea, granted 6.1.2026), WO2021107384A1 | no EP/DE (WO application only) | concerns only USA and South Korea, both outside the distribution countries |
    | Huawei US 11,943,419 B2 | WO2020187425A1, EP3931795A1, **EP3931795B1 (granted 26.11.2025)**, CN113016003A, CN113016003B (China, granted 13.5.2025), US20220006998A1, US11943419B2. Term according to Google Patents until 21.3.2039 | **EP granted** | concerns Europe (legal status per country see below) and China. The country exclusion is not enough, countermeasure see below |

  - **Claim 1 of EP 3931795 B1** read in the wording [A] (Google Patents): For several planes, one depth mask each, whose values indicate whether image regions lie at a certain distance from the plane. The assessment goes via a **differentiable function** of the distance. Further: masked image, convolution with blur kernel, assembling the partial images. Compared with the US version in addition: The function **runs smoothly between a lower and upper limit**, with value in one half of the value range within the distance and in the other half outside. Dependent claim 4: condition |D(x) − d′| < 1/a.
  - **Legal status EP 3931795 (European Patent Register, retrieved by the user on 11.11.2026, database of 11.11.2026):**
    - Status: "No opposition filed within time limit". The opposition period expired on 27.8.2026 without opposition.
    - Designated: all 38 contracting states. Extension and validation states (BA, ME, KH, MA, MD, TN): fee not paid.
    - Lapsed according to register: AT, BG, CZ, DK, EE, ES, FI, HR, IT, LT, LV, MC, NL, PL, RO, SE, SK, SM (each 26.11.2025). Also lapsed: NO, RS (26.2.2026). Also lapsed: IS, PT (26.3.2026).
    - No lapse recorded, so probably in force: AL, BE, CH, CY, DE, FR, GB, GR, HU, IE, LI, LU, MK, MT, SI, TR. For DE no translation is needed.
    - Annual fees: paid to the EPO up to year 7, afterwards nationally. The German fee for year 8 was due at the end of March 2026. Only DPMAregister (register.dpma.de, search for EP3931795) shows whether anybody paid it. Reports from the countries arrive with delay, so the status is not certain.
    - Unitary patent: A request for unitary effect is not noted in the register. The lapses in several states of the Unified Patent Court speak for a classic bundle patent.
    - Consequence: In the core countries of the positive list (Germany, Switzerland), the patent probably applies. The country exclusion does not help there. Austria is free for this patent. The measure remains the hard layer assignment (since 11.11.2026). Decision of the user 11.11.2026: distribution in DE stays, supported by the hard assignment.
  - **Countermeasure "hard assignment" (implemented on 11.11.2026, decision of the user):** A pixel belongs entirely to the layer closest to its position (share 1), to all others not at all (0). There is no continuous or differentiable transition function of the depth distance anymore (before, tent weight 1 − |position − layer|). Places: lab `layer_mask` (`lab/nlglab/plugins/optics_bokeh.py`), engine CPU `alpha_at` (`engine/src/develop/bokeh.cpp`), GPU `alpha_at` (`engine/shaders/bokeh_common.glsl`), viewfinder `layer_weight` and `sharp_weight` (`engine/shaders/vfbokeh_common.glsl`, `vfbokeh_layer.frag`). New lab test `test_layers_are_assigned_hard_without_a_soft_transition`.
  - **Classification:** technical reading, no certainty. When downscaling a layer (block mean) and upscaling (bilinear), intermediate values arise at the edge of the mask. They come from the image geometry, not from a function of the depth distance.
  - **Consequences for quality:** Viewfinder from 5 to 9 layers (`kSideLayers` 2 → 4 per side), because the hard assignment with 5 layers produced a visible edge between sharp and blurred (jump of about 9 px blur). With 9 layers there are stepped transitions. Compute time in the viewfinder thus about twice as many layer passes, not measured on the Pixel (emulator: camera image still every 66.7 ms). Photo: 16 layers stay. Lab comparison on a floor with depth gradient: hard and soft look almost the same at 16 layers (mean deviation 0.053). More layers (32, 48) worsen the image because the next layer cuts into highlights on the floor.
  - **Tests (11.11.2026):** Lab 99 tests in `test_bokeh.py` passed. Engine (emulator, arm64) 16 bokeh tests against the newly generated lab reference (34 cases, no deviation from 0.02) and 2 darkroom tests passed. Debug and release APK built. Viewfinder on the emulator with Klar without errors in the log, transitions checked visually.
- **Lite-On/NTU US 9,412,170** (2015, active) [A*]: background and foreground blur by depth with edge handling. Thomson CN 1577401 B (depth zones from back to front) expired. EP/US counterparts not checked. Family see table above (no EP/DE).
- **Leica US 12,639,867 B2** (26.5.2026) and US 11,893,668 B2 (6.2.2024) [A]. Claim 1 of ’867: profile of a full-frame camera-lens combination, focus range in the depth map, convert depth map to blur radius map, "guided upscaling", quantization to the nearest indices of the PSF information of the profile. No light spot, no network. "measured" only in dependent claims 3 and 11. Proximity medium for the preset concept. ’668 is narrower (PSF interpolation, tone curve, blending sharp pixels back). US 12,254,644 concerns depth from disparity and is not relevant. **Design rule stays:** no profiles of specific camera-lens combinations, no PSF tables.
- **Adobe US 12,561,768 B2** (24.2.2026) [A]: focal matte, layered depth map and splatting. Proximity low to medium.
- **Thomson:** EP 3462410 and US 2019/0102056 done (§17.3). CN 1577401 B expired (see above).
- **Read, not relevant [A]:** Qualcomm US 12,526,539 (variable aperture) and US 2026/0112004 A1 (kernel type per pixel), Canon US 12,555,202 (effect on highlights), Altek US 9,342,875, Microsoft US 9,124,797, Sony US 10,255,664 (multi-view PSF), Apple US 10,897,558.
- **Seen only as a hit [S], claims not read:** vivo CN 122289012 A (priority 10.3.2026), Honor CN 121190335 A (priority 13.6.2024), Baiguoyuan CN 120147171 A (priority 24.2.2025), Adobe DE 10 2024 120 738 A1 (priority 26.9.2023), Canon US 2025/0117898 A1.
- Apple, Google, Sony, Nikon, Oppo: no new relevant US hits on "lens character / vintage lens / aberration bokeh".

### 17.7 New measures

| No. | Step | Effort |
|---|---|---|
| P15 (extended) | In addition to Samsung US 11,094,041 (§16.7): read **Huawei US 11,943,419 B2** against the layer renderer yourself, in particular whether the tent weight of the layer assignment counts as a "smoothly varying differentiable function". Also check **Lite-On US 9,412,170** (§17.6). Until then no change to the renderer. Decision of the user 11.11.2026: no distribution in the USA (docs/36 §13.9). **State 11.11.2026 (family research, §17.6):** Samsung and Lite-On have no EP/DE and apply only in USA, Taiwan and South Korea, outside the distribution countries. Huawei: EP 3931795 B1 granted (26.11.2025). Countermeasure hard assignment of pixels to the layers implemented on 11.11.2026 (tent weight dropped, viewfinder 9 layers). Legal status according to the register (11.11.2026, §17.6): probably in force in DE and CH among others, lapsed in AT among others. Look up the DE status in DPMAregister. | small |
| P17 | Read **Snap US 11,087,513 B1** (active until 2039, USA only) against the GPU path yourself. Until then no subject segmentation as the basis of the blur and no subject mask with GPU pixel loop (§17.3). Decision of the user 11.11.2026: no distribution in the USA (docs/36 §13.9). | small |
| P18 | removed (29.11.2026) | |
| P19 | Watch **SK hynix US 2024/0185397 A1**. Check the status of US 18/301,084 and of the KR counterpart before the sales start (§17.5). Concerns Tinctura, the existing longitudinal chromatic aberration, Chroma and profiles by side of the focal plane. | small |
| P20 | **Lateral chromatic aberration as an effect** (risk low): Comply with the calculation path and design rules in §18.6. The rules: center only the optical axis, strength only from preset and controls, weights only from layer sensitivity × light source, no depth, no pupil, no PSF. | small |
| P21 | **Night denoising of the color** (rule 5c, active again since 15.11.2026, color only, risk low): Keep to the design rules R1 to R6 in §19.5. The rules: edge measure only from the finished Ŷ, no guided filter and no weights per pixel pair on the color, no dependence on hue, signal dependence only via NoiseProfile. | small |

Order: P17 to P19 together with P14, P15, P3, P11 and P13 as own assessment, before the sales start.

### 17.8 Sources

All according to the source. Patent pages at Google Patents under `https://patents.google.com/patent/<number>/en`.

- **Part A:** US11087513B1, US12579619B2, CN114626992A, WO2026029334A1, KR20260017936A, US9872012B2, US10785412B2, US9639947B2, US7792423B2, US8330852B2, US8749620B1, US8366003B2, US9905041B2, US11941782B2, US11869172B2, US12526539B2, US11308586B2, CN113850739A, CN113052754B, CN116363237A, CN112561777A, US9554037B2, KR101662846B1, US10346954B2, EP3462410A1, US20190102056A1, EP4297421A1, US9412170B1, CN1577401B, CN111951156B, CN107786808A, CN106993112B, CN113810598B, CN115564639A.
- **Part B:** https://patents.google.com/patent/US8400461B1/en, USPTO full-text and claim search https://ppubs.uspto.gov/pubwebapp/ (all [A] evidence except US 8,400,461), https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/12456167 (likewise with 12639867, 11893668, 12561768, 12586163, 12155936, 11315224, 9342875), https://patents.google.com/xhr/query (eight queries, worldwide), Pixar RenderMan split diopter: https://rmanwiki.pixar.com/x/WADjC

### 17.9 Limits

- **Part A:** only Google Patents (claim field search, with EP/DE country filter) and general web search. We did not query Espacenet, USPTO register, DPMA and CNIPA directly. Keyword search does not find generally worded claims ("any shape"). CN, JP and KR only via machine translation, incomplete. Mostly we read only claim 1. We did not check continuation applications (e.g. from Snap) and unpublished applications. We did not assess equivalence and legal validity.
- **Part B:** Google Patents blocked after about ten automated queries (HTTP 503) and stayed blocked. Espacenet, Justia, FreePatentsOnline and uspto.report delivered 403. EP, DE, CN, JP and KR are therefore covered only via the first Google queries (each the top twelve hits) and the web search. We read systematically only US claims. We did not check EP and KR families of Samsung, Leica, Huawei and SK hynix. The US claim search depends on the wording. Generically worded claims may be missing. Applications younger than 18 months are invisible.
- All legal statuses are statements according to the source. We checked nothing against the register. "Granted" does not mean "in force".
- A negative search does not prove freedom to operate. A short search cannot guarantee "nothing patented".

### 17.10 Addendum: inventory of copyright, licenses, trademarks

On 11.11.2026 there was an inventory of copyright, licenses and trademarks (three reading passes, no legal advice). It does not cover patents. This document does not check demosaicing either. Result, open points and necessary decisions are in docs/36 ("Inventory 11.11.2026").

## 18. Short Search: Lateral Chromatic Aberration as an Effect (12.11.2026)

Search log, not legal advice, no freedom-to-operate statement. Legal status according to Google Patents, not checked against the register. Evidence levels as §17: [A] claim read itself (CN/JP in machine translation), [Z] abstract only, [S] only hit or search excerpt.

### 18.1 Calculation path

1. Offset of an image point = s · D(λ) · ((1 − m) · h · g(h) + m · R), g(h) = (1 − q) + q · h². D(λ) is a parametric dispersion form relative to 587.6 nm in x = 1/λ²: single lens (Cauchy), achromat (secondary spectrum, zeros at 486.1/656.3 nm) or apochromat (cubic). Textbook optics (Seidel, Conrady, Kingslake).
2. m: fixed offset in the whole image (decentered element).
3. Per film layer, the method smears the scene image over the wavelengths, weighted with spectral sensitivity × light source (× filter). Then exposure via the 3D table. Viewfinder and photo calculate the same, in the fragment shader with several samples along the offset (geometric resampling).
4. No ray tracing of real lens data, no measurement of a lens, no neural network, no depth map, no PSF, no pupil.

### 18.2 Result in brief

We found no active independent claim that claims the **adding** of a lateral chromatic aberration as a wavelength-dependent magnification. Almost all hits concern the **correction** (camera ISP, VR headsets, projectors). Where a patent claims simulation, it depends on features that NLG does not have.

| Variant | Risk | Most important finding | Recommendation |
|---|---|---|---|
| Lateral chromatic aberration according to 18.1 (photo and viewfinder) | low | ByteDance US 12,620,054 B2 / CN 115695681 B (magnifier effect at the touch point) | implementable. Design rules 18.6 |
| Smearing per film layer over wavelengths | low to medium (only via one application) | SK hynix US 2024/0185397 A1 (P19) | as geometric resampling, not as a blur kernel from distance or pixel color |

### 18.3 Findings on simulating or adding

| Number | Holder | Priority | Status according to Google Patents | Independent claim (paraphrased) | Does NLG meet all features? | Risk | Distance |
|---|---|---|---|---|---|---|---|
| US 12,620,054 B2, CN 115695681 B, WO 2023/005359 [A] | Beijing Zitiao (ByteDance) | 30.7.2021 | US granted 5.5.2026. CN granted. No EP found | After a user touch, determine the trigger pixel. Per image, parameters from the image number (among others color error strength). Around the trigger pixel a magnifier from radial color error, distortion, scaling, radial blur | No: no touch point as center, no parameters per image number, no magnifier effect | low | Never take the center from touch coordinates. Do not animate the strength over the image number |
| CN 110335330 B [A] | AInnovation | 12.7.2019 | CN granted, CN only | Simulation for training data: threshold for the degree of simulation from image analysis, weighted mean with a shifted image | No: the strength comes from the preset, not from image analysis | low | Never derive the strength from the image content |
| DE 10 2018 201 651 A1 / EP 3746988 B1 [A] | Fraunhofer | 2.2.2018 | EP granted 8.4.2026 | Result image of a simulated 3D scene with camera, lighting and object parameters | No: real photo, no simulated scene | low | – |
| US 2023/0281954 A1 [A] | Intel | 3.3.2022 | pending | Rendering image sequences for AD tests. Color error only dependent claim | No | low | – |
| US 11,790,610 B2, EP 4058994 A1, CA 3157749 C [A] | Hover | 11.11.2019 | US active, EP pending | Synthetic data via a 3D model into a photo. Color error only dependent claim | No | low | – |
| US 11,341,611 B2 [A] | Videoslick | 1.11.2019 | active | Animation from image layers. Simulated color error only dependent claim | No | low | – |
| US 2013/0141420 A1 [Z] | Boeing | 2.12.2011 | not checked | Simulation of 3D cameras with effect models | No | low | – |
| US 9,137,526 B2 [S] | Microsoft | 7.5.2012 | active | Lens simulation for correction | No | low | – |
| US 8,848,066 B2 / JP 5158889 B2 [A] | Sony Europe | 6.12.2006 | US lapsed, JP active | Color error only as a reduction | No | none | – |

### 18.4 Known findings, reclassified

| Finding | Classification |
|---|---|
| Zeiss family DE 10 2018 118 187 / EP 3830796 / US 12,008,708 (§11.5) | Lateral chromatic aberration only in the description. Claim 1 requires ray properties, entrance pupil and field of view per individual image. Claim 14 requires exit pupil, object space function (depth), PSF/OTF. Calculation path 18.1 has none of these. low |
| US 10,664,953 (§16.3) | requires a neural network. low |
| SK hynix US 2024/0185397 A1 (P19) | pending. Claim 1: kernel shape from distance or color information, blur with it. Lateral chromatic aberration is a resampling without distance. The smearing per layer depends on the sensitivity of the layer, not on the pixel color. low to medium, stays with P19 |
| US 12,155,936 (Zeiss, ray tracing) | no ray tracing. none |

### 18.5 Prior art

Kolb et al. (SIGGRAPH 1995). Steinert et al., "General Spectral Camera Lens Simulation" (Computer Graphics Forum 2011). Wu et al. (The Visual Computer 2013, spectral bokeh). arXiv 1305.7149 (2013, polychromatic image as a weighted sum of scaled images by source spectrum × sensitivity). Carlson et al., arXiv 1803.07721 (2018). Game engines (Unity "Spectral Lut", Unreal, Bevy). This gives no free pass against granted claims, but it shows that the calculation path is freely accessible technology.

### 18.6 Design rules (P20)

1. The center is the optical axis (plus a fixed offset of the preset), never a touch point. No strength animation over the image number.
2. Strength and shape only from the lens preset or the controls, never from an analysis of image size, color space or content.
3. Geometric resampling along the offset (weighted sum of shifted samples), weights only from layer sensitivity × light source, not from distance or pixel color. No depth, no pupil, no PSF.
4. No calibration on a real lens, no lens data per individual image.

### 18.7 Limits

Only Google Patents (claim and abstract) and a US-heavy web search. We did not query Espacenet, DEPATISnet, DPMAregister, USPTO. Keyword search depends on the wording. For KR only family information. Applications younger than 18 months invisible. Mostly we read only claim 1. A negative search does not prove freedom to operate.

### 18.8 Open points

- Extend P19: check the status of US 18/301,084, KR 10-2024-0082009 A and CN 118138905 A before the sales start.
- Optional: search the EP register for an EP counterpart to ByteDance.
- Optional: Espacenet search with CPC G06T 5/00 or G06T 11/00 and "chromatic aberration" in the claim.

## 19. Short Search: Color Denoising for Night Images (13.11.2026)

Search log, not legal advice, no freedom-to-operate statement. Legal status according to Google Patents, not checked against the register. Evidence levels as §17: [A] claim read on Google Patents (via a summarization tool, not verbatim). [Z] abstract or description only. [S] search hit only. Google Patents answered with HTTP 503 toward the end of the search.

### 19.1 Calculation path and variants examined

The occasion was rule 5c (state see §19.9): At night, the color gets two coarser à-trous stages and higher strengths, controlled by a weight per image from the median SNR. We examined these variants:

| Variant | Content |
|---|---|
| A | additional à-trous stages (hole spacing 16 and 32) for C₁ and C₂ only, soft threshold |
| B | threshold depending on noise model and signal level |
| C1 | edge guidance as before: the finished denoised luminance Ŷ modulates the threshold of the color |
| C2 | guided filter on C₁ and C₂ with Y as guide |
| C3 | joint or cross-bilateral filter or NLM weights from Y on C₁ and C₂ |
| D | dampen saturation near black |

### 19.2 Result in brief

| Variant | Risk | Most important finding | Recommendation |
|---|---|---|---|
| A | low | Prior art (Starck/Murtagh, Donoho). The only touching active claim is ATI US 8,538,189, only under R1 | implementable with R1 |
| B | low | Sony US 8,711,249 and Apple US 9,667,842 expired (prior art). Apple US 9,641,820 active but requires a blue criterion plus sharpening | implementable with R4, R5 |
| C1 | low | No active claim on the modulation of a wavelet threshold by another, finished layer | implementable with R1 |
| C2 | **high (USA)** | Cista System US 12,671,781 B2, granted 30.6.2026, active until approx. 2044 | do not implement (R2) |
| C3 | medium to high (USA) | GoPro US 11,216,912 and US 11,810,269 (active until approx. 2038), STMicroelectronics US 9,135,681 (active until approx. 2033) | do not implement (R3) |
| D | low | Canon US 7,061,528, Qualcomm US 8,498,332, JP 2008-505523 old or inactive | only with R6 |

With the rules R1 to R6 (§19.5), A, B, C1 and D stay low.

**Side finding on the existing set:** ATI US 8,538,189 B2 is active (12th-year fee paid 2025), expiry approx. 16.12.2031, USA only. The claim describes a wavelet decomposition. It filters the high frequency adaptively with edge information "on the basis of the low-pass wavelet information". NLG takes the edge measure from the finished reconstructed, denoised Ŷ at full resolution, not from the smoothing stages c_l of the same decomposition. Own assessment: rather no hit, disputed with a broad interpretation, risk low to medium. Hence R1 applies.

**Guided filter:** The inventor search for He, Sun and Tang found no patent on the guided filter (only haze, matting etc.). This matches §12.3. The filter itself is free. However, a US patent (Cista) covers the application "Y guides UV in denoising" since 2026.

### 19.3 Findings

| No. | Holder | Priority | Status according to Google Patents | Link | Assessment | Content |
|---|---|---|---|---|---|---|
| US 12,671,781 B2 (= US 2025/0097367 A1) [A] | Cista System Corp. | 20.9.2023 | active until approx. 23.4.2044, US only | https://patents.google.com/patent/US12671781B2/en | high for C2 | Image to YUV, guided filter based on Y, denoise UV with it, convert back |
| US 11,216,912 B2 [A] | GoPro | 18.10.2017 | active until approx. 17.10.2038 | https://patents.google.com/patent/US11216912B2/en | medium to high for C3 | Weights per pair of subject and candidate from the luma of the surroundings, applied to chroma |
| US 11,810,269 B2 [A] | GoPro | 18.10.2017 | active until approx. 17.10.2038 | https://patents.google.com/patent/US11810269B2/en | medium for NLM | NLM weights from luma on chroma. Claim 15 iterates to the noise level |
| US 9,135,681 B2 [A] | STMicroelectronics | 9.9.2011 (IT) | active until approx. 18.3.2033 | https://patents.google.com/patent/US9135681B2/en | low to medium for C3 | Chroma low-pass with weights from luma and chroma difference, plus mixing factor from the dynamic ranges of Y, C₁, C₂ |
| US 8,538,189 B2 [A] | ATI Technologies | 14.11.2008 | active until approx. 16.12.2031, US only | https://patents.google.com/patent/US8538189B2/en | low to medium (existing set) | see §19.2 |
| US 9,641,820 B2 [Z] | Apple | 9/2015 | presumably active until approx. 2035, not checked | https://trea.com/information/advanced-multi-band-noise-reduction/patentgrant/a5211f4e-4795-4646-8301-85c0dd877805 | low | Pyramid, noise model per channel and band. Texture from luma plus blue criterion controls denoising and sharpening |
| US 9,667,842 B2 [A] | Apple | 30.8.2014 | expired | https://patents.google.com/patent/US9667842B2/en | prior art | locally adaptive noise model, separate for luma and chroma |
| US 8,711,249 B2 [A] | Sony | 29.3.2007 | expired | https://patents.google.com/patent/US8711249B2/en | prior art for B | Threshold per sub-band as a multiple of the noise predicted from the signal level |
| US 8,254,718 B2 [Z] | Microsoft | 15.5.2008 | expired | https://patents.google.com/patent/US8254718B2/en | prior art | Joint bilateral chroma with luma edges |
| US 7,868,950 B1 [A] | HP | 17.4.2006 | expired | – | none | Chroma on denoised luma, tied to compression |
| US 9,111,339 B1 [Z] | Marvell | 31.7.2013 | expired | – | none | – |
| US 8,498,332 B2 [S] | Qualcomm | approx. 2006 | inactive according to PatSnap, not checked | https://eureka.patsnap.com/patent-US8498332B2 | low | Change chroma in dark and white areas, luma threshold |
| US 7,061,528 B1 [S] | Camera manufacturer | approx. 1998 | expired by age | – | none | Color suppression with falling brightness |

### 19.4 Feature by feature

**Cista US 12,671,781 (C2).** Claimed is a guided filter based on Y for denoising UV. Dependent claims: denoised Y as guide, an edge map controls ε.

| Feature (paraphrased) | Cista | NLG rule 5c |
|---|---|---|
| Convert image to YUV | yes | yes (opponent colors Y, C₁, C₂) |
| Guided filter (local linear regression) with Y as guide on UV | yes | **no**: wavelet thresholds, no guided filter |
| Denoised Y as guide | dependent claim | only as edge measure for the threshold, not as the guide of a filter |
| Edge map controls ε | dependent claim | no (no ε) |
| Convert back | yes | yes |
| Proximity | | low when we comply with R2, C2 itself **high** |

**GoPro US 11,216,912 and US 11,810,269 (C3).** The patents apply weights per pixel pair from the luma of the surroundings to the chroma. Claim 15 of the second patent iterates to the noise level.

| Feature (paraphrased) | GoPro | NLG rule 5c |
|---|---|---|
| Weight per pair of subject and candidate pixel | yes | **no**: fixed B3 kernel |
| Weight from the luma of the surroundings | yes | no: Ŷ only shifts the threshold |
| Application to chroma | yes | yes |
| Iteration to noise level (claim 15, US 11,810,269) | yes | no: fixed number of stages |
| Proximity | | low when we comply with R3 |

**ATI US 8,538,189.**

| Feature (paraphrased) | ATI | NLG rule 5c |
|---|---|---|
| Wavelet decomposition | yes | yes (à trous) |
| Filter high frequency adaptively | yes | yes (soft threshold) |
| Edge information "on the basis of the low-pass wavelet information" | yes | **no**: edge measure from the finished reconstructed Ŷ at full resolution |
| Proximity | | low to medium, with R1 rather no hit. Disputed with a broad interpretation (own assessment) |

### 19.5 Design rules (P21)

1. **R1 (ATI).** The edge measure for the color comes only from the finished reconstructed Ŷ at full resolution, never from smoothing stages c_l or a low-pass band of a wavelet decomposition (neither of C₁/C₂ nor of Y). For the stages 16 and 32 too, e_l is the difference on Ŷ.
2. **R2 (Cista).** No guided filter (local linear regression a·Y + b) on C₁ and C₂ with Y or Ŷ as guide, not even as a sub-step.
3. **R3 (GoPro, STMicroelectronics).** No weights per pixel pair from the brightness on the color: no joint or cross-bilateral filter, no NLM, no patch similarity. Fixed kernel (B3) with a threshold modulated by Ŷ. No iteration to the noise level. No mixing factor from the dynamic ranges of Y, C₁ and C₂.
4. **R4 (Apple US 9,641,820).** The strength never depends on the hue (no blue or sky criterion) and is not coupled to sharpening.
5. **R5 (B).** Signal dependence only via the NoiseProfile (S·x + O) or the Anscombe transform or as a smooth function of Ŷ. No noise model from lens shading, tone curve or fusion strength per pixel. No 3D table signal → noise per color field.
6. **R6 (D).** Dampening near black only as a smooth function of Ŷ alone. No detection of dark or white areas with a threshold, no coupling to the sensor gain.

### 19.6 Prior art

Anscombe 1948. Generalized Anscombe transform (Starck, Murtagh, Bijaoui 1995, Mäkitalo, Foi 2013). Donoho and Johnstone 1994/95. Holschneider et al. 1989 and Starck, Murtagh 1994/2002 (à trous, B3 kernel). Tomasi and Manduchi 1998. Petschnigg et al. as well as Eisemann and Durand 2004 (joint bilateral). He, Sun, Tang (ECCV 2010, TPAMI 2013). Expired patents Microsoft US 8,254,718, Sony US 8,711,249, Apple US 9,667,842, HP US 7,868,950. Color suppression at low brightness dates from the 1990s (US 7,061,528). This gives no free pass against granted claims, but it shows that A, B and D are freely accessible technology.

### 19.7 Limits

Only Google Patents and a US-heavy web search. We did not query Espacenet, DEPATISnet and DPMAregister. The CN keyword search brought no usable hits. We did not search DE specifically. Google Patents answered toward the end with HTTP 503. We did not check the status of US 8,498,332, US 7,061,528 and US 9,641,820. We read the claims via a summarization tool. We should read claims 1 of ATI and Cista verbatim once in the PDF. Applications younger than 18 months are invisible. A negative search does not prove freedom to operate.

### 19.8 Sources

- Google Patents pages in §19.3
- PatSnap: https://eureka.patsnap.com/patent-US8498332B2
- trea.com: https://trea.com/information/advanced-multi-band-noise-reduction/patentgrant/a5211f4e-4795-4646-8301-85c0dd877805
- Guided filter paper: https://people.csail.mit.edu/kaiming/eccv10/index.html
- Google Patents inventor search "Kaiming He", "Jian Sun"

### 19.9 State in NLG (15.11.2026)

Rule 5c was implemented on 13.11.2026 and removed again on the same day (images looked softer, an intermediate stage with brightness 1 and only stronger color did not convince at the time). On 15.11.2026 we built it in again, with different values and for the color only. The occasion was a single frame of the front camera in very little light (SNR in the face about 1.5) with strong color confetti. The noise model was correct (measured σ 4.37·10⁻³, model 4.46·10⁻³). The denoising of the color was just too weak. The brightness stays at k = 1 (STRENGTH_NIGHT Y = 1.0). The color gets k = 8 at night instead of 2, seven à-trous stages (hole spacing up to 64, spots up to about 128 px) instead of four and the upper limit 6 instead of 1 for the noise measure, each blended with the night weight. The night weight comes as before from the median SNR via the NoiseProfile (smoothstep in log SNR between 8 and 2). Day images (weight 0) stay exactly unchanged. The user chose the strength from a comparison image. The share of pixels outside the reflectance gamut fell from 31.5 % to 14.0 %. We comply with the rules R1 to R6 (§19.5): edge measure only from the finished Ŷ, fixed B3 kernel, no guided filter, no weights per pixel pair, signal dependence only via the NoiseProfile. The denoising stays low in risk. The HDR night series (docs/16) uses only the SNR formula for the number of trailing frames and is not affected by it.

## 21. Short Search: Colored Bloom/Glow (19.11.2026)

Search log, not legal advice, no freedom-to-operate statement. Legal status according to Google Patents, not checked against the register. Evidence levels as §17: [A] claim read itself, [Z] abstract or description only, [S] search hit only.

### 21.1 Planned option

Additional and switchable. Bloom, glow and halation stay unchanged.

- **A "tinted":** The scattered share of the bloom gets an adjustable color T (normalized to Y = 1).
- **B "chromatic":** The option scales the radii of the Gaussian kernels per channel with fixed factors m_c.
- **C:** A and B together.

### 21.2 Result in brief

| Variant | Risk | Most important finding | Recommendation |
|---|---|---|---|
| A tinted | low | no claim found. Prior art (Unreal bloom tint, three.js bloomTintColors, Blender, Unity) | free, rules P23 |
| B chromatic | low | SK hynix US 2024/0185397 A1 (P19): kernel per color only in dependent claims, claim 1 requires a kernel from distance or color information | with conditions P23. Watch P19 |
| C A and B | low | as B | with conditions P23 |

### 21.3 Findings

| Number | Holder | Priority | Subject | Classification |
|---|---|---|---|---|
| US 7,414,625 B1 [S] | Microsoft | 2003 | Glow by blurring a selected region | expired |
| US 12,086,957 B2 [Z] (EP 4036842, status not checked) | Huawei | 23.10.2019, active until approx. 2041 | Reuse of the Gaussian intermediate result of an earlier image for the same class of bright regions | Rule 4 (§21.5). Read the claim yourself (P23) |
| US 12,694,604 [S] | – | – | learned bloom (neural network) | NLG has no network |
| Fujitsu WO 2011/111095 / JP 5413502 [Z] | Fujitsu | – | Halation from a 3D model | not relevant |
| US 12,147,148 B2 [Z] | – | – | Diffusion filter plus band-stop at the camera (hardware) | not relevant |

### 21.4 Prior art

Spencer et al., "Physically-Based Glare Effects for Digital Images" (SIGGRAPH 1995, bloom, wavelength-dependent halo). Kakimoto et al. (Pacific Graphics 2004). Ritschel et al., "Temporal Glare" (Eurographics 2009, spectral PSF from shares scaled by wavelength). Sapphire S_Glow ("Width Red/Green/Blue"). Unreal Engine 4 (Bloom1Tint … Bloom6Tint). three.js UnrealBloomPass (MIT, tint per mip level). This gives no free pass against granted claims, but it shows that A and B are freely accessible technology. We took no code over.

### 21.5 Design rules (P23)

1. T and m_c only from preset or control, never from the image content (no color of the source, no light source detection, no depth, no subject mask).
2. One kernel for the whole image, no dependence on the image position.
3. No boosting of saturated pixels. "only highlights" stays a selection above the threshold. Gaussian sum in image space, no region convolution in the frequency domain.
4. In the viewfinder, do not reuse blur intermediate results of earlier images by brightness classes.
5. No neural network, no measured profiles of real filters, no filter brand names.
6. If the option is off, bloom and glow stay bit-identical (test).

### 21.6 State in NLG (19.11.2026)

We built in variant A. We did not build in B and C. The controls `bloomTint` (strength 0 … 1, default 0 = off) and `bloomTintHue` (hue in degrees, default 30°) come only from control or preset. There is one kernel for the whole image, no boosting and no reuse of earlier images. Strength 0 is bit-identical to before (test `lens_bloom_tint`). Implementation: docs/13 §3.1. The neutral bloom (`bloomNeutral`, 0 … 1, default 0) is a fixed control: It mixes the scattered light toward the white of the scene light. This white comes from the illuminant of the baking or, in the viewfinder, from D65. Nothing comes from the image content, which corresponds to P23.

### 21.7 Limits

Only web search and individual Google Patents pages. We did not query Espacenet, DEPATISnet and registers. Still open: read the claim of US 12,086,957 and the status of EP 4036842 yourself (P23). A negative search does not prove freedom to operate.

## 22. Depth Map in the JPEG (GDepth, 9.12.2026)

The debug build writes the depth map into the JPEG as GDepth XMP (docs/37, `core/media/GDepth.kt`). GDepth is the Google depth map metadata of 2014 (spec under CC BY 4.0). This is our own technical assessment, not legal advice. We did not read the claims in the wording.

| Patent | Why the design avoids it |
|---|---|
| US 11,949,848 B2 (Dynamic Depth, active until 2040) | We do not write the Dynamic Depth format. We write only the older GDepth fields (`Format`, `Near`, `Far`, `Mime`, `Data`). |
| US 12,052,409 B2 | It claims a file with the original image, a depth map and an effect image. We do not write the original image (`GImage:Data`). The JPEG is the developed image with a depth map only. |

Rule: no Dynamic Depth, no original image in the file. Any such extension needs a new check of the claims.

## 23. Coma (9.12.2026)

The module `coma` (docs/48) applies a radially oriented, comet-shaped point spread function that grows with the distance from the image center, to all of the scene light of a single image. It has no light source detection and no threshold. Own search on 9.12.2026 (web search in standard and extended mode, Google Patents pages read for the hits; queries are listed in `modules/coma/README.md`). This is our own assessment of the publicly visible documents, not legal advice. We did not read all claims in the wording.

| Patent | Why it does not apply |
|---|---|
| US 6,900,841 B1 (Olympus, filed 2000) | Closest teaching: blur with selectable aberrations, coma as a confusion circle offset with the distance from the center, on an image with distance information. Expired (anticipated expiration 3 Jan 2020). Free to use. |
| US 10,255,664 B2 (Sony, active until about 2035) | Reproduces lens aberrations in a light-collection process on a multi-viewpoint image with PSF data per viewpoint and depth. The module uses a single image, no viewpoints, no PSF data, no depth. |
| US 12,039,631 B2 (Sony, active until about 2041) | An aberration table of converging ray vectors applied to a multi-view image with depth. The module has no multi-view input and no ray-vector table. |
| US 9,299,132, US 9,576,220, US 9,466,096 | Estimation and removal of spatially varying blur, not its synthesis. |
| Correction in the camera (US 8,451,339 family), lens designs and attachments (US 10,401,634, US 11,237,400, US 4,908,639), lithography simulation (US 5,798,838, US 8,027,813), flare rendering (EP 2702565), depth-driven portrait defocus (US 10,664,953, US 12,412,315) | Different subject: correction, hardware, flare, defocus from a depth map. |
| US 8,824,821 (light source detection) | Not touched. The module detects nothing. |

Result: no active patent was found whose claims cover this effect. The module follows the textbook Seidel coma (L. Seidel 1856, Born and Wolf).

Rule: no viewpoints or multi-view input, no aberration or ray-vector tables, no PSF look-up table from ray tracing, no light source detection. Any such extension needs a new check of the claims.
