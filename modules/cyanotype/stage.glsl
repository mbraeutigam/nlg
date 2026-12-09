// Cyanotype: Y = luminance of the output (linear sRGB), x = max(−log10 Y, 0) (density of the positive). Contact-print
// curve with shoulder: s = 1 − exp(−k · x), k = contrast / 1.4 (s = fraction of the Prussian blue at Dmax). Color by
// Beer-Lambert per channel: paper · (blue / paper)^s. Result mixed with amount.
// mod_cyanotype[0] = (on, amount, k, 0), [1] = (paper r, g, b, 0), [2] = (log2(blue / paper) r, g, b, 0)
vec3 cyanotype_print_color(vec3 c, vec2 px) {
    float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 1e-4);
    float x = max(-log2(y) * 0.30102999566, 0.0);
    float s = 1.0 - exp(-f.mod_cyanotype[0].z * x);
    vec3 cy = f.mod_cyanotype[1].xyz * exp2(s * f.mod_cyanotype[2].xyz);
    return mix(c, cy, f.mod_cyanotype[0].y);
}
