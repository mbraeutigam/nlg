// Metal toning: D = −log10 Y is the silver density of the print (Y = luminance of the output, linear sRGB). The share
// amount of it is converted into a compound with the density e · D per channel (Beer–Lambert), the rest stays silver:
// c · 10^(−D · amount · (e − 1)) = c · Y^(amount · (e − 1)). The paper white stays as it is.
// mod_metal_toning[0] = (on, amount · (e − 1) for r, g, b)
vec3 metal_toning_print_color(vec3 c, vec2 px) {
    float y = clamp(dot(c, vec3(0.2126, 0.7152, 0.0722)), 1e-4, 1.0);
    return c * exp2(log2(y) * f.mod_metal_toning[0].yzw);
}
