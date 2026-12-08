// Anamorphic streak: the cylindrical elements spread the light along x with the kernel exp(−|dx| / L) / 2L, truncated at
// 4 L, dx and L as fractions of the image width. Sparse taps at equal-probability positions of the kernel (spacing grows
// with the distance), each with weight 1 / n, so the weights sum to the integral of the kernel. The taps are shifted per
// pixel by an R2 dither (integer hash of px): a small source gives a continuous line on average instead of n copies.
// Linear in the scene light, no light-source detection.
// mod_anamorphic[0] = (on, L, 0, 0), mod_anamorphic[1] = (tint in linear sRGB · share of the light, 0)
float anamorphic_dither(vec2 px) {
    uvec2 ip = uvec2(px);
    return float((ip.x * 3242174889u + ip.y * 2447445413u) >> 8u) * (1.0 / 16777216.0);
}

vec3 anamorphic_streak(vec2 p, vec2 px, int n) {
    float len = f.mod_anamorphic[0].y;
    float j = anamorphic_dither(px);
    int h = n / 2;
    vec3 acc = vec3(0.0);
    for (int i = 0; i < h; ++i) {
        // quantiles of the truncated exponential: 1 − exp(−4) = 0.98168436
        float xr = -len * log(1.0 - 0.98168436 * (float(i) + j) / float(h));
        float xl = -len * log(1.0 - 0.98168436 * (float(i) + fract(j + 0.5)) / float(h));
        acc += scene_xyz(p + vec2(xr, 0.0)) + scene_xyz(p - vec2(xl, 0.0));
    }
    return SRGB_TO_XYZ_L * (f.mod_anamorphic[1].rgb * (XYZ_TO_SRGB_L * acc) / float(2 * h));
}

vec3 anamorphic_scene_light(vec3 xyz, vec2 p, vec2 px) {
    return xyz + anamorphic_streak(p, px, 24);
}

// Viewfinder: 12 instead of 24 taps
vec3 anamorphic_scene_light_viewfinder(vec3 xyz, vec2 p, vec2 px) {
    return xyz + anamorphic_streak(p, px, 12);
}
