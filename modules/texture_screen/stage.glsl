// Texture screen: density structure t (mean about 0) of a screen in contact with the paper, as EV onto the print:
// ev − a · t, a = amount · att, att = smoothstep(1.5, 3, P / µm per pixel) (the structure averages out below about
// 2 pixels per thread). Coordinates x, y in µm on the film, P = thread spacing. With s(v) = sin(π v) (argument reduced
// by fract):
// canvas: plain weave, w(v) = s(v)² (thread profile), over o = ½ + ½ s(x/P) s(y/P) (which thread lies on top, a smooth
//   checkerboard), t = w(x/P) (½ + ½ o) + w(y/P) (1 − ½ o) − ¾.
// linen: the same weave at 0.6 P, each thread thicker or thinner along its length: weights 0.6 + 0.8 n with value noise
//   n along the thread (cells of 1 × 6 threads).
// etching: two sets of lines at ±45°, u = (x ± y) / (√2 P) + ½ n (wavy), t = s(u₁)⁴ + s(u₂)⁴ − ¾.
// A fractional kind mixes the two neighbouring structures. Gray reference (MOD-05): no structure.
// mod_texture_screen[0] = (on, amount, kind, P in µm)
const float TEXTURE_SCREEN_PI = 3.14159265358979;

float texture_screen_s(float v) { return sin(2.0 * TEXTURE_SCREEN_PI * fract(0.5 * v)); }

float texture_screen_weave(vec2 g, float wx, float wy) {
    float sx = texture_screen_s(g.x), sy = texture_screen_s(g.y);
    float o = 0.5 + 0.5 * sx * sy;
    return sx * sx * wx * (0.5 + 0.5 * o) + sy * sy * wy * (1.0 - 0.5 * o) - 0.75;
}

float texture_screen_t(int k, vec2 q, float pitch) {
    if (k == 0) return texture_screen_weave(q / pitch, 1.0, 1.0);
    if (k == 1) {
        vec2 g = q / (0.6 * pitch);
        float nx = value_noise(vec2(g.x, g.y / 6.0), 91u), ny = value_noise(vec2(g.x / 6.0, g.y), 92u);
        return texture_screen_weave(g, 0.6 + 0.8 * nx, 0.6 + 0.8 * ny);
    }
    vec2 g = q / pitch;
    float n = value_noise(g / 4.0, 93u);
    float a = texture_screen_s((g.x + g.y) * 0.70710678 + 0.5 * n);
    float b = texture_screen_s((g.x - g.y) * 0.70710678 + 0.5 * n);
    a *= a;
    b *= b;
    return a * a + b * b - 0.75;
}

float texture_screen_print_ev(float ev, vec2 px) {
    if (grey_reference) return ev;  // gray reference of the strength: no structure (MOD-05)
    vec4 h = f.mod_texture_screen[0];
    float att = smoothstep(1.5, 3.0, h.w / f.geo.z);
    if (!(att > 0.0)) return ev;
    vec2 q = px * f.geo.z;
    int k0 = min(int(floor(h.z)), 1);
    float w = h.z - float(k0);
    float t = (1.0 - w) * texture_screen_t(k0, q, h.w);
    if (w > 0.0) t += w * texture_screen_t(k0 + 1, q, h.w);
    return ev - h.y * att * t;
}
