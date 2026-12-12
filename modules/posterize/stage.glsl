// Tone separation: per channel x = max(−log10 c, 0) (density of the positive record). n − 1 line-film separations
// with thresholds t_k = x0 + (k + 1) · dt (k = 0 … n − 2); each one is a steep characteristic curve
// s_k = 1 / (1 + exp(−(x − t_k) / σ)). Print density D = L · Σ s_k (L = density step between two tones), print
// = 10^−D, mixed with amount.
// mod_posterize[0] = (on, amount, n, σ), [1] = (x0, dt, L, 0)
vec3 posterize_print_color(vec3 c, vec2 px) {
    vec4 h = f.mod_posterize[0];
    vec4 g = f.mod_posterize[1];
    vec3 x = max(-log2(max(c, vec3(1e-4))) * 0.30102999566, vec3(0.0));
    vec3 d = vec3(0.0);
    for (int k = 0; k < 3; ++k) {
        if (float(k) >= h.z - 1.0) break;
        float t = g.x + float(k + 1) * g.y;
        d += 1.0 / (1.0 + exp(clamp(-(x - t) / h.w, -60.0, 60.0)));
    }
    vec3 pr = exp2(-d * g.z * 3.32192809489);
    return mix(c, pr, h.y);
}
