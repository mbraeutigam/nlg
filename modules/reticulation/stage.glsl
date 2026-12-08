// Reticulation: the wrinkled gelatin forms a cellular network; the silver crowds into the ridges between the cells.
// Cellular pattern (one random point per cell, F1/F2 = distances to the nearest and second nearest point) on the film in
// µm (px · µm per pixel). Border distance e = (F2 − F1) / 2; line of half width 0.06 · cell, at least 0.7 px against
// aliasing (then weaker, the same mean density). Two networks: cell size and 0.43 · cell size at half weight.
// Density factor 1 + 0.5 · amount · b per layer: the extra density follows the local density.
// Randomness: integer hash (lowbias32), the same in the lab. Source of the hash: lowbias32 by Chris Wellons,
// hash-prospector (https://github.com/skeeto/hash-prospector), Unlicense.
// mod_reticulation[0] = (on, amount, cell size (µm), 0)
const float RETICULATION_GAIN = 0.5;
const float RETICULATION_LINE = 0.06;  // half width of the line as a fraction of the cell

uint reticulation_hash(uint x) {
    x ^= x >> 16;
    x *= 0x7feb352du;
    x ^= x >> 15;
    x *= 0x846ca68bu;
    x ^= x >> 16;
    return x;
}

// Random number in (0, 1) per cell c and stream s
float reticulation_rand(ivec2 c, uint s) {
    uint h = reticulation_hash((uint(c.x) * 73856093u) ^ (uint(c.y) * 19349663u) ^ reticulation_hash(s));
    return (float(h >> 8) + 0.5) * (1.0 / 16777216.0);
}

// Network of one cell size: line weight 0 … 1 at the location um (µm)
float reticulation_net(vec2 um, float cell, uint s) {
    vec2 q = um / cell;
    ivec2 ci = ivec2(floor(q));
    float f1 = 1e9, f2 = 1e9;
    for (int j = -1; j <= 1; ++j)
        for (int i = -1; i <= 1; ++i) {
            ivec2 c = ci + ivec2(i, j);
            vec2 pt = vec2(c) + vec2(reticulation_rand(c, s), reticulation_rand(c, s + 1u));
            float d = length(q - pt);
            if (d < f1) {
                f2 = f1;
                f1 = d;
            } else if (d < f2) {
                f2 = d;
            }
        }
    float e = 0.5 * (f2 - f1) * cell;
    float w0 = RETICULATION_LINE * cell, w = max(w0, 0.7 * f.geo.z);
    return w0 / w * (1.0 - smoothstep(0.0, w, e));
}

vec3 reticulation_negative_density(vec3 dens, vec3 log_h, vec2 px) {
    vec2 um = px * f.geo.z;
    float cell = f.mod_reticulation[0].z;
    float b = reticulation_net(um, cell, 1u) + 0.5 * reticulation_net(um, 0.43 * cell, 3u);
    return dens * (1.0 + RETICULATION_GAIN * f.mod_reticulation[0].y * b);
}
