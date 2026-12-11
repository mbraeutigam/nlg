// Redscale: light in linear sRGB (bands R, G, B as a proxy for the bands of the red-, green- and blue-sensitive layer),
// each band scaled by k = 2^(amount · (log2 T + ev)), T = transmission in front of the layer when exposed through the
// base, relative to normal loading (README). Written as xyz + M⁻¹ · (rgb · (k − 1)), so k = 1 leaves the light unchanged.
// Linear in the light: works the same on each layer light of the lateral CA.
// mod_redscale[0] = (on, 0, 0, 0), mod_redscale[1] = (k_r − 1, k_g − 1, k_b − 1, 0)
vec3 redscale_exposure_light(vec3 xyz, vec2 p, vec2 px) {
    vec3 rgb = XYZ_TO_SRGB_L * xyz;
    return xyz + SRGB_TO_XYZ_L * (rgb * f.mod_redscale[1].xyz);
}
