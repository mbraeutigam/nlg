// Prism filter: a facet in front of the lens deflects part of the light by the angle δ = (n(λ) − 1) · α. The displaced copy
// of the scene lies over the part of the frame behind the facet; the direct image there keeps half its light. Five
// wavelength samples from violet to red, blue deflected more (Cauchy dispersion n = A + B/λ², linearized): offset_i =
// offset · (1 − 0.25 · dispersion · t_i), t from −1 (violet) to +1 (red). PRISM_W maps the samples to linear sRGB, each
// channel sums to 1 (white stays white). Facet: soft edge across the image crop in the direction of deflection.
// mod_prism[0] = (on, amount, edge e = 1 − 2 · coverage, dispersion)
// mod_prism[1] = (offset · cos, offset · sin as a fraction of the long side, crop frame_w, frame_h)
const float PRISM_T[5] = float[5](-1.0, -0.5, 0.0, 0.5, 1.0);
const vec3 PRISM_W[5] = vec3[5](vec3(0.10, 0.00, 0.55), vec3(0.00, 0.30, 0.35), vec3(0.05, 0.40, 0.10),
                                vec3(0.35, 0.30, 0.00), vec3(0.50, 0.00, 0.00));

vec3 prism_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec2 asp = lens_aspect();
    vec2 shift = f.mod_prism[1].xy;
    float off = length(shift);
    vec2 dir = off > 0.0 ? shift / off : vec2(1.0, 0.0);
    vec2 d = (p - 0.5) * asp;
    float half_ext = 0.5 * (abs(dir.x) * asp.x * f.mod_prism[1].z + abs(dir.y) * asp.y * f.mod_prism[1].w);
    float s = dot(d, dir) / max(half_ext, 1e-4);
    float m = f.mod_prism[0].y * smoothstep(f.mod_prism[0].z - 0.1, f.mod_prism[0].z + 0.1, s);
    if (m <= 0.0) return SRGB_TO_XYZ_L * (XYZ_TO_SRGB_L * xyz);  // outside the facet: same result without the taps
    vec3 ghost = vec3(0.0);
    for (int i = 0; i < 5; ++i) {
        vec2 sh = shift * (1.0 - 0.25 * f.mod_prism[0].w * PRISM_T[i]);
        ghost += PRISM_W[i] * (XYZ_TO_SRGB_L * scene_xyz(p - sh / asp));
    }
    vec3 rgb = XYZ_TO_SRGB_L * xyz;
    return SRGB_TO_XYZ_L * (rgb * (1.0 - 0.5 * m) + 0.5 * m * ghost);
}
