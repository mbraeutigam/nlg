// Lateral chromatic aberration (docs/33 §3.1, lab/nlglab/lateral_ca.py): each wavelength is imaged with its own
// magnification, displacement s · D(λ) · ((1 − m) · h · g(h) + m · R). Layer l sees the scene image smeared over the
// wavelengths, weighted with light source × sensitivity: in the photo n samples at most 1 px apart, each with the share
// of the layer in its interval and at the centroid of that share; in the viewfinder fixed samples from the same
// distribution. Geometry from the position in the scene image (uv, center 0.5): same in the viewfinder (rotated) and
// in the photo.
// mod_lateral_ca[0] = (on: 1, or 2 = one image for all layers (full single emulsion), s = strength · 1e-3,
// q = gradient (0 image height, 1 image height³), m = share of the
// decentered element); from LATERAL_CA_CDF and LATERAL_CA_MOM respectively 27 vec4 each: distribution over
// t = (D − lo)/(hi − lo) at 33 points and its first moment, layer l from index 36 · l (9 vec4 each); LATERAL_CA_LO,
// LATERAL_CA_HI: xyz range of D per layer, w range over all layers including the d line (D = 0); from LATERAL_CA_TAP
// 45 vec4: viewfinder samples per layer, precomputed on the CPU from the same distribution, in four steps with 2, 4, 8
// and 16 samples (two samples (D, weight) per vec4); layer l from index 15 · l, step k from sample 2^(k+1) − 2.
const int LATERAL_CA_CDF = 1, LATERAL_CA_MOM = 28, LATERAL_CA_LO = 55, LATERAL_CA_HI = 56, LATERAL_CA_TAP = 57;

float lateral_ca_r2(vec2 p) {  // image height² (corner = 1)
    vec2 asp = lens_aspect();
    vec2 d = (p - 0.5) * asp;
    return dot(d, d) / dot(0.5 * asp, 0.5 * asp);
}

float lateral_ca_tab(bool mom, int l, float t) {  // distribution (or moment) of layer l at t ∈ [0, 1], linear
    float x = clamp(t, 0.0, 1.0) * 32.0;
    int j = min(int(floor(x)), 31);
    int i0 = 36 * l + j, i1 = i0 + 1;
    int base = mom ? LATERAL_CA_MOM : LATERAL_CA_CDF;
    float a = f.mod_lateral_ca[base + i0 / 4][i0 % 4];
    float b = f.mod_lateral_ca[base + i1 / 4][i1 % 4];
    return mix(a, b, x - float(j));
}

vec2 lateral_ca_shift(vec2 p) {  // displacement in uv at D = 1
    vec2 asp = lens_aspect();
    float q = f.mod_lateral_ca[0].z, m = f.mod_lateral_ca[0].w;
    return f.mod_lateral_ca[0].y * ((1.0 - m) * (p - 0.5) * ((1.0 - q) + q * lateral_ca_r2(p))
                                    + m * vec2(length(0.5 * asp) / asp.x, 0.0));
}

// Share of the lateral CA at the image point: 0 as long as all displacements (all layers including the d line) together
// stay below LATERAL_CA_MIN_PX, 1 from LATERAL_CA_FULL_PX, soft in between (no seam). At 0 the image point computes as
// without and saves the three exposures in the image center.
const float LATERAL_CA_MIN_PX = 0.25, LATERAL_CA_FULL_PX = 0.5;
float lateral_ca_weight(vec2 v) {
    return smoothstep(LATERAL_CA_MIN_PX, LATERAL_CA_FULL_PX, length(v * vec2(textureSize(scene_tex, 0)))
                      * (f.mod_lateral_ca[LATERAL_CA_HI].w - f.mod_lateral_ca[LATERAL_CA_LO].w));
}

const float LATERAL_CA_MAX_STEP_PX = 1.0;  // photo: spacing of the samples at most 1 px
const int LATERAL_CA_MAX_TAPS = 48;        // photo: at most this many per layer
const float LATERAL_CA_VIEW_STEP_PX = 2.0; // viewfinder: step with spacings of at most 2 px (otherwise the largest, 16)
// Cap for displaced light (like CAP_REF/CAP_KNEE in lab/nlglab/lateral_ca.py): a sample whose Y lies above
// ref = max(Y of the image point, LATERAL_CA_CAP_REF) is lowered to ref + e·K/(e + K) at the same color
// (e = Y − ref). Downward likewise: if a sample lies more than LATERAL_CA_CAP_REF below Y of the image point (only
// possible brighter than white), the shortfall d beyond that is limited to d·K/(d + K); the gap is filled with the
// color of the image point.
const float LATERAL_CA_CAP_REF = 1.0, LATERAL_CA_CAP_KNEE = 1.0;
vec3 lateral_ca_cap(vec3 s, vec3 s0, float ref) {
    float y = max(s.y, 1e-12);
    if (y > ref) {
        float e = y - ref;
        return s * ((ref + e * LATERAL_CA_CAP_KNEE / (e + LATERAL_CA_CAP_KNEE)) / y);
    }
    float d = s0.y - s.y - LATERAL_CA_CAP_REF;
    if (d <= 0.0) return s;
    return s + s0 * ((d - d * LATERAL_CA_CAP_KNEE / (d + LATERAL_CA_CAP_KNEE)) / max(s0.y, 1e-12));
}

// Photo: n samples at most 1 px apart (2 … LATERAL_CA_MAX_TAPS). s0: scene at the image point (for the cap)
vec3 lateral_ca_layer(vec2 p, vec2 v, int l, vec3 s0) {
    float ref = max(s0.y, LATERAL_CA_CAP_REF);
    vec2 ts = vec2(textureSize(scene_tex, 0));
    float lo = f.mod_lateral_ca[LATERAL_CA_LO][l], span = f.mod_lateral_ca[LATERAL_CA_HI][l] - lo;
    float span_px = length(v * ts) * span;
    int n = clamp(int(ceil(span_px / LATERAL_CA_MAX_STEP_PX)) + 1, 2, LATERAL_CA_MAX_TAPS);
    vec3 acc = vec3(0.0);
    float c0 = 0.0, m0 = 0.0;
    for (int i = 1; i <= n; ++i) {
        float t1 = float(i) / float(n);
        float c1 = lateral_ca_tab(false, l, t1), m1 = lateral_ca_tab(true, l, t1);
        float wt = c1 - c0;
        if (wt > 1e-9) acc += wt * lateral_ca_cap(scene_xyz(p - (lo + span * (m1 - m0) / wt) * v), s0, ref);
        c0 = c1;
        m0 = m1;
    }
    return acc;
}

// Viewfinder: precomputed samples, step by the span of this image point
vec3 lateral_ca_layer_viewfinder(vec2 p, vec2 v, int l, vec3 s0) {
    float ref = max(s0.y, LATERAL_CA_CAP_REF);
    vec2 ts = vec2(textureSize(scene_tex, 0));
    float span = f.mod_lateral_ca[LATERAL_CA_HI][l] - f.mod_lateral_ca[LATERAL_CA_LO][l];
    float span_px = length(v * ts) * span;
    int n = span_px <= 2.0 * LATERAL_CA_VIEW_STEP_PX ? 2 : span_px <= 4.0 * LATERAL_CA_VIEW_STEP_PX ? 4
          : span_px <= 8.0 * LATERAL_CA_VIEW_STEP_PX ? 8 : 16;
    int base = 30 * l + n - 2;  // sample from which the step starts (per layer 2 + 4 + 8 + 16 = 30)
    vec3 a = vec3(0.0);
    for (int i = 0; i < 16; ++i) {
        if (i >= n) break;
        int j = base + i;
        vec4 t = f.mod_lateral_ca[LATERAL_CA_TAP + j / 2];
        vec2 dw = (j % 2 == 0) ? t.xy : t.zw;
        a += dw.y * lateral_ca_cap(scene_xyz(p - dw.x * v), s0, ref);
    }
    return a;
}

// Full single emulsion (wet plate, black-and-white infrared film, paper of the photo booth): one image. The displaced and
// smeared image replaces the light of all layers, and ca_w = 0 lets the core expose it once (photo and viewfinder exact,
// no fringes).
LensLight lateral_ca_single(LensLight L) {
    L.xyz = max(L.layer[0], vec3(0.0));
    L.layer[0] = L.layer[1] = L.layer[2] = L.xyz;
    L.ca_w = 0.0;
    return L;
}

// Each layer exposes its own image; applied with keep_light (difference to the undisplaced scene, never below the ratio form;
// film_common.glsl) onto the light after the lens (L.xyz): with light sources its softness stays (reads: scene.light).
// layers: compute this many layers (photo); the others keep L.xyz.
LensLight lateral_ca_scene_layers(LensLight L, vec2 p, vec2 px, int layers) {
    vec2 v = lateral_ca_shift(p);
    L.ca_w = lateral_ca_weight(v);
    if (L.ca_w > 0.0) {
        vec3 s0 = scene_xyz(p);
        bool single = f.mod_lateral_ca[0].x > 1.5;
        for (int l = 0; l < (single ? 1 : layers); ++l) L.layer[l] = keep_light(L.xyz, s0 + L.ca_w * (lateral_ca_layer(p, v, l, s0) - s0), s0);
        if (single) L = lateral_ca_single(L);
    }
    return L;
}

// Viewfinder (approximation): fixed samples, always all three layers (exposure_layers computes all three in the viewfinder)
LensLight lateral_ca_scene_layers_viewfinder(LensLight L, vec2 p, vec2 px, int layers) {
    vec2 v = lateral_ca_shift(p);
    L.ca_w = lateral_ca_weight(v);
    if (L.ca_w > 0.0) {
        vec3 s0 = scene_xyz(p);
        bool single = f.mod_lateral_ca[0].x > 1.5;
        for (int l = 0; l < (single ? 1 : 3); ++l) L.layer[l] = keep_light(L.xyz, s0 + L.ca_w * (lateral_ca_layer_viewfinder(p, v, l, s0) - s0), s0);
        if (single) L = lateral_ca_single(L);
    }
    return L;
}
