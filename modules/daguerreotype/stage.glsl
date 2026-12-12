// Daguerreotype. Sensitivity of the plate S = dot(PLATE_W_BLUE, c) (blue only, shared with collodion,
// film_common.glsl). Image: mix(mirror, silver, clamp(S, 0, 1)); the bare mirror reflects a dark room (blue-black),
// the silver-mercury particles scatter cool, neutral light.
// Tarnish: a thin film grows from the edge of the mat. Thickness t = tarnish · exp(−e / 0.12) · (0.75 + 0.5 n), e =
// distance to the frame edge over the short half side, n = value noise of 2.5 mm cells on the film (irregular front).
// Optical path difference OPD = 0.4 µm · t; two-beam interference per channel R = 1 − 0.6 · sin²(π OPD / λ), mean
// over λ · (0.95, 1, 1.05), λ = 0.610, 0.550, 0.465 µm; the film also absorbs (1 − 0.25 t).
// mod_daguerreotype[0] = (on, amount, tarnish, 0), [1] = (frame_w, frame_h, 0, 0)
const vec3 DAGUERREOTYPE_MIRROR = vec3(0.010, 0.013, 0.022);
const vec3 DAGUERREOTYPE_SILVER = vec3(0.78, 0.80, 0.82);
const vec3 DAGUERREOTYPE_LAMBDA_UM = vec3(0.610, 0.550, 0.465);
const float DAGUERREOTYPE_OPD_UM = 0.4;
const float DAGUERREOTYPE_BAND = 0.12;
const float DAGUERREOTYPE_FRONT_UM = 2500.0;
const float DAGUERREOTYPE_VIS = 0.6;
const float DAGUERREOTYPE_ABSORB = 0.25;

vec3 daguerreotype_print_color(vec3 c, vec2 px) {
    vec4 h = f.mod_daguerreotype[0];
    float s = clamp(dot(PLATE_W_BLUE, c), 0.0, 1.0);
    vec3 o = mix(DAGUERREOTYPE_MIRROR, DAGUERREOTYPE_SILVER, s);
    if (h.z > 0.0) {
        vec2 hf = 0.5 * f.geo.xy * frame_turned(f.mod_daguerreotype[1].xy);
        vec2 d = hf - abs(px - 0.5 * f.geo.xy);
        float e = clamp(min(d.x, d.y) / max(min(hf.x, hf.y), 1.0), 0.0, 1.0);
        float n = value_noise(px * f.geo.z / DAGUERREOTYPE_FRONT_UM, 101u);
        float t = h.z * exp(-e / DAGUERREOTYPE_BAND) * (0.75 + 0.5 * n);
        float opd = DAGUERREOTYPE_OPD_UM * t;
        vec3 r = vec3(0.0);
        for (int k = -1; k <= 1; ++k) {
            vec3 ph = 3.14159265 * opd / (DAGUERREOTYPE_LAMBDA_UM * (1.0 + 0.05 * float(k)));
            vec3 sn = sin(ph);
            r += 1.0 - DAGUERREOTYPE_VIS * sn * sn;
        }
        o *= r / 3.0 * (1.0 - DAGUERREOTYPE_ABSORB * t);
    }
    return mix(c, o, h.y);
}
