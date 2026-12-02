# 10 – Sharpening, Dynamics (HDR) and De-Halo

## 1. Principle: Where These Steps Sit in the Process

- **Never before the film.** The app neither sharpens the smartphone image digitally nor compresses it by tone mapping before it exposes the film. Otherwise halos and sharpening artifacts would arise "in the film" that no real negative would have.
- **Dynamics and sharpening belong to print, scan and output.** In analog times, people did this work here too: dodging and burning in the darkroom, contrast masks (unsharp masks) when copying slides, sharpening and dynamic-range compression in minilab scanners.
- **One exception is physically justified:** the compensation of the smartphone optics (§4.2). It restores the scene as sharp as a good 35 mm lens would render it. Afterwards, film and virtual lens determine the sharpness.

"HDR" has three meanings in NLG. The docs treat them separately:

| Meaning | Stage | Described in |
|---|---|---|
| **HDR capture:** several raw frames give a larger *linear* scene range, without tone compression | capture (before the film) | §2 |
| **Dynamic mapping:** The app brings the large range of a negative onto paper or display, locally adapted | print/scan | §3 |
| **HDR output:** file with extended brightness range (Ultra HDR, JPEG XL) | output | 09, §5.2 |

## 2. HDR Capture (Switchable)

| Method | Description | Use |
|---|---|---|
| **Burst of equal exposure, align and merge** (default) | The app aligns several deliberately tightly exposed raw frames tile by tile and averages them robustly (Hasinoff et al. 2016, "HDR+"). Highlights stay, and noise drops with √N. | **De-facto industry standard on smartphones.** All scenes |
| **Exposure bracketing** | The app merges frames with different exposures (e.g. −2/0/+2 EV) into a radiance map, weighted by signal-to-noise ratio (Debevec & Malik 1997, Robertson et al. 2003), with ghost suppression for motion | tripod, extreme contrasts |
| **Single frame** | one raw frame | tier B devices, motion |

The result is always `scene.linear`. The choice is under Settings → Saving (09). For computation, automatic choice and further methods (series with short highlight frames, night series), see docs/16.

## 3. Dynamic Mapping (Implemented in the Lab: `nlg.op.dynamics`)

### 3.1 Setting in the Presets

The dynamics is a value of the **output preset** (scan/print), because it is lab work. It does not change the "Original" status of the film (01, §2).

| Parameter | Meaning | Default |
|---|---|---|
| `algorithm` | method (§3.2) | **exposure fusion** |
| `strength` | 0 = purely photographic (film curve only), 1 = full local adaptation | Neutral-Scan 0, lab scans 0.35, print 0.2 |
| `detail` | preservation of local contrast | 1.0 |
| `dehalo` | de-halo on/off and strength (§5) | on, 1.0 |

You can additionally switch the method globally in the settings (09, group "Bild & Farbe" (image & color)). The strength remains a matter of the preset.

### 3.2 Methods

All methods work on the reconstructed log exposure `e` of the scan (02, §2.7), i.e. on densities as in the darkroom, not on finished RGB values. They change only the brightness (log luminance). The color ratio of the channels stays.

| Method | Principle | Strengths | Weaknesses |
|---|---|---|---|
| **Exposure fusion** (default) | The app generates several synthetic exposures from `e` (e.g. −2 … +2 EV) via the output curve. It merges them in a Laplacian pyramid with weights for contrast, saturation and good exposure (Mertens, Kautz & Van Reeth 2007). | **De-facto industry standard** of smartphone HDR rendering (also in HDR+), looks natural | halos on coarse pyramid levels → de-halo (§5) |
| **Local Laplacian filter** | Edge-preserving pyramid remapping (Paris, Hasinoff & Kautz 2011, fast version Aubry et al. 2014) | practically halo-free, very good detail control | more compute-intensive |
| **Bilateral (base/detail)** | log luminance → bilateral filter → compress base, preserve detail (Durand & Dorsey 2002) | classic, well controllable | gradient reversal at edges possible |
| **Guided filter (base/detail)** | like bilateral, with guided filter (He, Sun & Tang 2013) | fast, little gradient reversal | softer base |
| **Dodging (darkroom)** | contrast mask: subtract blurred log exposure, like unsharp mask or dodging at the enlarger | analog model, authentic for prints | strong halos without de-halo |
| **Global (Reinhard)** | global compression curve (Reinhard et al. 2002) | no halos, reference | no local adaptation |
| **Off** | film curve only | maximally authentic | – |

### 3.3 Implementation on the Device

- All methods work on the luminance at reduced resolution (base/weights at ¼ resolution). The app upscales the result edge-preservingly (§5.3). This keeps memory and energy small.
- Preview: exposure fusion with 3 synthetic exposures at ¼ resolution, cost < 2 ms per frame (07, §8). The other methods run only in development.

## 4. Sharpening (Switchable in the Settings)

### 4.1 Three Places, Three Purposes

| Place | Purpose | Default |
|---|---|---|
| **Optics compensation** (scene, before the film) | Deconvolution of the smartphone optics up to the sharpness of a good 35 mm system. Afterwards film MTF and virtual lens determine the sharpness | on, mild |
| **Scan/print sharpening** (print/scan) | Sharpening as in the lab. It also amplifies the grain, as with real lab scans | per output preset (Neutral-Scan off, lab scans on) |
| **Output sharpening** (output) | Compensation for the downscaling or the medium (screen/print) | screen, mild |

### 4.2 Methods

| Method | Principle | Where useful |
|---|---|---|
| **Off** | – | everywhere |
| **Unsharp mask (USM)** | `out = in + a · (in − G_r ⊛ in)`, luminance only, in a perceptually uniform space (log or L*), threshold against noise | scan, output |
| **Lab scanner levels** | USM with fixed radius at scanner scale and levels "low/standard/high", empirically calibrated on lab scans | scan (lab profiles) |
| **Edge-sparing ("Smart Sharpen")** | Sharpening weighted with an edge mask. The app computes the mask from the image **before the grain**. Only NLG can do that, because it knows the grain-free density. Flat areas and grain are not amplified | scan, output |
| **Deconvolution** | Richardson-Lucy (few iterations) or Wiener filter with known PSF. For optics compensation, the PSF is the calibrated PSF of the camera module. For the scan, it is film MTF × scanner | optics compensation, scan |
| **Output sharpening** | USM after downscaling; radius in output pixels, strength by target (screen/print matte/glossy) | output |

**Halo protection when sharpening:** The app limits the result to the local minimum and maximum of the 3×3 or 5×5 neighborhood of the input, with a small permitted overshoot. This prevents bright and dark fringes at edges (like "halo-free sharpening" in raw converters). Patent boundary: see docs/39 P9.

### 4.3 Settings (Addition to 09, Group "Bild & Farbe")

| Setting | Options | Default |
|---|---|---|
| Optics compensation | off / mild / strong | mild |
| Scan sharpening | like output preset / off / USM / edge-sparing / deconvolution | like output preset |
| Do not amplify grain | on/off | on |
| Output sharpening | off / screen / print matte / print glossy | screen |
| Strength | 0–2 | 1 |

## 5. De-Halo

### 5.1 Why Halos Arise

Local dynamic adaptation works with a blurred base or with weights on coarse pyramid levels. At a strong edge (bright sky next to a dark roof), the adaptation therefore runs softly *across* the edge. The app brightens the dark side too little near the edge and darkens the bright side too little. This produces bright fringes on the dark side and dark fringes on the bright side. The same happens when the app computes a gain map (Ultra HDR) at low resolution and simply upscales it.

### 5.2 Method (for All Dynamics Methods and HDR Outputs)

1. **Express the adaptation as a gain map.** Use the difference in log exposure instead of the finished image: `Δ(x) = e_local(x) − e(x)`.
2. **Smooth edge-preservingly:** Smooth `Δ` with a guided filter. The guide image is the input log luminance `e`. As a result, `Δ` becomes piecewise smooth *along* the image edges. On each side of an edge, the adaptation is nearly constant, and across the edge it jumps along. No fringe arises.
3. **Several scales:** Do step 2 at two to three radii (fine → coarse), so that large bright areas (sky, backlight) also stay halo-free.
4. **Gradient limiting:** At strong edges, the output may neither reverse the edge contrast nor raise it by more than a factor (1 + k) relative to the global mapping (k ≈ 0.1). The app takes back what exceeds that (no gradient reversal, no overshoots).
5. **Strength:** Blend between unprotected and protected result (`dehalo` 0–1).

### 5.3 Application to Gain Maps (Ultra HDR and Other HDR Outputs)

Files often store gain maps at ¼ resolution for memory reasons, and the viewer upscales them bilinearly. NLG therefore already computes them edge-preservingly:
- NLG generates the gain map with guided upsampling (joint bilateral or guided upsampling, guide image = SDR luminance at full resolution). It prefilters the map before saving, so that the bilinear upscaling of the viewer produces no fringes at edges.
- The same upscaling applies internally wherever the app computes base or weights at low resolution (§3.3).

### 5.4 Measuring Instead of Estimating

Test scenes: bright window in front of a dark wall, string lights in front of a night sky, backlit portrait. The measurement is the over- or undershoot (in L*) in a strip of 2–40 px next to each edge. Target with de-halo: < 1 L*. Without de-halo, the test logs the value for comparison.

## 6. Placement in the Roadmap

| Phase | Scope |
|---|---|
| 1 | exposure fusion + de-halo (§5.2), USM, output sharpening, burst merge |
| 2 | local Laplacian filter, guided/bilateral, dodging, edge-sparing sharpening, optics compensation, gain-map upscaling (§5.3), bracketing |
| 3 | lab scanner levels after measurement, deconvolution in the scan |

## 7. Literature

- S. W. Hasinoff et al. (2016): *Burst photography for high dynamic range and low-light imaging on mobile cameras.* SIGGRAPH Asia.
- P. Debevec, J. Malik (1997): *Recovering High Dynamic Range Radiance Maps from Photographs.* SIGGRAPH.
- T. Mertens, J. Kautz, F. Van Reeth (2007): *Exposure Fusion.* Pacific Graphics.
- S. Paris, S. W. Hasinoff, J. Kautz (2011): *Local Laplacian Filters.* SIGGRAPH. M. Aubry et al. (2014): *Fast Local Laplacian Filters.* ACM TOG.
- F. Durand, J. Dorsey (2002): *Fast Bilateral Filtering for the Display of HDR Images.* SIGGRAPH.
- K. He, J. Sun, X. Tang (2013): *Guided Image Filtering.* IEEE TPAMI.
- E. Reinhard et al. (2002): *Photographic Tone Reproduction for Digital Images.* SIGGRAPH.
