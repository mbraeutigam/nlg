// Two-color film: records from the output (linear sRGB): red record r = c.r, blue-green record g = mix(c.g, c.b, W).
// Print densities of the positive: D_ro = max(−log10 g + b, 0) (red-orange dye), D_bg = max(−log10 r − b, 0)
// (blue-green dye), b = density shift by balance. Print = 10^(−D_ro · K_RO − D_bg · K_BG) on a clear base, mixed with
// amount. K_RO + K_BG = 1 per channel: grays stay gray at balance 0.
// mod_two_color[0] = (on, amount, b, 0)
const float TWO_COLOR_BLUE_SHARE = 0.3;
const vec3 TWO_COLOR_K_RO = vec3(0.05, 0.80, 0.90);
const vec3 TWO_COLOR_K_BG = vec3(0.95, 0.20, 0.10);

vec3 two_color_print_color(vec3 c, vec2 px) {
    float r = max(c.r, 1e-4);
    float g = max(mix(c.g, c.b, TWO_COLOR_BLUE_SHARE), 1e-4);
    float b = f.mod_two_color[0].z;
    float d_ro = max(-log2(g) * 0.30102999566 + b, 0.0);
    float d_bg = max(-log2(r) * 0.30102999566 - b, 0.0);
    vec3 pr = exp2(-(d_ro * TWO_COLOR_K_RO + d_bg * TWO_COLOR_K_BG) * 3.32192809489);
    return mix(c, pr, f.mod_two_color[0].y);
}
