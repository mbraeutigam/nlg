// Pre-exposure (flashing): H' = H + H_flash per layer. H_flash = exposure of the even flash light (XYZ, constant over the
// image) through the film like the scene: expose() with A-LUT, exposure.model and reciprocity. px = pixel center in the
// whole output image (exposure.model, e.g. the graduated filter, also acts on the flash).
// mod_preflash[0] = (on, 0, 0, 0), [1] = (flash XYZ, 0)
vec3 preflash_exposure_sum(vec3 log_h, vec2 px) {
    vec3 h_flash = pow(vec3(10.0), expose(f.mod_preflash[1].xyz, px));
    return log(max(pow(vec3(10.0), log_h) + h_flash, 1e-12)) / LN10;
}
