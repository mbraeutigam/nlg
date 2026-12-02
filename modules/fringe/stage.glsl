// Color fringing (docs/33 N1): the dark side next to bright areas (mode 0, highlights) or next to every hard edge (mode 1)
// is multiplied in linear sRGB by the color of the fringe. The unshifted scene is sampled on two rings
// with 8 directions each. Geometry from the position in the scene image (uv, center 0.5): the same in the viewfinder (rotated) and in the photo.
// mod_fringe[0] = (an, strength 0 … 3, width as a fraction of the long side, threshold (Y of the scene)),
// mod_fringe[1] = (mode, 0, 0, 0), mod_fringe[2] = (color of the fringe, linear sRGB with brightness 1, 0)
vec3 fringe_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec2 asp = lens_aspect();
    vec3 rgb = XYZ_TO_SRGB_L * xyz;
    vec3 c0 = XYZ_TO_SRGB_L * scene_xyz(p);
    vec2 o = vec2(f.mod_fringe[0].z) / asp;
    float yc = max(c0.g, 0.0) * 0.7152 + max(c0.r, 0.0) * 0.2126 + max(c0.b, 0.0) * 0.0722;
    float th = f.mod_fringe[0].w;
    float w = 0.0;
    for (int i = 0; i < 8; ++i) {
        float a = float(i) * 0.785398;
        for (int ring = 1; ring <= 2; ++ring) {
            float ys = max(scene_xyz(p + o * (0.5 * float(ring)) * vec2(cos(a), sin(a))).y, 0.0);
            float s = f.mod_fringe[1].x < 0.5 ? smoothstep(th, 2.0 * th, ys)
                                              : smoothstep(1.0, 3.0, log2(max(ys, 1e-6) / max(yc, 1e-6)));
            w = max(w, s * (ring == 1 ? 1.0 : 0.6));
        }
    }
    if (f.mod_fringe[1].x < 0.5) w *= 1.0 - smoothstep(th, 2.0 * th, yc);
    rgb *= mix(vec3(1.0), f.mod_fringe[2].rgb, clamp(w * f.mod_fringe[0].y, 0.0, 1.0));
    return SRGB_TO_XYZ_L * rgb;
}
