// Halftone print on the output (linear sRGB). Ink area shares per slot C, M, Y, K from the output relative to the paper
// (magazine: CMY = 1 − c / paper with grey component replacement 0.8; comic: flat tints and solid black; else one or
// two inks from the luminance). Dot gain a + g · 4a(1 − a), g scaled with the ruling. Each ink is thresholded in its rotated screen cell:
// round dot of area a (a ≤ ½) or round hole of area 1 − a at the cell corner, line screen as a band, mezzotint as a
// threshold of value noise. Anti-aliased with a ramp of 1.5 px (cell size in pixels known, no fwidth). Inks overprint
// as transparent layers: paper · Π (1 − k_i (1 − ink_i)). A screen below 3 px per cell (viewfinder, small images)
// is enlarged to 3 px per cell, so the dots stay visible.
// mod_halftone[0] = (on, amount, cell (µm on the film), kind), [1] = (paper rgb, dot gain),
// [2 + i] = (ink reflectance rgb, angle), [6] = (offset ink 0 xy, ink 1 xy), [7] = (ink 2 xy, ink 3 xy) in cells
const float HALFTONE_PI = 3.14159265;
const float HALFTONE_GCR = 0.8;
const float HALFTONE_NOISE_SIGMA = 0.155;
const float HALFTONE_NOISE_SLOPE = 0.4;
const float HALFTONE_AA = 1.5;  // width of the anti-alias ramp (px)

float halftone_edge(float r, float d, float cpx) {
    return clamp((r - d) * cpx / HALFTONE_AA + 0.5, 0.0, 1.0) * clamp(2.0 * r * cpx, 0.0, 1.0);
}

// Round dot of area a around the cell centre (small a) and round hole of area 1 − a around the cell corner (large a),
// blended over a = 0.4 … 0.6 so the pattern changes continuously; line screen: band of width a or 1 − a
float halftone_spot(vec2 q, float a, float cpx, bool line) {
    vec2 g = fract(q) - 0.5;
    vec2 h = fract(q + 0.5) - 0.5;
    float dot_ = halftone_edge(line ? 0.5 * a : sqrt(max(a, 0.0) / HALFTONE_PI), line ? abs(g.y) : length(g), cpx);
    float hole = 1.0 - halftone_edge(line ? 0.5 * (1.0 - a) : sqrt(max(1.0 - a, 0.0) / HALFTONE_PI),
                                     line ? abs(h.y) : length(h), cpx);
    return mix(dot_, hole, smoothstep(0.4, 0.6, a));
}

// Mezzotint: ink where the grain noise is below t(a). The threshold stops at a = 0.03 and 0.97 (the logit is steep
// there); below and above, the coverage fades linearly to 0 and 1.
float halftone_grain(vec2 q, float a, float cpx) {
    float n = 0.6 * value_noise(q, 41u) + 0.4 * value_noise(2.03 * q, 43u);
    float ac = clamp(a, 0.03, 0.97);
    float t = 0.5 + HALFTONE_NOISE_SIGMA * log(ac / (1.0 - ac)) / 1.702;
    float k = clamp((t - n) * cpx / (HALFTONE_NOISE_SLOPE * HALFTONE_AA) + 0.5, 0.0, 1.0);
    k *= min(a / 0.03, 1.0);
    return 1.0 - (1.0 - k) * clamp((1.0 - a) / 0.03, 0.0, 1.0);
}

float halftone_tint(float x) {
    return 0.25 * smoothstep(0.065, 0.185, x) + 0.25 * smoothstep(0.315, 0.435, x) + 0.5 * smoothstep(0.69, 0.81, x);
}

vec3 halftone_aging_color(vec3 c, vec2 px) {
    float cpx = max(f.mod_halftone[0].z / f.geo.z, 3.0);  // a screen below 3 px per cell is enlarged to 3 px
    int kind = int(f.mod_halftone[0].w);
    vec3 paper = f.mod_halftone[1].xyz;
    float gain = f.mod_halftone[1].w;
    vec4 a = vec4(0.0);
    if (kind == 0 || kind == 5) {
        vec3 cmy = 1.0 - clamp(c / paper, 0.0, 1.0);
        float m = min(cmy.x, min(cmy.y, cmy.z));
        if (kind == 0) {
            float k = HALFTONE_GCR * m;
            a = vec4((cmy - k) / max(1.0 - k, 1e-4), k);
        } else {
            a = vec4(halftone_tint(cmy.x), halftone_tint(cmy.y), halftone_tint(cmy.z), smoothstep(0.8, 0.9, m));
        }
    } else {
        const vec3 lum = vec3(0.2126, 0.7152, 0.0722);
        float t = 1.0 - clamp(dot(c, lum) / dot(paper, lum), 0.0, 1.0);
        if (kind == 2) a = vec4(pow(t, 0.8), 0.0, 0.0, pow(t, 2.2));
        else a.w = t;
    }
    vec3 pat = paper;
    for (int i = 0; i < 4; ++i) {
        vec4 ink = f.mod_halftone[2 + i];
        bool solid = kind == 5 && i == 3;
        float ai = solid ? a[i] : clamp(a[i] + gain * 4.0 * a[i] * (1.0 - a[i]), 0.0, 1.0);
        if (ai > 0.0) {
            float k = ai;
            if (!solid) {
                vec4 o4 = f.mod_halftone[6 + i / 2];
                vec2 v = px / cpx + ((i & 1) == 0 ? o4.xy : o4.zw);
                float ca = cos(ink.w), sa = sin(ink.w);
                vec2 q = vec2(ca * v.x - sa * v.y, sa * v.x + ca * v.y);
                k = kind == 3 ? halftone_grain(q, ai, cpx) : halftone_spot(q, ai, cpx, kind == 4);
            }
            pat *= 1.0 - k * (1.0 - ink.xyz);
        }
    }
    return mix(c, pat, f.mod_halftone[0].y);
}
