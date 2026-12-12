// Photocopy (xerography): Y = luminance of the output = reflectance of the original. The drum discharges with the light
// from the original, V = exp(−6 Y) of the full charge; toner sticks above the developer bias b = 0.15:
// m = max(V − b, 0) / (1 − b). Drum streaks add toner along the feed direction (constant in y):
// m += streaks · (0.15 · smoothstep(0.78, 0.92, n₁) + 0.03 · n₂), value noise n₁ on 150 µm and n₂ on 3 mm across (x).
// Toner grain: coverage a = 1 − exp(−3 · contrast · m · (1 + g · (2 n₃ − 1))), n₃ value noise on 20 µm, g = 0.5 ·
// min(1, 20 µm / µm per px) (grains average out in a large pixel). Copy = mix(paper 0.88, toner 0.025, a), mixed with
// amount. Positions in µm on the film (frame.geo).
// mod_photocopy[0] = (on, amount, contrast, streaks)
const float PHOTOCOPY_PAPER = 0.88;
const float PHOTOCOPY_TONER = 0.025;
const float PHOTOCOPY_BIAS = 0.15;
const float PHOTOCOPY_GRAIN_UM = 20.0;

vec3 photocopy_aging_color(vec3 c, vec2 px) {
    vec4 h = f.mod_photocopy[0];
    float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 0.0);
    float m = max(exp(-6.0 * y) - PHOTOCOPY_BIAS, 0.0) / (1.0 - PHOTOCOPY_BIAS);
    vec2 um = px * f.geo.z;
    float n1 = value_noise(vec2(um.x / 150.0, 0.5), 71u);
    float n2 = value_noise(vec2(um.x / 3000.0, 0.5), 72u);
    m += h.w * (0.15 * smoothstep(0.78, 0.92, n1) + 0.03 * n2);
    float g = 0.5 * min(1.0, PHOTOCOPY_GRAIN_UM / f.geo.z);
    float n3 = value_noise(um / PHOTOCOPY_GRAIN_UM, 73u);
    float a = 1.0 - exp(-3.0 * h.z * m * (1.0 + g * (2.0 * n3 - 1.0)));
    float o = mix(PHOTOCOPY_PAPER, PHOTOCOPY_TONER, a);
    return mix(c, vec3(o), h.y);
}
