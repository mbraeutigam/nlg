// Motion blur: the image moves uniformly by s(t) = (t − 0.5) · path during the exposure, t ∈ [0, 1], so the light at p is
// the mean of the scene at p − s(t) (box blur along the path, centered on p). Rear flash: a sharp share at the end of the
// path, at p − s(1). Earlier changes of the light are kept with keep_light
// (difference, never below the ratio form; film_common.glsl).
// Parallax (camera moved sideways): the shift of a point is proportional to its inverse depth, so with a depth map
// (scene_depth ≥ 0, 1 = near) the path at p is path · mix(1, z, parallax); without one it stays uniform (gather with the
// path of the pixel itself, like a post-process blur from a velocity buffer).
// Photo 16 taps, viewfinder 8 taps (motion_blur_scene_light_viewfinder).
// mod_motion_blur[0] = (on, flash, parallax, 0), mod_motion_blur[1] = (path x, y as a fraction of the long side, 0, 0)
vec3 motion_blur_mean(vec2 p, int n) {
    vec2 path = f.mod_motion_blur[1].xy / lens_aspect();
    float z = scene_depth(p);
    if (z >= 0.0) path *= mix(1.0, clamp(z, 0.0, 1.0), f.mod_motion_blur[0].z);
    vec3 sum = vec3(0.0);
    for (int i = 0; i < n; ++i) sum += scene_xyz(p - ((float(i) + 0.5) / float(n) - 0.5) * path);
    float fl = f.mod_motion_blur[0].y;
    return (1.0 - fl) * sum / float(n) + fl * scene_xyz(p - 0.5 * path);
}

vec3 motion_blur_scene_light(vec3 xyz, vec2 p, vec2 px) {
    return keep_light(xyz, motion_blur_mean(p, 16), scene_xyz(p));
}

vec3 motion_blur_scene_light_viewfinder(vec3 xyz, vec2 p, vec2 px) {
    return keep_light(xyz, motion_blur_mean(p, 8), scene_xyz(p));
}
