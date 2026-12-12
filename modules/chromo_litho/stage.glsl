// Chromolithograph from a photo: Y = luminance of the output, x = −log10 Y the density that the print has to reach.
// Colour demand per channel e = max(log10(Y / c), 0): where red is weaker than grey the blue ink prints, green → red
// ink, blue → yellow ink. With the saturation s: a = 1 − exp(−s · e) (full ink 1). n stones per ink: steps of 1 / n,
// v = a · n + g · (r − 0.5), a_n = (floor(v) + smoothstep(0.35, 0.65, fract(v))) / n, limited to 0 … 1; r = value noise
// on 25 µm (asphalt grain, one stream per ink), g = 0.7 · min(1, 25 µm / µm per px) (the grain averages out in a large
// pixel). Print = paper · 10^−(key + inks)
// (transparent inks, Beer-Lambert), mixed with amount. The retoucher clears the key stone where the colour stones
// already darken the print: key density k = max(x − a_n · WEIGHT, 0), WEIGHT = luminance density of the full inks.
// mod_chromo_litho[0] = (on, amount, n, s)
const float CHROMO_LITHO_GRAIN_UM = 25.0;
const vec3 CHROMO_LITHO_PAPER = vec3(0.89, 0.86, 0.78);
const vec3 CHROMO_LITHO_KEY = vec3(0.82, 0.90, 1.02);
const vec3 CHROMO_LITHO_BLUE = vec3(1.05, 0.38, 0.06);
const vec3 CHROMO_LITHO_RED = vec3(0.05, 0.95, 0.50);
const vec3 CHROMO_LITHO_YELLOW = vec3(0.01, 0.10, 1.05);
const vec3 CHROMO_LITHO_WEIGHT = vec3(0.42, 0.53, 0.11);

vec3 chromo_litho_print_color(vec3 c, vec2 px) {
    vec4 h = f.mod_chromo_litho[0];
    float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 1e-4);
    float x = max(-log2(y) * 0.30102999566, 0.0);
    vec3 e = max(log2(y / max(c, vec3(1e-4))) * 0.30102999566, 0.0);
    vec3 a = 1.0 - exp(-h.w * e);
    vec2 q = px * f.geo.z / CHROMO_LITHO_GRAIN_UM;
    vec3 r = vec3(value_noise(q, 121u), value_noise(q, 122u), value_noise(q, 123u));
    float g = 0.7 * min(1.0, CHROMO_LITHO_GRAIN_UM / f.geo.z);
    vec3 v = a * h.z + g * (r - 0.5);
    a = clamp(floor(v) + smoothstep(0.35, 0.65, fract(v)), 0.0, h.z) / h.z;
    float k = max(x - dot(a, CHROMO_LITHO_WEIGHT), 0.0);
    vec3 d = k * CHROMO_LITHO_KEY + a.r * CHROMO_LITHO_BLUE + a.g * CHROMO_LITHO_RED + a.b * CHROMO_LITHO_YELLOW;
    return mix(c, CHROMO_LITHO_PAPER * exp2(-3.32192809489 * d), h.y);
}
