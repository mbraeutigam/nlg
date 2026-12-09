// Zoom burst: the magnification falls linearly during the exposure, m(t) = 1 − k · t, t ∈ [0, 1], so the light at p is
// the mean of the scene at c + (p − c) · m(t) around the center c (uv of the scene image). Earlier changes of the light
// are kept with the difference to scene_xyz(p).
// Dolly (camera moved forward): the scale change of a point is proportional to its inverse depth, so with a depth map
// (scene_depth ≥ 0, 1 = near) k at p is k · mix(1, z, dolly); without one it stays uniform (gather with the k of the
// pixel itself, like motion_blur.parallax).
// Photo 16 taps, viewfinder 8 taps (zoom_burst_scene_light_viewfinder).
// mod_zoom_burst[0] = (on, k, c in uv of the scene image), mod_zoom_burst[1] = (dolly, 0, 0, 0)
vec3 zoom_burst_mean(vec2 p, int n) {
    vec2 c = f.mod_zoom_burst[0].zw;
    float k = f.mod_zoom_burst[0].y;
    float z = scene_depth(p);
    if (z >= 0.0) k *= mix(1.0, clamp(z, 0.0, 1.0), f.mod_zoom_burst[1].x);
    vec3 sum = vec3(0.0);
    for (int i = 0; i < n; ++i) sum += scene_xyz(c + (p - c) * (1.0 - k * (float(i) + 0.5) / float(n)));
    return sum / float(n);
}

vec3 zoom_burst_scene_light(vec3 xyz, vec2 p, vec2 px) {
    return xyz + zoom_burst_mean(p, 16) - scene_xyz(p);
}

vec3 zoom_burst_scene_light_viewfinder(vec3 xyz, vec2 p, vec2 px) {
    return xyz + zoom_burst_mean(p, 8) - scene_xyz(p);
}
