// Lith print: Y = luminance of the output (linear sRGB), density D = −log10(Y). Infectious development:
// D' = g · D + k · max(D, 0)² with g = 1 − 0.25 · contrast (soft highlights) and k = 0.6 · contrast (dense shadows).
// Monochrome output 10^−D', tinted from LITH_PEACH (highlights) to LITH_SHADOW (brownish black) over D', mixed with
// warmth; both tints have luminance ≈ 1. Result mixed with amount.
// mod_lith[0] = (on, amount, contrast, warmth)
const vec3 LITH_PEACH = vec3(1.18, 0.95, 0.84);
const vec3 LITH_SHADOW = vec3(1.10, 0.98, 0.90);

vec3 lith_print_color(vec3 c, vec2 px) {
    float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 1e-4);
    float d = -log2(y) * 0.30102999566;
    float g = 1.0 - 0.25 * f.mod_lith[0].z;
    float k = 0.6 * f.mod_lith[0].z;
    float dp = max(d, 0.0);
    float d2 = g * d + k * dp * dp;
    float h = 1.0 - smoothstep(0.2, 1.6, d2);
    vec3 tint = mix(vec3(1.0), mix(LITH_SHADOW, LITH_PEACH, h), f.mod_lith[0].w);
    return mix(c, exp2(-d2 * 3.32192809489) * tint, f.mod_lith[0].y);
}
