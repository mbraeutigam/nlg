// Anthotype (kind 4: diazo copy): Y = luminance of the output (linear sRGB) = transmission of the positive transparency. The light bleaches
// the dye (diazo: the diazonium salt that becomes the dye) by first-order photolysis: surviving fraction s = exp(−sun · Y). Color by Beer-Lambert per channel:
// paper · (dye / paper)^s (dye = reflectance of the full dye layer). Result mixed with amount.
// mod_anthotype[0] = (on, amount, sun, 0), [1] = (paper r, g, b, 0), [2] = (log2(dye / paper) r, g, b, 0)
vec3 anthotype_print_color(vec3 c, vec2 px) {
    float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 0.0);
    float s = exp(-f.mod_anthotype[0].z * y);
    vec3 pr = f.mod_anthotype[1].xyz * exp2(s * f.mod_anthotype[2].xyz);
    return mix(c, pr, f.mod_anthotype[0].y);
}
