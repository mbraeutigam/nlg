// Halation (docs/08 §4): halo from the downscaled red channel (prepass halation_src → halation_blur, texture halation_halo),
// added to the exposure H = 10^log_h per layer. px = pixel center in the whole output image (strips: global).
// mod_halation[0] = (on, strength a · strength, downscale f, 0), [1] = (share per layer r, g, b, 0),
// [2] = (size of the small image w, h, size of the output image w, h)
vec3 halation_exposure_logh(vec3 log_h, vec2 px) {
    float hv = textureLod(halation_halo, px / f.mod_halation[0].z / f.mod_halation[2].xy, 0.0).r;
    return log(max(pow(vec3(10.0), log_h) + f.mod_halation[0].y * f.mod_halation[1].xyz * hv, 1e-12)) / LN10;
}
