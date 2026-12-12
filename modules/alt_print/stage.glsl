// Alternative print (platinum, palladium, salt, Van Dyke, kallitype, chrysotype, albumen, lumen): Y = luminance of the
// output (linear sRGB), x = max(−log10 Y, 0) (density of the positive). Contact-print curve with a soft shoulder: s = 1 − exp(−k · x),
// k = contrast / Dmax (slope 1 in the highlights at contrast 1, shoulder toward the Dmax of the process). Color by
// Beer-Lambert per channel: paper · (metal / paper)^s. Result mixed with amount.
// mod_alt_print[0] = (on, amount, k, 0), [1] = (paper r, g, b, 0), [2] = (log2(metal / paper) r, g, b, 0)
vec3 alt_print_print_color(vec3 c, vec2 px) {
    float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 1e-4);
    float x = max(-log2(y) * 0.30102999566, 0.0);
    float s = 1.0 - exp(-f.mod_alt_print[0].z * x);
    vec3 pr = f.mod_alt_print[1].xyz * exp2(s * f.mod_alt_print[2].xyz);
    return mix(c, pr, f.mod_alt_print[0].y);
}
