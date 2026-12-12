// Light rays (crepuscular rays): each image point gathers the highlights on the line towards the sun s (position in the
// scene image, pack): n taps q = p + (s − p) · length · (i + j) / n, j per pixel from the integer R2 dither; photo 32
// taps, viewfinder 12 (light_rays_scene_light_viewfinder). Highlight h(q) = scene(q) · max(Y − T, 0) / Y (the part
// above the threshold T, in the colour of the light). The mean along the line falls off as 1 / distance from the sun by
// itself. Haze in front of the point: f = 1 − exp(−0.3 · d) with d = 1 / max(z, 0.1) from the depth map (z ≥ 0, 1 =
// near), without a map f = 1. Light added: xyz + amount · f · mean h.
// mod_light_rays[0] = (on, amount, T, length), [1] = (s.x, s.y in uv of the scene image, 0, 0)
const float LIGHT_RAYS_TAU = 0.3;
const float LIGHT_RAYS_DEPTH_MIN = 0.1;

vec3 light_rays_light(vec3 xyz, vec2 p, vec2 px, int n) {
    vec4 h = f.mod_light_rays[0];
    vec2 step_uv = (f.mod_light_rays[1].xy - p) * h.w / float(n);
    float j = r2_dither(px);
    vec3 acc = vec3(0.0);
    for (int i = 0; i < n; ++i) {
        vec3 c = scene_xyz(p + (float(i) + j) * step_uv);
        acc += c * (max(c.y - h.z, 0.0) / max(c.y, 1e-6));
    }
    float z = scene_depth(p);
    float fh = z >= 0.0 ? 1.0 - exp(-LIGHT_RAYS_TAU / max(z, LIGHT_RAYS_DEPTH_MIN)) : 1.0;
    return xyz + (h.y * fh / float(n)) * acc;
}

vec3 light_rays_scene_light(vec3 xyz, vec2 p, vec2 px) {
    return light_rays_light(xyz, p, px, 32);
}

vec3 light_rays_scene_light_viewfinder(vec3 xyz, vec2 p, vec2 px) {
    return light_rays_light(xyz, p, px, 12);
}
