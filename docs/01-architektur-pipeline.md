# 01 – Architecture & Plugin Pipeline

## 1. Layers

```
┌───────────────────────────────────────────────────────────────────┐
│ App (Kotlin, Jetpack Compose)                                     │
│   Viewfinder · Camera control (Camera2) · Gallery · Dev space     │
├───────────────────────────────────────────────────────────────────┤
│ Bridge (JNI, narrow: source + recipe in, image + progress out)    │
├───────────────────────────────────────────────────────────────────┤
│ NLG Engine (C++20, Vulkan 1.1 Compute)                          │
│   Preset resolution · Graph compiler · Scheduler · Tiling ·       │
│   Cache · Plugins (operators)                                     │
├───────────────────────────────────────────────────────────────────┤
│ Presets & Packs (data, signed, versioned)                         │
│   Films · Lenses · Papers · Scanners · Light sources · Filters    │
└───────────────────────────────────────────────────────────────────┘
            ▲ same engine
┌───────────┴───────────────────────────────────────────────────────┐
│ NLG Lab (desktop: Python reference model + engine build)        │
│   Datasheet digitization · Fit · Validation · Regression          │
└───────────────────────────────────────────────────────────────────┘
```

**Why C++/Vulkan:**
- Google deprecated RenderScript, and OpenCL is not guaranteed on Android. Vulkan Compute is available on all relevant devices.
- The same code runs on the desktop (Windows/Linux, macOS via MoltenVK). Calibration, regression tests and a later desktop program or plugin for image editors therefore use exactly the same computation path.
- Full control over memory (large images, tiling) and precision (fp16/fp32).
- Kotlin/Compose only handles the UI and camera control. The bridge is deliberately narrow so that the engine stays testable in isolation.

**Engine folders (`engine/src/`, since 21.11.2026):**

- `core/`: API layer on top (`engine.cpp`, `viewfinder_api.cpp`, `developer_api.cpp`, `crash.cpp`, `diag.h`).
- `viewfinder/`: the viewfinder only (flow, metering, camera calibration, frame diagnostics).
- `develop/`: photo development only (raw, merge, denoising, bokeh, output).
- `film/`: shared film layer for viewfinder and photo (packs, tables, passes, `FilmPass`, `OffscreenRenderer`, halation, light sources, viewfinder bokeh, control table). Until 21.11.2026 it was `preview/`. The namespace `nlg::preview` stays.
- `util/`: general helpers without film or camera knowledge (JSON, dither, `Mat3`, `parallel`, crypto, trace, `activity.h`).
- `vk/`: Vulkan base. `presets/`: references (refs), self-contained. `jni/`: Android binding.

Rule: `util/` ← `film/` ← `viewfinder/` and `develop/`. `core/` sits on top. Dependencies only go in this direction. `viewfinder/` and `develop/` do not know each other.

Remaining exceptions (files with mixed content, not split up):

- `film/film_pass.cpp` → `develop/output.h`: uses only `encode_srgb` (inline). Follow-up: move `encode_srgb` to `util/`.
- `film/view_bokeh.cpp` → `develop/bokeh.h`: viewfinder bokeh needs the lens model (`BokehOptions`, `BokehMask`, `signed_coc_px`, `bokeh_kernel`). It stays in `film/` because `film/film_extras.h` and the prepass `scene_optics` include it. Follow-up: split the lens model and core into a separate file in `film/`, then move `view_bokeh` to `viewfinder/`.
- `viewfinder/meter.cpp` and `viewfinder/viewfinder.cpp` → `develop/raw.h`: metering grid (`VIEW_GRID`, `grid_meter`) and `camera_to_xyz` respectively. Follow-up: move metering and the camera color matrix into a shared file in `film/` or `util/`.
- `vk/resources.cpp` and `viewfinder/viewfinder.cpp` → `core/diag.h`: small header without dependencies, implemented in `core/crash.cpp` (crash reports). Deliberately stays in `core/`.

`util/activity.h` names the phases of photo development, but it is a dependency-free, process-wide registry and therefore lives in `util/`.

## 2. Plugins, Presets, Recipes

The system has three levels:

| Level | What | Example |
|---|---|---|
| **Plugin** | a processing step with typed domains (§3) and a parameter schema | `nlg.op.grain`, `nlg.op.halation`, `nlg.op.bokeh`, `nlg.op.chromatic` |
| **Preset** | named, versioned assignment of values to a plugin chain | film simulation "Warm 400", lens "Norma 50", "Labor-Scan Natürlich" |
| **Recipe** | what happens to a photo: presets used, individual changes, seed, virtual camera | "Warm 400 with Norma 50, grain +20 %" |

**Every simulation is a preset.** A film simulation consists of about eight film plugins (exposure, reciprocity, halation, irradiation, development, interimage effects, dyes, grain). It refers to a default preset for print or scan (02, §6). A lens is a preset over the optics plugins (bokeh, glow, veil, color aberrations, distortion, vignetting, 03, §7). The measured data lives in the preset's values and not in the code.

**Every value can be changed individually.** A value is resolved like this, the later level wins:
```
Plugin default → Preset (incl. base presets) → own preset → change on the photo
```
- In the UI every value shows its origin and can be reset to the preset value.
- **Inheritance:** A preset can build on another one (`base:`) and only define differences. Example: "Kino Nacht 400 Halo" is "Kino Nacht 400" with different halation values.
- **Own presets:** Users save their changes as their own preset ("Mein Warm") that builds on the original.
- **Mixing via groups:** Every plugin instance belongs to a group (color & tones, exposure, halation, sharpness, grain, bokeh, color fringes, geometry …). A whole group can be taken from another preset, e.g. "color from Warm 400, grain from S/W neutral 400". The parameter schema checks compatibility (02, §7).
- **Transparency instead of prohibition:** If a value of the film or lens preset differs, the photo counts as "adjusted". The "Original" label and the reference to the authenticity report only apply to unchanged presets. Exposure and the values of scan or print (filtration, brightness) are lab work on a real negative and do not change the status (09, §4.4).

**Parameter schema:** For plugins that belong to a module, the schema comes from the `module.yaml` (`plugin_schema`, docs/46 §6). The schema itself still describes the core plugins (until Plan 4). Every parameter has type, unit, range, default, group and level (`basic` | `expert`).
- Physical units (µm on the film, EV, K, CC, density) keep values meaningful independent of output size and device.
- Types: number, vector (e.g. per layer), choice, switch, curve, spectrum, table and asset reference (`asset:…` for large data such as grain banks or PSF bases).
- `basic`: few controls per plugin (grain: strength, size). `expert`: all values, including the curve and spectrum editor.
- The app generates the UI elements from the schema automatically.

## 3. Domains: the Type System of the Pipeline

Every intermediate image carries a **domain** that defines what the values mean physically. Plugins declare which domain they work in. The graph compiler rejects everything that makes no physical sense. A bokeh plugin cannot sit behind the film curve. Grain cannot come before the exposure.

| Domain | Meaning | Values / unit | Channels |
|---|---|---|---|
| `raw.bayer` | Sensor mosaic after black-level subtraction | linear, normalized to white point | 1 (CFA) |
| `scene.linear` | Scene light: linear, **not** white-balanced, HDR (values > 1 allowed) | absolute XYZ, scaled to cd/m² | 3 |
| `scene.spectral` *(optional)* | Scene light in wavelength bands. Only arises when a wavelength-dependent optics block is active (color aberrations, 03 §6), and is usually merged directly with the exposure instead of being stored | relative radiance per band | 4–16 |
| `film.exposure` | Exposure of each emulsion layer | H in lx·s (linear) | 3–4 (B, G, R, optionally a 4th layer) |
| `film.density` | Density of the developed film | optical density | 3 (C, M, Y) or 1 (silver) |
| `print.density` | Density of the print material (paper, cinema print) | optical density | 3 |
| `output.linear` | display-referred, linear | Display P3 or BT.2020 linear, paper white = 1.0 | 3 |
| `output.encoded` | encoded output image | JPEG / HEIC / Ultra HDR / TIFF | – |

**Context metadata** that travels through the graph with the image:
- Frame geometry: virtual film format (mm) ↔ pixels, optical axis. With this, plugins can compute in physical units, e.g. "halation radius 0.2 mm".
- Exposure scale: conversion to lx·s, virtual time, aperture and ISO
- Light source: estimated spectral distribution (SPD) and its uncertainty
- Depth: disparity, confidence and matte (if present)
- Clipping mask: reconstructed highlights
- Seed for all random processes
- Capture metadata: device, camera module, focus distance, noise profile, color-aberration calibration

## 4. Extension Slots

| Slot | Domain (in → out) | Examples |
|---|---|---|
| SENSOR | `raw.bayer` → `raw.bayer` | **Remove lateral chromatic aberration** (before demosaicing), defective pixels, alternative merge methods |
| OPTICS | `scene.linear` → `scene.linear` or `scene.spectral` | remove residual color fringes, lenses, bokeh, glow, **add color aberrations**, diffusion filters, vignetting, flares |
| SPECTRAL *(modifier)* | acts on the exposure integral | light source, conversion and B/W filters (named by effect), yellowed glass |
| EXPOSURE | `film.exposure` → `film.exposure` | halation, irradiation, reciprocity, light leak, multiple exposure, edge printing |
| DEVELOPMENT | `film.exposure` → `film.density` → `film.density` | gradation, interimage effects, dyes, grain, push/pull, cross processing, aging, dust and scratches on the negative |
| PRINT/SCAN | `film.density` → `output.linear` | paper, cinema print, virtual scanner, slide projection, filtration |
| OUTPUT | `output.linear` → `output.linear` | frame layout, output sharpening |

Within the OPTICS slot a fixed physical order applies: first remove the smartphone lens, then apply the virtual lens. The details are in 03, §2. The color-aberration block `nlg.op.chromatic` is one plugin with two modes (`remove`/`add`) and is used in SENSOR and OPTICS (03, §6).

**Spectral modifiers** are not pixel operations. Light source, filter and glass tint change the exposure integral (`S'ᵢ(λ) = T_filter(λ) · T_glass(λ) · Sᵢ(λ)`). The compiler folds them into the exposure LUT, so they cost nothing at runtime.

**Principle: artifacts also arise where they arise physically.**
- *Dust on the negative* blocks light. It therefore appears **white** on the print and **black** on the slide. This happens automatically when dust is inserted as density in the DEVELOPMENT slot.
- *Light leak* comes from behind through the backing and hits the red-sensitive layer first. It is therefore exposure in the EXPOSURE slot and turns orange-red by itself.
- *Edge printing* is a latent image pre-exposed at the factory (own design, see 06). It enters in the EXPOSURE slot and goes through development and print.
- *Multiple exposure* is the sum of two exposures in `film.exposure`, not a layer blend mode.
- *Color fringes* of the virtual lens arise spectrally before the exposure. Their color follows from the sensitivity of the film.

## 5. Graph instead of Chain

A directed acyclic graph is built from the presets of a recipe. Usually it is a chain, but there are exceptions:
- Multiple exposure: two sources flow into one node.
- Auxiliary inputs: depth map, matte, clipping mask.
- Analysis passes: global statistics, e.g. the lab automatic "integration to gray" (02, §2.7), on a proxy image.

## 6. From Recipe to Execution (Graph Compiler)

1. **Resolve presets:** Load presets and their base presets, apply group takeovers and changes (precedence from §2). The result is a list of plugin instances with final values. If a pinned version is missing, there is an error. Old versions stay in the packs so that old recipes re-render identically.
2. **Check:** Domains, required metadata (bokeh needs a depth map, for example), value ranges and compatibility of mixed groups.
3. **Spectral folding:** Light source × glass × filter × layer sensitivities → exposure LUT (02, §2.1). If the color-aberration block is active, the spectral path is built instead (02, §2.2).
4. **Distribute responsibilities** where two plugins could cover the same effect, e.g. longitudinal chromatic aberration between the bokeh renderer and the color-aberration block (03, §6.4).
5. **Operator fusion:** Consecutive pointwise operators of the same domain are merged into one compute pass. The same applies to color aberration with exposure and to development with interimage effects.
6. **Preview baking:** Pointwise sections are baked into 3D LUTs with a log shaper for HDR input. An automatic error check compares them with the exact path (target: ΔE2000 on average < 0.5). If the user changes a value, only the affected LUT is rebaked.
7. **Spatial planning:** The support radius of each spatial operator (in mm on the virtual film → px) determines tile size and halo. Large radii (halation, large bokeh circles) run via a pyramid or FFT.
8. **Analysis passes:** Operators with global needs compute first on a proxy (~1 MP) and supply parameters for the main run.
9. **Cache plan:** Every node gets a hash from input hash, resolved values and plugin version. If the user only changes the grain, recomputation starts at the grain node.

## 7. Quality Levels

| Level | Purpose | Resolution | Budget | Simplifications |
|---|---|---|---|---|
| `preview` | Viewfinder | ~1080p | ≤ 33 ms/frame | baked LUTs, grain from texture banks, bokeh at half and halation at ¼ resolution, 4–6 spectral bands |
| `interactive` | Dev space, controls | 2–4 MP proxy | ≤ 150 ms per change | exact color path, simplified grain |
| `final` | Export | full resolution | seconds, in the background | everything exact, fp32 |

Every plugin implements all three levels or falls back to its `final` implementation on the proxy.

## 8. Memory, Tiling, Precision

- A 50 MP image takes 800 MB in fp32 RGBA, so **tiling is mandatory**. The default is 1024 × 1024 px plus halo. Intermediate images run in fp16 where the error check allows it.
- Density and log domains stay in fp32, otherwise banding appears in the shadows.
- Memory budget during final rendering: < 1.5 GB peak. The tile size depends on the available memory.
- **Tile borders must be invisible.** Random numbers depend on image coordinates (counter-based RNG, e.g. Philox), not on tiles. A test renders with two tile sizes and compares.

## 9. Plugin Implementations

| Kind | Content | Example |
|---|---|---|
| **Built-in plugin** | C++ operator with Vulkan kernels, part of the app | all film and optics plugins, print, scan |
| **Shader plugin** | own compute kernel (SPIR-V) with a fixed ABI (§11), delivered via pack | effect that does not yet exist as a built-in plugin |

A new film or a new lens is a preset. It needs **no new code and no app update**, only a pack with preset and data. Shader plugins are the exception for truly new effects.

**Built-in plugins (start):**
- *Core / raw:* linearization, shading, merge, demosaicing, highlight reconstruction, denoising, color space, light source estimation
- *Optics:* `chromatic`, `bokeh`, `glow`, `veil`, `diffusion`, `vignette`, `distortion`, `field-mtf`, `flare`
- *Film:* `film-exposure`, `reciprocity`, `halation`, `irradiation`, `develop`, `interimage`, `dyes`, `grain`, `light-leak`, `multi-exposure`, `edge-print`, `dust`
- *Creative blocks (13):* `nlg.mod.filter`, `graduated`, `starburst`, `anamorphic`, `perspective`, `pinhole`, `stack`, `sandwich`, `silver-retention`, `cross-process`, `aging`, `paper-bw`, `dodge-burn`, `toning`, `second-exposure`
- *Print/scan:* `print`, `scan`, `projection`
- *Output:* `display-transform`, `frame`, `output-sharpen`

**Building blocks underneath:** matrix, 1D curves (monotone splines), 3D LUT with shaper, spectral integration and band decomposition, warp per band, convolution (separable, direct, FFT, eigen-PSF), Gaussian/Laplace pyramid, grain generator, blending/masking, statistics/analysis.

## 10. Packs & Presets

```
film-warm.nlgpack            (ZIP)
├── manifest.yaml
├── presets/warm200.yaml  warm400.yaml  warm800.yaml
├── data/                        spectra, curves, dyes, MTF (CSV)
├── data/grain/banks/*.ktx2      precomputed grain textures for the preview
├── shaders/*.spv                only for shader plugins
├── preview/*.webp               example images for the UI
└── SIGNATURE                    Ed25519 over all files
```

```yaml
# manifest.yaml (pack level)
pack: nlg.pack.film-warm
version: 1.3.0
minAppVersion: 1.4.0
presets: [presets/warm200.yaml, presets/warm400.yaml, presets/warm800.yaml]
requiresPlugins:                 # built-in plugins with a compatible major version
  - nlg.op.film-exposure@^2
  - nlg.op.develop@^2
  - nlg.op.grain@^2
  # …
confidence: high                 # high | medium | reconstruction. Provenance details only in the internal lab database (06)
```

```yaml
# General preset structure (full examples: film 02 §6, lens 03 §7)
preset: nlg.film.warm400     # stable ID; it stays on renaming, only name changes
version: 1.3.0
kind: film                       # film | lens | paper | scanner | illuminant | filter | look
name: "Warm 400"
base: null                       # optional: preset this one builds on
chain:                           # plugin instances in order, with values
  - plugin: nlg.op.grain@^2
    group: grain
    values: { strength: 1.0, sizeFactor: 1.0, layers: asset:data/grain/layers.yaml }
  # …
defaults: { output: nlg.scan.neutral }
```

## 11. Shader Plugin ABI (Draft)

Besides the SPIR-V, a shader plugin brings its own parameter schema. Its values can be set in presets like all others and changed by the user.

```glsl
#version 450
// NLG shader plugin ABI v1: input and output domain are in the plugin manifest.
// The shader receives a tile including halo.
layout(local_size_x = 16, local_size_y = 16) in;

layout(set = 0, binding = 0, rgba32f) uniform readonly  image2D uSrc;
layout(set = 0, binding = 1, rgba32f) uniform writeonly image2D uDst;

layout(set = 0, binding = 2) uniform Frame {
    ivec2 tileOrigin;     // tile position in the whole image (px)
    ivec2 imageSize;      // whole image (px)
    ivec2 halo;           // halo width of the tile (px)
    vec2  mmPerPixel;     // virtual film format → physical sizes
    uint  seed;
} uFrame;

layout(push_constant) uniform Params {   // generated from the parameter schema
    float strength;
} uParams;

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(p, imageSize(uDst)))) return;
    vec4 v = imageLoad(uSrc, p + uFrame.halo);
    // … effect …
    imageStore(uDst, p, v);
}
```

## 12. Engine-Internal Plugin Interface (C++)

```cpp
enum class Domain { RawBayer, SceneLinear, SceneSpectral, FilmExposure, FilmDensity,
                    PrintDensity, OutputLinear, OutputEncoded };

enum class Support { Pointwise, Local, Global, Pyramid };

struct OpDesc {
    std::string id;                    // "nlg.op.halation"
    SemVer version;
    std::vector<PortDesc> inputs;      // domain, channels, minimum precision
    std::vector<PortDesc> outputs;
    Support support;
    QualityTiers tiers;                // preview / interactive / final
    ParamSchema params;                // type, unit, range, default, group, basic/expert
    std::vector<MetaKey> requires;     // DepthMap, FrameGeometry, Seed, …
};

class Operator {
public:
    virtual ~Operator() = default;
    virtual OpDesc describe() const = 0;
    // Once per compilation with the resolved values: prepare LUTs, kernels, PSF basis, compute halo.
    virtual PreparedOp prepare(const CompileContext&, const ResolvedValues&) = 0;
    // Per tile: record Vulkan dispatches.
    virtual void record(CommandRecorder&, const PreparedOp&, const TileIO&, Quality) const = 0;
};
```

## 13. Recipe (Non-Destructive)

The app stores the recipe as a sidecar file and additionally embeds it as XMP in the DNG. The recipe pins presets with a version and fixes the seed. The same recipe thus yields the same image even after app updates. The recipe stores changes as the path `preset-role/group.value`.

```json
{
  "recipeVersion": 1,
  "source": { "dng": "NLG_0042.dng", "mergedFrames": 8 },
  "virtualCamera": { "format": "135", "focalLengthMm": 58, "aperture": 2.0,
                     "shutterS": 0.008, "exposureCompEv": 1.0 },
  "illuminant": { "mode": "auto" },
  "sensor": [
    { "plugin": "nlg.op.chromatic@1.0.0", "values": { "mode": "remove", "source": "calibration+auto" } }
  ],
  "presets": {
    "lens":   "nlg.lens.norma50@1.0.3",
    "film":   "nlg.film.warm400@1.3.0",
    "output": "nlg.scan.lab-natural@1.0.0"
  },
  "groupsFrom": { "film/grain": "nlg.film.bwneutral400@1.1.0" },
  "overrides": {
    "film/grain.strength": 1.2,
    "lens/color-fringes.lateral.maxUm": 0
  },
  "seed": 3141592653,
  "status": "adjusted"
}
```

## 14. Security & Distribution

- The **Google Play policies** prohibit loading executable code (dex, jar, .so) from outside Play. Packs therefore contain only presets, data and GPU shaders without access to Android APIs, files or network. Check against the policy valid at that time before launch.
- Only **signed packs** are loaded (Ed25519). At first only our own key signs, later also approved developer keys. Users' own presets contain only values and references and need no signature.
- Shaders are validated (`spirv-val`), run with `robustBufferAccess` and have access only to bound resources.
- **GPU watchdog:** Third-party shaders get a limited tile size and a time limit per pass. On `VK_ERROR_DEVICE_LOST` the plugin is disabled and the image is rendered without this plugin, with a notice.
- Delivery: base packs ship in the app, further ones come via Play Asset Delivery or our own CDN.

## 15. Test Strategy

- **Parity:** Engine against the Python reference model (float64). Target: ΔE2000 on average < 0.5 and maximum < 1.5 on the test image set.
- **Golden images** per preset version. Every engine change re-renders the reference set. Deviations raise an alarm.
- **Preset resolution:** Inheritance, group takeover and changes deterministically yield the same values. Unchanged presets must keep the status "Original".
- **Value robustness:** Every control is rendered over its whole range (fuzzing). No NaNs, no crashes and no tile edges are allowed.
- **GPU matrix:** Adreno, Mali/Immortalis, Xclipse and PowerVR, because fp16 behavior differs.
- **Tile and determinism tests** (see §8).
