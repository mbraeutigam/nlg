// Mordançage. Veil field in µm on the film (frame.geo), V = veil size: drift δ = shift · (n(V) + 0.35 · n(V / 6)) per
// axis, n = value noise −1 … 1 (the fine octave makes the tears ragged); lifted patches m = smoothstep(0.3, 0.45,
// value noise on 1.5 V), so some of the dark gelatin stays in place. scene.light reads the scene at p + δ and hands on
// ρ = (Y(p + δ) + 0.002) / (Y(p) + 0.002); print.color takes the density of the print as the gelatin of this place,
// x = −log10 Y, and x_v = −log10(Y · ρ) as that of the place the veil came from (slope 1 from scene to print), both
// 0 … 2. Share that lifts: l(x) = m · smoothstep(x0, x0 + 0.6, x), x0 = 1.3 − 1.1 · lift. Density of the result:
// D = x · (1 − l(x)) + 0.9 · x_v · l(x_v): bare paper where the veil left, a dark veil where it lies now. Print =
// paper · 10^(−D · tone), warm black, mixed with amount.
// mod_mordancage[0] = (on, amount, x0, drift in µm), [1] = (V in µm, 0, 0, 0)
const vec3 MORDANCAGE_PAPER = vec3(0.88, 0.86, 0.81);
const vec3 MORDANCAGE_TONE = vec3(0.93, 1.0, 1.10);

float mordancage_ratio = 1.0;  // ρ at the image point, set in scene.light, read in print.color

vec3 mordancage_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec2 q = px * f.geo.z / f.mod_mordancage[1].x;
    vec2 n = vec2(value_noise(q, 111u), value_noise(q, 112u)) * 2.0 - 1.0;
    n += 0.35 * (vec2(value_noise(6.0 * q, 113u), value_noise(6.0 * q, 114u)) * 2.0 - 1.0);
    vec2 d = f.mod_mordancage[0].w * n / (36000.0 * lens_aspect());
    float y0 = max(scene_xyz(p).y, 0.0) + 0.002;
    mordancage_ratio = clamp((max(scene_xyz(p + d).y, 0.0) + 0.002) / y0, 1e-3, 1e3);
    return xyz;
}

float mordancage_lift(float x, float m) {
    float x0 = f.mod_mordancage[0].z;
    return m * smoothstep(x0, x0 + 0.6, x);
}

vec3 mordancage_print_color(vec3 c, vec2 px) {
    float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 1e-4);
    float x = clamp(-log2(y) * 0.30102999566, 0.0, 2.0);
    float xv = clamp(-log2(y * mordancage_ratio) * 0.30102999566, 0.0, 2.0);
    float m = smoothstep(0.3, 0.45, value_noise(px * f.geo.z / (1.5 * f.mod_mordancage[1].x), 115u));
    float d = x * (1.0 - mordancage_lift(x, m)) + 0.9 * xv * mordancage_lift(xv, m);
    vec3 pr = MORDANCAGE_PAPER * exp2(-3.32192809489 * d * MORDANCAGE_TONE);
    return mix(c, pr, f.mod_mordancage[0].y);
}
