// Cell grain (docs/11 §3.1, mirror image of modules/grain/cells.py): the density of a pixel arises from the
// developed grains of its cell, counted from the grain process. There is no grain image that is blended in.
// Randomness: counter-based hash from cell, layer, sub-layer, purpose and image number (lowbias32).
// Source: lowbias32 by Chris Wellons, hash-prospector (https://github.com/skeeto/hash-prospector), Unlicense
// mod_grain[0] = (an, strength, monochrome, grain size), [1] = (image number, 0, 0, 0), [2 … 4] per layer: D-max coarse,
// D-max fine, mass coarse, mass fine (µm² · D), [5] split coarse/fine: x low, y high, z scale, w reversal film + 2 ·
// same grains per layer, [6] scale: x µm per pixel, y clump radius (µm), z cloud radius (µm), w grains per
// clump, [7] x share of grains common to the color layers (0 … 1, docs/11 §3.5)
uint grain_hash(uint x) {
    x ^= x >> 16;
    x *= 0x7feb352du;
    x ^= x >> 15;
    x *= 0x846ca68bu;
    x ^= x >> 16;
    return x;
}

uint grain_key(ivec2 c, uint stream) {
    return grain_hash((uint(c.x) * 1597334677u) ^ (uint(c.y) * 3812015801u) ^ grain_hash(stream));
}

float grain_next(inout uint st) {
    st = grain_hash(st + 0x9e3779b9u);
    return (float(st >> 8) + 0.5) * (1.0 / 16777216.0);
}

// Poisson number with mean m; the same random sequence as in the lab (monotonic in m)
float grain_poisson(float m, uint key) {
    m = max(m, 0.0);
    uint st = key;
    if (m >= 10.0) {
        float u1 = grain_next(st), u2 = grain_next(st);
        float z = sqrt(-2.0 * log(u1)) * cos(6.2831853 * u2);
        return max(floor(m + sqrt(m) * z + 0.5), 0.0);
    }
    float limit = exp(-m), prod = 1.0, count = 0.0;
    for (int i = 0; i < 40; ++i) {
        prod *= grain_next(st);
        if (prod <= limit) break;
        count += 1.0;
    }
    return count;
}

// Random stream from image number, layer, sub-layer (0 coarse, 1 fine) and purpose (0 parent points, 1 grains)
uint grain_stream(int layer, int sub, int purpose) {
    return (uint(f.mod_grain[1].x) * 64u + uint(layer * 8 + sub * 2 + purpose + 1));
}

// Share of the variance that remains per pixel after blurring the parent points (σ in pixels) (Σw², 7 × 7)
float grain_clump_var(float sp) {
    if (sp <= 0.25) return 1.0;
    float sw = 0.0, sw2 = 0.0;
    for (int i = -3; i <= 3; ++i) {
        float w = exp(-0.5 * float(i * i) / (sp * sp));
        sw += w;
        sw2 += w * w;
    }
    float one = sw2 / (sw * sw);
    return one * one;
}

// Parents independent per pixel: Poisson, with smoothed clumps (v < 1) normal with reduced variance
float grain_white(ivec2 c, float lam, float um, float v, uint stream) {
    float mean = lam * um * um;
    uint key = grain_key(c, stream);
    if (v >= 1.0) return grain_poisson(mean, key);
    uint st = key;
    float u1 = grain_next(st), u2 = grain_next(st);
    float z = sqrt(-2.0 * log(u1)) * cos(6.2831853 * u2);
    return max(mean + sqrt(v * mean) * z, 0.0);
}

// Parent points of the clumps in pixel c (expectation λ · L²)
float grain_parents(ivec2 c, float lam, float um, float clump_um, uint stream) {
    float area = um * um;
    if (clump_um < um) return grain_white(c, lam, um, grain_clump_var(clump_um / um), stream);
    float cu = 3.5449077 * clump_um;  // clump grid: √(4π) · σ ≥ 3.5 pixels
    vec2 g = (vec2(c) + 0.5) * um / cu - 0.5;
    vec2 g0 = floor(g);
    vec2 t = g - g0;
    t = t * t * (3.0 - 2.0 * t);
    float mean = lam * cu * cu, acc = 0.0, w2 = 0.0;
    for (int j = 0; j < 4; ++j) {
        ivec2 d = ivec2(j & 1, j >> 1);
        float w = (d.x == 1 ? t.x : 1.0 - t.x) * (d.y == 1 ? t.y : 1.0 - t.y);
        float v = grain_poisson(mean, grain_key(ivec2(g0) + d, stream));
        acc += w * (v - mean);
        w2 += w * w;
    }
    return max(lam + acc * inversesqrt(max(w2, 1e-6)) / (cu * cu), 0.0) * area;
}

// One grain population of a sub-layer: density of the developed grains (density λ, mass m) with development
// probability p, random stream from layer lay and sub-layer s
float grain_pop(ivec2 c, float p, float lam, float m, float n, float um, float clump, float sig, int radius,
                bool small, float shrink, bool clumped, float v_white, int lay, int s) {
    float area = um * um;
    uint s0 = grain_stream(lay, s, 0), s1 = grain_stream(lay, s, 1);
    float rate = n * p * grain_parents(c, lam, um, clump, s0);
    if (radius == 0) return grain_poisson(rate, grain_key(c, s1)) * m / area;
    if (small) {
        float cnt = grain_poisson(rate, grain_key(c, s1));
        float centre = clumped ? rate : n * p * lam * area;  // without clumps the parents average out as well
        return max(centre + (cnt - centre) * shrink, 0.0) * m / area;
    }
    float acc = 0.0, wsum = 0.0;
    for (int oy = -2; oy <= 2; ++oy) {
        for (int ox = -2; ox <= 2; ++ox) {
            if (abs(ox) > radius || abs(oy) > radius) continue;
            float w = exp(-0.5 * float(ox * ox + oy * oy) / (sig * sig));
            ivec2 cc = c + ivec2(ox, oy);
            float r = clumped ? rate : n * p * grain_white(cc, lam, um, v_white, s0);
            acc += w * grain_poisson(r, grain_key(cc, s1));
            wsum += w;
        }
    }
    return acc / wsum * m / area;
}

// Random stream of the grains that all color layers have in common (mod_grain[7].x, docs/11 §3.5)
const int GRAIN_SHARED_LAYER = 3;

// Density of a color layer with grain. d: grain-free density, c: pixel in the output image, lay: characteristics of the layer
// (x, y D-max coarse/fine; z, w mass coarse/fine), layer: number of the random stream, strength: grain strength,
// common_share: share of the grains from the common stream (0 … 1). Both parts have the same grain mass; their
// densities λ · (1 − a) and λ · a together give the same mean density and variance, the common grain is
// luminance grain instead of colorful speckle.
float grain_layer_density(float d, ivec2 c, vec4 lay, int layer, float strength, float common_share) {
    float sf = f.mod_grain[0].w;
    float um = max(f.mod_grain[6].x, 1e-3);
    // Grain mass independent of the resolution: photo and viewfinder show the same grain (since 2026-11-12 without the
    // reduction for fine pixels of 9.11., docs/11 §3.4)
    float q = strength * strength * sf * sf;
    float clump = f.mod_grain[6].y * sf, cloud = f.mod_grain[6].z * sf, n = max(f.mod_grain[6].w, 1e-3);
    float e = exp(-max(d, 0.0) / max(f.mod_grain[5].z, 1e-6));
    bool reversal = mod(f.mod_grain[5].w, 2.0) > 0.5;
    float share = f.mod_grain[5].y + (f.mod_grain[5].x - f.mod_grain[5].y) * (reversal ? 1.0 - e : e);
    float sig = cloud / um;
    int radius = sig <= 0.25 ? 0 : min(2, int(ceil(2.0 * sig)));
    // Cloud smaller than ¾ pixel: one cell, deviation as after a normalized 3×3 Gaussian averaging (speed)
    bool small = sig > 0.25 && sig < 0.75;
    float w1 = exp(-0.5 / (sig * sig));
    float shrink = (1.0 + 2.0 * w1 * w1) / ((1.0 + 2.0 * w1) * (1.0 + 2.0 * w1));
    bool clumped = clump >= um;
    float v_white = grain_clump_var(clump / um);
    float a = clamp(common_share, 0.0, 1.0);
    float outd = 0.0;
    for (int s = 0; s < 2; ++s) {
        float dmax = max(s == 0 ? lay.x : lay.y, 1e-6);
        float m = max((s == 0 ? lay.z : lay.w) * q, 1e-9);
        float lam = dmax / (m * n);
        float ds = s == 0 ? d * share : d * (1.0 - share);
        float p = clamp(ds / dmax, 0.0, 1.0);
        outd += max(ds - dmax, 0.0);  // density above D-max (push, adjacency effects) is kept without grain
        if (a < 1.0)
            outd += grain_pop(c, p, lam * (1.0 - a), m, n, um, clump, sig, radius, small, shrink, clumped, v_white,
                              layer, s);
        if (a > 0.0)
            outd += grain_pop(c, p, lam * a, m, n, um, clump, sig, radius, small, shrink, clumped, v_white,
                              GRAIN_SHARED_LAYER, s);
    }
    return outd;
}

// Grain on the density after color crossover and adjacency effects; px = pixel center in the whole output image
vec3 grain_negative_density(vec3 dens, vec3 log_h, vec2 px) {
    ivec2 c = ivec2(floor(px));
    if (f.mod_grain[0].z > 0.5) {
        dens = vec3(grain_layer_density(dens.g, c, f.mod_grain[2], 0, f.mod_grain[0].y, 0.0));
    } else {
        bool same = f.mod_grain[5].w > 1.5;
        float cs = same ? 0.0 : f.mod_grain[7].x;  // shared share of the color layers (docs/11 §3.5)
        dens.r = grain_layer_density(dens.r, c, f.mod_grain[2], 0, f.mod_grain[0].y, cs);
        dens.g = grain_layer_density(dens.g, c, f.mod_grain[3], same ? 0 : 1, f.mod_grain[0].y, cs);
        dens.b = grain_layer_density(dens.b, c, f.mod_grain[4], same ? 0 : 2, f.mod_grain[0].y, cs);
    }
    return dens;
}
