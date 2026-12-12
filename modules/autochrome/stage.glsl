// Autochrome plate: random mosaic of dyed starch grains (orange-red, green, blue-violet) in front of a panchromatic
// reversal emulsion. Behind grain k the plate transmits F_k · t_k, t_k = dot(F_k, c) / dot(F_k, 1). Mosaic: jittered
// grid of cells grain_um in µm on the film (px · f.geo.z), nearest grain center among 3 × 3 neighbors, filter k and
// jitter from an integer hash (exact in GLSL and lab). Gaps (d2 − d1 small) are carbon black; AUTOCHROME_CARBON = 1 / mean
// coverage. AUTOCHROME_WHITE per channel keeps the mosaic average of white white. Grains below ~2 output pixels blend to
// the average Σ F_k F_kᵀ c / (3 · dot(F_k, 1)) (no aliasing); the viewfinder uses only the average.
// kind 1, 2 (réseau): regular screen of the same filters, each filter a third of the area, no gaps (README). Line
// screen: lines of width grain_um at 45°, filter (index of the line) mod 3. Grid screen: rows of red lines (width w)
// and rows of green and blue squares (2w × 2w), period 3w across the lines.
// mod_autochrome[0] = (on, amount, grain_um, kind)
int autochrome_screen(vec2 q, int kind) {
    if (kind == 1) return int(floor((q.x + q.y) * 0.70710678)) % 3;
    // phase (0.371, 0.618): rational image sizes otherwise put cell edges exactly on pixel centers, where GPU and lab
    // round to different sides
    vec2 g = q + vec2(0.371, 0.618);
    return int(floor(g.y)) % 3 == 0 ? 0 : 1 + int(floor(g.x * 0.5)) % 2;  // integer row index: no division by 3
}

const vec3 AUTOCHROME_F[3] = vec3[3](vec3(0.85, 0.35, 0.10), vec3(0.25, 0.75, 0.25), vec3(0.30, 0.20, 0.85));
const vec3 AUTOCHROME_WHITE = vec3(3.0 / 1.40, 3.0 / 1.30, 3.0 / 1.20);  // 1 / mean of the filters
const float AUTOCHROME_CARBON = 1.24;

uint autochrome_hash(ivec2 c, uint s) {  // finalizer of MurmurHash3 (public domain)
    uint h = uint(c.x) * 0x9E3779B1u + uint(c.y) * 0x85EBCA77u + s * 0xC2B2AE3Du;
    h ^= h >> 16u;
    h *= 0x85EBCA6Bu;
    h ^= h >> 13u;
    h *= 0xC2B2AE35u;
    h ^= h >> 16u;
    return h;
}

float autochrome_unit(uint h) { return float(h >> 8u) * (1.0 / 16777216.0); }

vec3 autochrome_average(vec3 c) {
    vec3 s = vec3(0.0);
    for (int k = 0; k < 3; ++k) s += AUTOCHROME_F[k] * (dot(AUTOCHROME_F[k], c) / dot(AUTOCHROME_F[k], vec3(1.0)));
    return AUTOCHROME_WHITE * s / 3.0;
}

vec3 autochrome_print_color(vec3 c, vec2 px) {
    float cell = f.mod_autochrome[0].z;
    vec3 ac = autochrome_average(c);
    float b = grey_reference ? 0.0 : smoothstep(1.5, 3.0, cell / f.geo.z);  // gray reference: average (MOD-05)
    if (b > 0.0) {
        vec2 q = px * f.geo.z / cell;
        int kind = int(f.mod_autochrome[0].w);
        if (kind > 0) {
            vec3 F = AUTOCHROME_F[autochrome_screen(q, kind)];
            vec3 line = AUTOCHROME_WHITE * F * (dot(F, c) / dot(F, vec3(1.0)));
            return mix(c, mix(ac, line, b), f.mod_autochrome[0].y);
        }
        ivec2 ci = ivec2(floor(q));
        float d1 = 1e9, d2 = 1e9;
        int k1 = 0;
        for (int j = -1; j <= 1; ++j)
            for (int i = -1; i <= 1; ++i) {
                ivec2 cc = ci + ivec2(i, j);
                vec2 pos = vec2(cc) + vec2(autochrome_unit(autochrome_hash(cc, 1u)), autochrome_unit(autochrome_hash(cc, 2u)));
                float d = length(q - pos);
                int k = int(autochrome_hash(cc, 3u) % 3u);
                if (d < d1) {
                    d2 = d1;
                    d1 = d;
                    k1 = k;
                } else if (d < d2) {
                    d2 = d;
                }
            }
        vec3 F = AUTOCHROME_F[k1];
        float cov = smoothstep(0.04, 0.12, d2 - d1);
        vec3 grain = AUTOCHROME_CARBON * cov * AUTOCHROME_WHITE * F * (dot(F, c) / dot(F, vec3(1.0)));
        ac = mix(ac, grain, b);
    }
    return mix(c, ac, f.mod_autochrome[0].y);
}

vec3 autochrome_print_color_viewfinder(vec3 c, vec2 px) {
    return mix(c, autochrome_average(c), f.mod_autochrome[0].y);
}
