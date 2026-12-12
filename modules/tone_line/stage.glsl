// Tone line: negative (transmission 1 / (Y + ε)) and positive (transmission Y + ε) in register, apart by the film base.
// Oblique light that turns around the sandwich passes the negative at p − d_k and the positive at p. Light behind the
// sandwich relative to an even area: S = (Y(p) + ε) · mean_k 1 / (Y(p − d_k) + ε), 12 directions, |d_k| = line width.
// S = 1 in even areas, above 1 on the bright side of an edge. Line film: a = smoothstep(t, t + 0.8, log2 S), t =
// threshold in EV. Final print in the light of the scene: white W · 10^(−1.7 · a), mixed with amount.
// mod_tone_line[0] = (on, amount, width in µm on the film, t), [1] = (W in XYZ, 0)
const float TONE_LINE_TOE = 0.03;

vec3 tone_line_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec4 h = f.mod_tone_line[0];
    vec2 r = h.z / (36000.0 * lens_aspect());
    float sum = 0.0;
    for (int k = 0; k < 12; ++k) {
        float a = 0.52359878 * float(k);
        sum += 1.0 / (max(scene_xyz(p - r * vec2(cos(a), sin(a))).y, 0.0) + TONE_LINE_TOE);
    }
    float s = (max(scene_xyz(p).y, 0.0) + TONE_LINE_TOE) * sum / 12.0;
    float a = smoothstep(h.w, h.w + 0.8, log2(s));
    return mix(xyz, f.mod_tone_line[1].xyz * exp2(-5.64727776 * a), h.y);
}
