// Shared part of the film shaders (film.frag, halation_src.frag): uniforms, tables, exposure.
// Mirror image of lab/nlglab/preview.py (PreviewRenderer).

layout(set = 0, binding = 0) uniform sampler2D scene_tex;

layout(set = 1, binding = 0, std140) uniform Film {
    vec4 m0, m1, m2;       // scene (XYZ) → model RGB, rows
    vec4 expo;             // x s_min, y log10(h_white) + EV·log10 2, z input (0 XYZ, 1 sRGB camera), w output (0 linear, 1 sRGB)
    vec4 recip;            // x on, y strength, z log10 t, w log10 t_ref
    vec4 recip_range;      // x log E min, y log E max
    vec4 shift, gain, dfog, fog;  // D per layer; gain contains the contrast
    vec4 d_lo, d_hi;       // range of the curves in log10 H
    vec4 amax;             // axes of B (dye amount)
    vec4 out_kind;         // x 0 scan, 1 projection, 2 print copy, 3 B&W paper, 4 neutral; y 2^brightness; z stray light; w free
    vec4 scan_e_off;       // scan: 0.01·CC/γ + brightness·log10 2, w = spread of the look for keep_hue; projection: light filter 10^(0.01·CC)
    vec4 scan_curve;       // x black density, y k, z e0
    vec4 print_off;        // printing light points · 0.025
    vec4 p_lo, p_hi, p_amax;
    vec4 paper;            // B&W paper: times 00 and 5, γ hard, γ soft
    vec4 paper2;           // x D-max, y range of the table paper_view
    vec4 geo;              // x width, y height of the output image (px), z µm per pixel on the film
    // Graduated filter, light leak, multiple exposure, Sabattier and adjacency effects: modules/graduated, light_leak,
    // multi_exposure, sabattier_film, sabattier_paper, adjacency; dodge and burn: modules/dodge
    vec4 tile;             // strips (12 M3): xy origin of this pass in the output image (otherwise 0), z uv from pixel center
    vec4 strength;         // strength of the preset (docs/27): x 0 … 2 (1 = full preset, no reference; above that it amplifies)
    // Color crossover and lens (docs/33 N1): modules/crossover, lateral_ca, misregister, fringe, vignette
    // Wave N2 (docs/33): modules/misregister, aging, paper_texture, dust
    // Highlights, split toning and matte: modules/highlights, split_tone, matte
    // Neutral output (film "Standard", docs/45): rows of the matrix relative exposure → linear sRGB, neutral0.w a
    vec4 neutral0, neutral1, neutral2;  // neutral1.w: toneContrast (γ of the tone curve)
    // Camera calibration (docs/22 §6.1): correction per brightness step in log2 (xyz = R, G, B); range: x log2 Y of the
    // first step, y spacing of the steps, z count, w > 0.5 = on
    vec4 cam_corr[12];
    vec4 cam_corr_range;
    // Modules (generated from modules/, per module vec4 mod_<id>[n]); must be at the end of the block, corresponding to ModuleUbo in Ubo
#include "gen/module_uniforms.glsl"
} f;

// Light after the lens (hook scene.light) and, with lateral CA, the light of each layer (before clipping at 0).
// Computed once per pixel; exposure and the neutral reference of the strength (neutral_color) share it.
struct LensLight {
    vec3 xyz;
    float ca_w;      // weight of the lateral CA; 0 = off, layer unused
    vec3 layer[3];   // xyz + ca_w · (shifted − unshifted scene light) per layer
};

// Textures and one shared linear sampler (binding 19) instead of one sampler each: Metal allows at most 16
// samplers per shader (emulator on the Mac via MoltenVK). The macros give the familiar names as sampler2D/3D.
layout(set = 1, binding = 19) uniform sampler film_smp;

layout(set = 1, binding = 1) uniform texture3D a_lut_t;        // [m·33 + s][c1][c2]
#define a_lut sampler3D(a_lut_t, film_smp)
layout(set = 1, binding = 2) uniform texture2D a_reach_t;      // [m·64 + c1][c2]
#define a_reach sampler2D(a_reach_t, film_smp)
layout(set = 1, binding = 3) uniform texture2D d_curves_t;     // [layer][1024]
#define d_curves sampler2D(d_curves_t, film_smp)
layout(set = 1, binding = 4) uniform texture3D b_lut_t;        // [b][g][r]
#define b_lut sampler3D(b_lut_t, film_smp)
layout(set = 1, binding = 5) uniform texture2D recip_tab_t;    // [layer][512]
#define recip_tab sampler2D(recip_tab_t, film_smp)
// Bindings 6 and 7: module slots (formerly grain bank), assigned in gen/module_decls.glsl
layout(set = 1, binding = 8) uniform texture3D c_lut_t;        // print copy: [b][g][r]
#define c_lut sampler3D(c_lut_t, film_smp)
layout(set = 1, binding = 9) uniform texture2D print_curves_t; // print copy: [layer][1024]; neutral: relative exposure
#define print_curves sampler2D(print_curves_t, film_smp)
layout(set = 1, binding = 10) uniform texture2D paper_view_t;  // B&W paper: density → linear RGB [channel][1024]
#define paper_view sampler2D(paper_view_t, film_smp)
// Binding 11: module slot (formerly halation), assigned in gen/module_decls.glsl
// Bindings 12 … 17: module slots (formerly adjacency effects, graduated filter, light leak, dodge and burn, light sources and Mackie
// lines), assigned in gen/module_decls.glsl
// Depth map of the scene (read name scene.depth): relative inverse depth over the whole image, 1 = near, 0 = far, in
// the orientation of the input image; placeholder −1 = no depth map (FilmPass::set_scene_depth)
layout(set = 1, binding = 18) uniform texture2D depth_map_t;
#define depth_map sampler2D(depth_map_t, film_smp)

const float LN10 = 2.302585093;
const float LOG10_2 = 0.301029996;
const float S_FORM = 0.30;  // brightness of the spectral shape, like lab/nlglab/upsampling.py SHAPE_S
// Sensitivity of early plates on linear sRGB (sum 1), shared by the modules collodion and daguerreotype; like
// lab/nlglab/effects/plate.py W_BLUE, W_ORTHO. Analytic, not measured.
const vec3 PLATE_W_BLUE = vec3(0.00, 0.12, 0.88);   // silver halide without sensitizer: blue only
const vec3 PLATE_W_ORTHO = vec3(0.02, 0.48, 0.50);  // orthochromatic: blue and green, blind to red

// Sample point center: coordinate t ∈ [0, 1] over n values
float tc(float t, float n) { return (clamp(t, 0.0, 1.0) * (n - 1.0) + 0.5) / n; }

// Curve from a table (row row of rows, n sample points); as a macro, because composite samplers cannot be passed to
// own functions
#define curve(tab, t, row, n, rows) textureLod(tab, vec2(tc(t, n), (float(row) + 0.5) / (rows)), 0.0).r

vec3 srgb_to_linear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(0.04045, c));
}

vec3 linear_to_srgb(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(0.0031308, c));
}

const mat3 SRGB_TO_XYZ_L = mat3(0.4124, 0.2126, 0.0193, 0.3576, 0.7152, 0.1192, 0.1805, 0.0722, 0.9505);

vec3 scene_xyz(vec2 p) {
    vec3 c = textureLod(scene_tex, p, 0.0).rgb;
    if (f.expo.z < 0.5) return c;
    // Camera (sRGB-encoded, D65): linearize, to XYZ; white of the image = Y 1
    vec3 lin = srgb_to_linear(c);
    // Correction of the camera per channel by the brightness of the pixel, linear between the steps
    if (f.cam_corr_range.w > 0.5) {
        const float y = max(dot(lin, vec3(0.2126, 0.7152, 0.0722)), 1e-6);
        const float tr = (log2(y) - f.cam_corr_range.x) / f.cam_corr_range.y;
        const float t = clamp(tr, 0.0, f.cam_corr_range.z - 1.0);
        const int i = int(t);
        const int j = min(i + 1, int(f.cam_corr_range.z) - 1);
        // Below the first step of the table the correction fades out to zero over one step
        lin *= exp2(clamp(1.0 + tr, 0.0, 1.0) * mix(f.cam_corr[i].xyz, f.cam_corr[j].xyz, t - float(i)));
    }
    return SRGB_TO_XYZ_L * lin;
}

// Depth of the scene at the position p (uv of the input image): relative inverse depth, 1 = near, 0 = far; negative =
// no depth map. Modules that read it name scene.depth in reads and depth_when in their module.yaml.
float scene_depth(vec2 p) { return textureLod(depth_map, p, 0.0).r; }

// Light after a module that moves the scene (zoom, blur, distortion, coma, misregistration, lateral CA): g = moved scene,
// s = scene at the image point, xyz = light before the module. Earlier changes of the light are kept as the difference
// xyz + g − s. That difference can go below zero where the earlier light is softer than the scene (bloom next to a
// bright lamp): a black line at the edge. Lower limit per component: g · clamp(xyz / s, 0, 1), the earlier change as a
// ratio, never negative. Same value as the difference where the earlier change brightens (xyz ≥ s); components with
// s < 1e-12 (black or negative, e.g. linear sRGB of saturated colors) keep the difference.
vec3 keep_light(vec3 xyz, vec3 g, vec3 s) {
    vec3 d = xyz + g - s;
    vec3 lo = g * clamp(xyz / max(s, vec3(1e-12)), 0.0, 1.0);
    return mix(d, max(d, lo), step(vec3(1e-12), s));
}

// Small texture (¼ resolution) stretched onto the output image like ndimage.zoom(order=1) in the lab: corners on corners.
// px = pixel center in the output image.
vec2 quarter_coord(vec2 px, vec2 small) {
    vec2 i = px - 0.5;
    vec2 src = i * (small - 1.0) / max(f.geo.xy - 1.0, vec2(1.0));
    return (src + 0.5) / small;
}

// Modules (generated from modules/): module textures, NLG_VIEWFINDER and prototypes of the dispatchers hook_<stage>_<name> and
// of the chains chain_*. The definitions are included at the end of the file (gen/module_hooks.glsl), after all core functions.
#include "gen/module_decls.glsl"

// Exposure per layer (log10 H): A (model grid; graduated filter in the hook exposure.model) and reciprocity, like
// PreviewRenderer._expose.
// log_t: exposure time (log10 s) for the reciprocity.
vec3 expose_t(vec3 xyz, vec2 px, float log_t) {
    // A: model RGB, brightest channel, model grid (ln H at h_white = 1)
    vec3 rgb = max(vec3(dot(f.m0.xyz, xyz), dot(f.m1.xyz, xyz), dot(f.m2.xyz, xyz)), 0.0);
    int mi = rgb.r >= rgb.g ? (rgb.r >= rgb.b ? 0 : 2) : (rgb.g >= rgb.b ? 1 : 2);
    float s = rgb[mi];
    vec3 log_h;
    if (s > 1e-9) {
        float c1 = clamp(rgb[(mi + 2) % 3] / s, 0.0, 1.0);
        float c2 = clamp(rgb[(mi + 1) % 3] / s, 0.0, 1.0);
        float reach = textureLod(a_reach, vec2(tc(c2, 64.0), (float(mi) * 64.0 + c1 * 63.0 + 0.5) / 192.0), 0.0).r;
        float s_min = f.expo.x;
        float s_eff = min(S_FORM, reach);  // fixed spectral shape: exposure linear in the light (lab SHAPE_S)
        float x = clamp((s_eff - s_min) / (1.0 - s_min), 0.0, 1.0);
        float u = 0.5 - sin(asin(1.0 - 2.0 * x) / 3.0);
        vec3 coord = vec3(tc(c2, 33.0), tc(c1, 33.0), (float(mi) * 33.0 + u * 32.0 + 0.5) / 99.0);
        vec3 ln_h = textureLod(a_lut, coord, 0.0).rgb;
        // Hook exposure.model: ln H from the A-LUT (lut = coordinate); graduated filter: modules/graduated
        ln_h = hook_exposure_model(ln_h, coord, px);
        log_h = ln_h / LN10 + log(s / s_eff) / LN10 + f.expo.y;
    } else {
        log_h = vec3(-12.0);
    }

    // Reciprocity per pixel (difference to the sensitometer time)
    if (f.recip.x > 0.5) {
        float lo = f.recip_range.x, span = f.recip_range.y - f.recip_range.x;
        for (int i = 0; i < 3; ++i) {
            float ft = curve(recip_tab, (log_h[i] - log_t - lo) / span, i, 512.0, 3.0);
            float fr = curve(recip_tab, (log_h[i] - f.recip.w - lo) / span, i, 512.0, 3.0);
            log_h[i] -= f.recip.y * (ft - fr) * LOG10_2;
        }
    }
    return log_h;
}

vec3 expose(vec3 xyz, vec2 px) { return expose_t(xyz, px, f.recip.z); }

// Pixel center in the whole output image (strips: origin f.tile.xy); grain, masks and halation compute with it
vec2 global_px(vec2 frag) { return frag + f.tile.xy; }
// Offscreen (f.tile.z): uv exactly from the global pixel center. The interpolated uv differs in strips by
// floating-point rounding from the whole-image result; samples between the pixels (lateral CA) turn that into differences.
vec2 film_uv(vec2 uv, vec2 px) { return f.tile.z > 0.5 ? px / vec2(textureSize(scene_tex, 0)) : uv; }

// Lens (docs/33 N1): register offset and color fringing are the modules modules/misregister and modules/fringe in the hook
// scene.light, the vignette is the module modules/vignette in the hook exposure.light, the lateral CA the module
// modules/lateral_ca in the hook scene.layers; they use lens_aspect and XYZ_TO_SRGB_L. Geometry from the position in the
// scene image (uv, center 0.5): the same in the viewfinder (rotated) and in the photo. 4 digits like the lab
// (nlglab.scene_sample.XYZ_TO_SRGB); also used by neutral_color below.
const mat3 XYZ_TO_SRGB_L = mat3(3.2406, -0.9689, 0.0557, -1.5372, 1.8758, -0.2040, -0.4986, 0.0415, 1.0570);

vec2 lens_aspect() {
    vec2 ts = vec2(textureSize(scene_tex, 0));
    return ts / max(ts.x, ts.y);  // uv → axes of equal length
}

// Helpers shared by the modules (docs/49 MOD-13). Integer hash lowbias32 by Chris Wellons, hash-prospector
// (https://github.com/skeeto/hash-prospector), Unlicense; the same in the lab.
uint hash_u32(uint x) {
    x ^= x >> 16;
    x *= 0x7feb352du;
    x ^= x >> 15;
    x *= 0x846ca68bu;
    x ^= x >> 16;
    return x;
}

// Random number in (0, 1) per cell c and stream s (reticulation, uneven_dev, projector)
float rand_cell(ivec2 c, uint s) {
    uint h = hash_u32((uint(c.x) * 73856093u) ^ (uint(c.y) * 19349663u) ^ hash_u32(s));
    return (float(h >> 8) + 0.5) * (1.0 / 16777216.0);
}

// Value noise 0 … 1 with smooth interpolation between the grid points of rand_cell (uneven_dev, projector)
float value_noise(vec2 q, uint s) {
    vec2 fl = floor(q);
    ivec2 i = ivec2(fl);
    vec2 t = q - fl;
    t = t * t * (3.0 - 2.0 * t);
    float a = rand_cell(i, s), b = rand_cell(i + ivec2(1, 0), s);
    float c = rand_cell(i + ivec2(0, 1), s), d = rand_cell(i + ivec2(1, 1), s);
    return mix(mix(a, b, t.x), mix(c, d, t.x), t.y);
}

// R2 dither 0 … 1 per pixel from an integer hash of px (lens_ghosts, anamorphic, coma)
float r2_dither(vec2 px) {
    uvec2 ip = uvec2(px);
    return float((ip.x * 3242174889u + ip.y * 2447445413u) >> 8u) * (1.0 / 16777216.0);
}

// Crop fraction (frame_w, frame_h) turned like the scene image (rotated viewfinder: swapped)
vec2 frame_turned(vec2 fr) {
    vec2 ts = lens_aspect();
    return (ts.x >= ts.y) != (f.geo.x >= f.geo.y) ? fr.yx : fr;
}

// Hooks scene.source (scene light: modules/scene_optics with light sources and bloom, otherwise scene_xyz), scene.light
// (register offset, color fringing) and scene.layers (lateral CA: modules/lateral_ca fills L.layer and L.ca_w). Without a
// module in the hook scene.layers every layer equals L.xyz. layers: this many layers are needed by the caller (photo).
// Called only via the chain chain_scene.
LensLight lens_light(vec2 p, vec2 px, int layers) {
    LensLight L;
    L.xyz = hook_scene_light(hook_scene_source(p, px), p, px);
    L.ca_w = 0.0;
    L.layer[0] = L.layer[1] = L.layer[2] = L.xyz;
    return hook_scene_layers(L, p, px, layers);
}

// Exposure with the blocks in the exposure step: at the end the hook exposure.sum (multiple exposure 13 §4.1:
// modules/multi_exposure, then light leak 13 §5.4: modules/light_leak).
// px = pixel center in the output image.
// Exposure like chain_exposure(…, 3), with lateral CA in the photo but only for the first `layers` layers (rest 0).
// The halation needs only the red layer: with lateral CA two of three calls of expose() are dropped.
// The red layer is bit-identical to chain_exposure(…, 3).
vec3 exposure_layers(LensLight L, vec2 p, vec2 px, int layers) {
    vec3 xyz = L.xyz;
    vec3 log_h;
    if (L.ca_w > 0.0) {
        if (NLG_VIEWFINDER) {  // viewfinder: modules/lateral_ca has filled all three layers
            // Viewfinder (approximation): expose() is expensive, so only once; each layer additionally gets log10 of the
            // ratio of its model channel (shifted/unshifted). The photo keeps computing exactly per layer.
            // The hook acts only on the argument of expose(); the layer ratio computes with the unchanged
            // xyz. Exact for multiplicative modules (the factor cancels in the ratio), otherwise an approximation.
            log_h = expose(hook_exposure_light(xyz, p, px), px);
            vec3 m0 = max(vec3(dot(f.m0.xyz, xyz), dot(f.m1.xyz, xyz), dot(f.m2.xyz, xyz)), 1e-9);
            for (int l = 0; l < 3; ++l) {
                vec3 x = max(L.layer[l], vec3(0.0));
                float ml = max(l == 0 ? dot(f.m0.xyz, x) : l == 1 ? dot(f.m1.xyz, x) : dot(f.m2.xyz, x), 1e-9);
                log_h[l] += log(ml / m0[l]) / LN10;
            }
        } else {
            log_h = vec3(0.0);
            for (int l = 0; l < layers; ++l)
                log_h[l] = expose(hook_exposure_light(max(L.layer[l], vec3(0.0)), p, px), px)[l];
        }
    } else {
        log_h = expose(hook_exposure_light(xyz, p, px), px);
    }
    return hook_exposure_sum(log_h, px);  // hook exposure.sum: multiple exposure, light leak …
}

// D: gradation with push, contrast and creative uniforms
vec3 develop(vec3 log_h) {
    vec3 dens;
    for (int i = 0; i < 3; ++i) {
        float d = curve(d_curves, (log_h[i] + f.shift[i] - f.d_lo[i]) / (f.d_hi[i] - f.d_lo[i]), i, 1024.0, 3.0);
        dens[i] = f.fog[i] + f.dfog[i] + (d - f.fog[i]) * f.gain[i];
    }
    return dens;
}

// Random per cell (fixed, the same in viewfinder and photo); helper functions for the modules paper_texture and dust
float hash12(vec2 c) { return fract(sin(dot(c, vec2(127.1, 311.7))) * 43758.5453); }
float vnoise(vec2 q) {
    vec2 i = floor(q), t = fract(q);
    t = t * t * (3.0 - 2.0 * t);
    return mix(mix(hash12(i), hash12(i + vec2(1, 0)), t.x), mix(hash12(i + vec2(0, 1)), hash12(i + vec2(1, 1)), t.x), t.y);
}

// Keep the hue of very saturated colors in the shoulder (like lab hue.py keep_hue_log/keep_hue_lin).
// pc: output per channel, top: curve at the brightest channel, r: log10 of the ratio of each channel to the brightest (≤ 0),
// gam: slope of the curve at the gray card,
// spread: spreading of the distances in r by the look matrix of the film (max(saturation, 1)), only for the purity; 1 = without look
const float HUE_PURITY_LO = 0.75, HUE_PURITY_HI = 0.9; // like lab hue.py (2026-11-22, docs/45)
vec3 keep_hue(vec3 pc, float top, vec3 r, float gam, float strength, float spread) {
    float purity = 1.0 - pow(10.0, min(r.r, min(r.g, r.b)) / spread);
    float t = clamp((purity - HUE_PURITY_LO) / (HUE_PURITY_HI - HUE_PURITY_LO), 0.0, 1.0);
    float w = strength * t * t * (3.0 - 2.0 * t);
    return w > 0.0 ? pc + w * (top * pow(vec3(10.0), gam * r) - pc) : pc;
}

// B and output: density → output (linear) for scan, projection, print copy or B&W paper, like
// PreviewRenderer._film_and_output. Hooks print.ev (EV of the print: dodge and burn …), print.paper (paper density:
// paper Sabattier …) and print.color (output: highlights, split toning, matte …). paper_density_only: return only the
// paper density D before print.paper; sabattier_paper_src computes the first image p · D from it (input of the Mackie lines
// of the paper).
// True while neutral_color measures its gray reference: position-dependent print modules (dodge map, autochrome
// mosaic, Mackie lines of the paper Sabattier) then act as on a uniform area, as if the gray were measured once per
// frame (MOD-05).
bool grey_reference = false;

vec3 film_out(vec3 dens, vec2 px, bool paper_density_only) {
    vec3 q = dens / f.amax.xyz;
    vec4 val4 = textureLod(b_lut, vec3(tc(q.r, 33.0), tc(q.g, 33.0), tc(q.b, 33.0)), 0.0);
    vec3 val = val4.rgb;
    // EV on the exposure of the print or the reconstructed exposure, start 0 (dodge and burn: modules/dodge)
    float ev = hook_print_ev(0.0, px);
    vec3 outc;
    if (f.out_kind.x > 3.5) {  // neutral (film "Standard", docs/45): density → relative exposure → sRGB → tone curve
        vec3 rel = vec3(curve(print_curves, q.r, 0, 1024.0, 3.0), curve(print_curves, q.g, 1, 1024.0, 3.0),
                        curve(print_curves, q.b, 2, 1024.0, 3.0));
        vec3 lin = vec3(dot(f.neutral0.xyz, rel), dot(f.neutral1.xyz, rel), dot(f.neutral2.xyz, rel));
        vec3 c = max(lin * f.scan_e_off.xyz * f.out_kind.y, 0.0) / 0.18;
        float a = f.neutral0.w;
        float gc = f.neutral1.w;  // toneContrast: f(c) = a·c^γ / (1 + a·c^γ), slope at the gray card γ / (1 + a)
        vec3 cg = gc == 1.0 ? c : pow(c, vec3(gc));
        vec3 tone = a * cg / (1.0 + a * cg);
        float cm = max(c.r, max(c.g, c.b));
        float cmg = gc == 1.0 ? cm : pow(cm, gc);
        if (f.scan_curve.w > 0.0 && cm > 0.0)
            tone = keep_hue(tone, a * cmg / (1.0 + a * cmg), log(max(c, vec3(1e-12 / 0.18)) / cm) / LN10, gc / (1.0 + a),
                            f.scan_curve.w, 1.0);
        outc = (tone + f.out_kind.z) / (1.0 + f.out_kind.z);
    } else if (f.out_kind.x > 2.5) {  // B&W paper: four exposures (log10) → two emulsions → density → reflected light
        vec4 ex = pow(vec4(10.0), val4);
        float fe = exp2(ev);
        float h_hard = (ex.x * f.paper.x + ex.z * f.paper.y) * fe;
        float h_soft = (ex.y * f.paper.x + ex.w * f.paper.y) * fe;
        float dm = f.paper2.x;
        float d_h = dm / (1.0 + pow(max(h_hard, 1e-12), -f.paper.z));
        float d_s = dm / (1.0 + pow(max(h_soft, 1e-12), -f.paper.w));
        float d = dm * (1.0 - exp(-(d_h + d_s) / dm));
        if (paper_density_only) return vec3(d);
        d = hook_print_paper(d, px);  // Sabattier on the paper (modules/sabattier_paper) …
        float t = d / f.paper2.y;
        outc = vec3(curve(paper_view, t, 0, 1024.0, 3.0), curve(paper_view, t, 1, 1024.0, 3.0),
                    curve(paper_view, t, 2, 1024.0, 3.0)) * f.out_kind.y;
    } else if (f.out_kind.x < 0.5) {  // scan: reconstructed exposure e → output curve
        vec3 e = val + f.scan_e_off.xyz - ev * LOG10_2;
        vec3 d = f.scan_curve.x / (1.0 + pow(vec3(10.0), f.scan_curve.y * (e - f.scan_curve.z)));
        outc = pow(vec3(10.0), -d);
        if (f.scan_curve.w > 0.0) {
            float em = max(e.r, max(e.g, e.b));
            float top = pow(10.0, -f.scan_curve.x / (1.0 + pow(10.0, f.scan_curve.y * (em - f.scan_curve.z))));
            float x = pow(10.0, -f.scan_curve.y * f.scan_curve.z);
            float gam = f.scan_curve.x * LN10 * f.scan_curve.y * x / ((1.0 + x) * (1.0 + x));
            outc = keep_hue(outc, top, e - em, gam, f.scan_curve.w, f.scan_e_off.w);
        }
    } else if (f.out_kind.x < 1.5) {  // projection
        outc = (val * f.scan_e_off.xyz * f.out_kind.y + f.out_kind.z) / (1.0 + f.out_kind.z);
    } else {  // print copy: print copy log H → print curves → projection
        vec3 log_e = val + f.print_off.xyz + ev * LOG10_2;
        vec3 pa;
        for (int i = 0; i < 3; ++i)
            pa[i] = curve(print_curves, (log_e[i] - f.p_lo[i]) / (f.p_hi[i] - f.p_lo[i]), i, 1024.0, 3.0) / f.p_amax[i];
        vec3 lin = textureLod(c_lut, vec3(tc(pa.r, 33.0), tc(pa.g, 33.0), tc(pa.b, 33.0)), 0.0).rgb;
        outc = (lin * f.out_kind.y + f.out_kind.z) / (1.0 + f.out_kind.z);
    }
    return hook_print_color(outc, px);  // highlights, split toning, matte (modules/highlights, split_tone, matte) …
}

// Strength of the preset (docs/27 §4.1): neutral reference of the same scene without film color, gradation, grain and halation.
// XYZ → linear sRGB, soft curve with a soft roll-off (no hard clipping); mid-gray gets the same value
// as in the film at this exposure, so that the brightness does not jump when cross-fading.
vec3 neutral_color(LensLight L, vec2 uv, vec2 px) {
    const vec3 D65_GREY = vec3(0.9505, 1.0, 1.089) * 0.18;
    // Gray reference like the chain up to negative.develop, without negative.density and without aging
    // Without the position-dependent print modules (grey_reference), so their pattern does not reach the reference
    grey_reference = true;
    vec3 grey = film_out(chain_negative_develop(expose(D65_GREY, px), px), px, false);
    grey_reference = false;
    float g = clamp(dot(grey, vec3(0.2126, 0.7152, 0.0722)), 0.005, 0.9);
    // Lens stays (docs/27 §2); lateral CA: red, green, blue from the image of the red, green, blue layer.
    // Light from lens_light (like the exposure of the same pixel, not computed again); the modules in the hook
    // exposure.light (e.g. vignette) act here as in exposure_layers on the light before conversion to sRGB.
    vec3 lin = XYZ_TO_SRGB_L * hook_exposure_light(L.xyz, uv, px);
    if (L.ca_w > 0.0)
        for (int l = 0; l < 3; ++l) lin[l] = (XYZ_TO_SRGB_L * hook_exposure_light(L.layer[l], uv, px))[l];
    vec3 c = max(lin, 0.0) / 0.18;  // mid-gray = 1
    float a = g / (1.0 - g);                      // f(x) = a·x / (1 + a·x): f(1) = g, roll-off toward 1
    return a * c / (1.0 + a * c);
}

// Film with strength: mixed between reference and film in the encoded output (sRGB curve), uniform for the eye.
// At full strength without reference (bit-identical, no extra cost). Above 100 % further from the reference (look amplified).
vec3 film_with_strength(vec3 film, LensLight L, vec2 uv, vec2 px) {
    if (abs(f.strength.x - 1.0) < 0.001) return film;
    vec3 n = neutral_color(L, uv, px);
    vec3 m = mix(linear_to_srgb(max(n, 0.0)), linear_to_srgb(max(film, 0.0)), clamp(f.strength.x, 0.0, 2.0));
    return srgb_to_linear(max(m, 0.0));
}

// Module functions, dispatchers per hook and chains (generated from modules/), after all core functions: modules of the stages
// negative, print and aging may use develop, film_out, quarter_coord, hash12 …
#include "gen/module_hooks.glsl"
