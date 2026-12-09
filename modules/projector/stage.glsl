// Slide projection: factor on the output (linear sRGB, white D65).
// (a) Hotspot: k = 1 / (1 + h · ρ²)², ρ = distance from the frame center relative to the frame corner, h = hotspot ·
//     amount (cos⁴ law with tan²θ = h · ρ²; the corner gets 1/(1 + h)²).
// (b) Lamp: gain per channel exp(amount · warmth · ln g₃₂₀₀), g₃₂₀₀ = white of a Planck radiator at 3200 K relative to
//     D65 in linear sRGB, normalized to luminance 1 (pack_projector).
// (c) Screen: value noise on a grid of 20 µm on the film plus an octave at 1/2.3 of it, turned by 37° (half weight),
//     k · (1 + 0.06 · amount · att · (2n − 1)); att = min(1, 20 µm / µm per pixel) (average over a larger pixel).
// Frame: crop frame_w, frame_h centered in the output image (swapped in the rotated viewfinder), q in µm.
// Randomness: integer hash (lowbias32, Chris Wellons, hash-prospector, Unlicense), the same in the lab.
// mod_projector[0] = (on, amount, h, 0), [1] = (gain r, g, b, 0), [2] = (frame_w, frame_h, 0, 0)
const float PROJECTOR_SCREEN_UM = 20.0;
const float PROJECTOR_TEXTURE = 0.06;

uint projector_hash(uint x) {
    x ^= x >> 16;
    x *= 0x7feb352du;
    x ^= x >> 15;
    x *= 0x846ca68bu;
    x ^= x >> 16;
    return x;
}

float projector_rand(ivec2 c, uint s) {
    uint h = projector_hash((uint(c.x) * 73856093u) ^ (uint(c.y) * 19349663u) ^ projector_hash(s));
    return (float(h >> 8) + 0.5) * (1.0 / 16777216.0);
}

// Value noise 0 … 1 with smooth interpolation between the grid points
float projector_noise(vec2 q, uint s) {
    vec2 fl = floor(q);
    ivec2 i = ivec2(fl);
    vec2 t = q - fl;
    t = t * t * (3.0 - 2.0 * t);
    float a = projector_rand(i, s), b = projector_rand(i + ivec2(1, 0), s);
    float c = projector_rand(i + ivec2(0, 1), s), d = projector_rand(i + ivec2(1, 1), s);
    return mix(mix(a, b, t.x), mix(c, d, t.x), t.y);
}

vec3 projector_aging_color(vec3 c, vec2 px) {
    vec2 fr = f.mod_projector[2].xy;
    vec2 ts = lens_aspect();
    if ((ts.x >= ts.y) != (f.geo.x >= f.geo.y)) fr = fr.yx;
    vec2 q = (px - 0.5 * f.geo.xy) * f.geo.z;
    vec2 hf = 0.5 * f.geo.xy * fr * f.geo.z;  // half extents of the frame (µm)
    float e = 1.0 + f.mod_projector[0].z * dot(q, q) / dot(hf, hf);
    float k = 1.0 / (e * e);
    vec2 m = q / PROJECTOR_SCREEN_UM;
    vec2 m2 = 2.3 * vec2(0.8 * m.x - 0.6 * m.y, 0.6 * m.x + 0.8 * m.y);  // turned by 37° against the grid
    float n = (projector_noise(m, 3u) + 0.5 * projector_noise(m2, 4u)) / 1.5;
    float att = min(1.0, PROJECTOR_SCREEN_UM / max(f.geo.z, 1e-3));
    k *= 1.0 + PROJECTOR_TEXTURE * f.mod_projector[0].y * att * (2.0 * n - 1.0);
    return c * f.mod_projector[1].xyz * k;
}
