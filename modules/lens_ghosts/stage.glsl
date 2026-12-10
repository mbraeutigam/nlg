// Lens ghosts: each pair of reflecting surfaces images the scene a second time, mirrored about the optical axis (image
// center) with its own magnification m_k: ghost_k(p) = tint_k · scene(c + (p − c) / m_k), blurred by a small disk
// (defocus). Fixed magnifications, no light-source detection: the ghost light is linear in the scene light.
// Disk taps on a golden-angle spiral, rotated and shifted per pixel by an R2 dither (integer hash of px): the few taps
// fill the disk on average instead of drawing a ring of copies. Taps outside the scene image add nothing.
// mod_lens_ghosts[0] = (on, 0, 0, 0)
// mod_lens_ghosts[1 + k] = (tint of ghost k in linear sRGB incl. amount, disk radius as a fraction of the long side), k = 0 … 4
const float LENS_GHOSTS_M[5] = float[5](-0.6, -1.3, 0.4, -0.25, 1.7);

float lens_ghosts_dither(vec2 px) {
    uvec2 ip = uvec2(px);
    return float((ip.x * 3242174889u + ip.y * 2447445413u) >> 8u) * (1.0 / 16777216.0);
}

vec3 lens_ghosts_sum(vec2 p, vec2 px, int n) {
    vec2 asp = lens_aspect();
    float j = lens_ghosts_dither(px);
    vec3 ghost = vec3(0.0);
    for (int k = 0; k < 5; ++k) {
        vec4 g = f.mod_lens_ghosts[1 + k];
        // Ghost centre farther outside the scene image than its disk: every tap is outside and adds nothing
        vec2 c = 0.5 + (p - 0.5) / LENS_GHOSTS_M[k], e = g.w / (asp * abs(LENS_GHOSTS_M[k])) + 1e-3;
        if (any(lessThan(c + e, vec2(0.0))) || any(greaterThan(c - e, vec2(1.0)))) continue;
        vec3 acc = vec3(0.0);
        for (int i = 0; i < n; ++i) {
            float r = g.w * sqrt((float(i) + j) / float(n));
            float a = 2.3999632 * float(i) + 6.2831853 * j + 1.3 * float(k);
            vec2 s = 0.5 + (p + r * vec2(cos(a), sin(a)) / asp - 0.5) / LENS_GHOSTS_M[k];
            float inside = step(0.0, s.x) * step(s.x, 1.0) * step(0.0, s.y) * step(s.y, 1.0);
            acc += inside * scene_xyz(s);
        }
        ghost += g.rgb * (XYZ_TO_SRGB_L * acc) / float(n);
    }
    return SRGB_TO_XYZ_L * ghost;
}

vec3 lens_ghosts_scene_light(vec3 xyz, vec2 p, vec2 px) {
    return xyz + lens_ghosts_sum(p, px, 8);
}

// Viewfinder: 3 instead of 8 taps per ghost
vec3 lens_ghosts_scene_light_viewfinder(vec3 xyz, vec2 p, vec2 px) {
    return xyz + lens_ghosts_sum(p, px, 3);
}
