// Three-colour separation (docs/50 C1): each layer from its own frame of the burst. multi_exposure_sum holds the
// further frames (frame 2 in the green layer, frame 3 in the blue layer, burst_frame_weights), the main exposure gives
// the red layer. H' = mix(H, (H_r, sum_g, sum_b), amount). px = pixel center in the whole output image.
// mod_trichrome[0] = (on: amount > 0 ∧ burst bound, amount, 0, 0)
vec3 trichrome_exposure_sum(vec3 log_h, vec2 px) {
    ivec2 qi = ivec2(floor(px));
    ivec2 size = textureSize(multi_exposure_sum, 0);
    if (any(lessThan(qi, ivec2(0))) || any(greaterThanEqual(qi, size))) return log_h;
    vec3 lin = pow(vec3(10.0), log_h);
    vec3 e = texelFetch(multi_exposure_sum, qi, 0).rgb;
    vec3 sep = vec3(lin.r, e.g, e.b);
    lin += (sep - lin) * f.mod_trichrome[0].y;
    return log(max(lin, 1e-12)) / LN10;
}

// Viewfinder: the live image is the static scene (no frames of the past). The fringes come only from motion.
vec3 trichrome_exposure_sum_viewfinder(vec3 log_h, vec2 px) { return log_h; }
