// Radial distortion (Brown–Conrady, one coefficient): a scene point at the radius r (half diagonal of the scene image =
// 1, equal-length axes) is imaged at r_d = r · (1 + k · r²); k < 0 barrel, k > 0 pincushion. The output point at the
// radius ρ lies at r_d = m · ρ in the distorted image, so the scene is sampled at the inverse r = u · m · ρ, with u from
// u + k (mρ)² u³ = 1 (4 Newton steps from u = 1 − k (mρ)², residual < 1e-9 for |k| ≤ 0.25).
// Fill scale m (the frame stays filled, no sample outside the scene): barrel m = 1 + k, the output corner samples the
// scene corner; pincushion m = 1 + k · e², e = short half side / half diagonal (the middle of the long edges is the
// tightest place there). Purely geometric, no blur. Earlier changes of the light are kept with keep_light (difference, never below the
// ratio form; film_common.glsl) at their place (README: right for smooth changes, misplaced for sharp ones).
// mod_distortion[0] = (on, k, 0, 0)
vec3 distortion_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec2 asp = lens_aspect();
    float k = f.mod_distortion[0].y;
    float e = min(asp.x, asp.y);
    float m = k < 0.0 ? 1.0 + k : 1.0 + k * e * e / dot(asp, asp);
    float t = m * length((p - 0.5) * asp) / length(0.5 * asp);
    float c = k * t * t;
    float u = 1.0 - c;
    for (int i = 0; i < 4; ++i) u -= (u + c * u * u * u - 1.0) / (1.0 + 3.0 * c * u * u);
    return keep_light(xyz, scene_xyz(0.5 + (p - 0.5) * (m * u)), scene_xyz(p));
}
