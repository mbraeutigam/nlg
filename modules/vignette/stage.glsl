// Vignette (docs/33 N1): factor 2^(−ev · r^shape) on the scene light. ev > 0 darkens the corners, ev < 0 brightens them.
// r is the squared distance from the center relative to the corner of the image crop (format, zoom; mod_vignette[1].xy), not of the
// whole input image; otherwise hardly anything of it would remain after cropping. p = position in the scene image (uv).
// Purely multiplicative.
// mod_vignette[0] = (on, ev, shape 1 + 2 · shape, 0), mod_vignette[1] = (frame_w, frame_h, 0, 0)
vec3 vignette_exposure_light(vec3 xyz, vec2 p, vec2 px) {
    vec2 asp = lens_aspect();
    vec2 d = (p - 0.5) * asp;
    vec2 c = 0.5 * asp * f.mod_vignette[1].xy;
    return xyz * exp2(-f.mod_vignette[0].y * pow(clamp(dot(d, d) / dot(c, c), 0.0, 1.5), f.mod_vignette[0].z));
}
