// Screen print. Stencil k (k = 1 … n) carries ink where the lightness v = L*/100 of the image is below the threshold
// t_k = 1 − k / (n + 1) (soft edge ± softness); ink 1 is the lightest and covers the largest area, the darker inks
// print on top. The inks are nearly opaque: o = mix(o, ink_k, coverage · layer). Register error: stencils 2 and 3 are
// shifted by d_k. A hook sees one image point only, so the hook scene.light samples the scene at p − d_k and passes
// ρ_k = Y(p − d_k) / Y(p) on in screen_print_ratio; the stencil reads the output luminance Y · ρ_k (the film keeps the
// local ratio of the light, slope 1). Ink layer: opacity 0.92, ±7.5 % low-frequency mottle (value noise, 1.2 mm on the
// film) and ±6 % mesh of the screen fabric (square grid of 16.6 µm on the film, faded out below ~2 px per thread).
// mod_screen_print[0] = (on, amount, softness, n), [1] = (paper rgb, 0), [2] = (d_2 xy, d_3 xy) as a fraction of the
// long side, [3 + k] = (ink rgb, threshold)
const float SCREEN_PRINT_OPACITY = 0.92;
const float SCREEN_PRINT_MOTTLE = 0.15;
const float SCREEN_PRINT_MOTTLE_UM = 1200.0;
const float SCREEN_PRINT_MESH = 0.06;
const float SCREEN_PRINT_MESH_UM = 16.6;

vec2 screen_print_ratio = vec2(1.0);  // ρ_2, ρ_3 at the image point, set in scene.light, read in aging.color

vec3 screen_print_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec2 asp = lens_aspect();
    float y0 = max(scene_xyz(p).y, 1e-6);
    screen_print_ratio.x = clamp(scene_xyz(p - f.mod_screen_print[2].xy / asp).y / y0, 0.0, 64.0);
    screen_print_ratio.y = f.mod_screen_print[0].w > 2.5
        ? clamp(scene_xyz(p - f.mod_screen_print[2].zw / asp).y / y0, 0.0, 64.0) : 1.0;
    return xyz;
}

vec3 screen_print_aging_color(vec3 c, vec2 px) {
    float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 0.0);
    int n = int(f.mod_screen_print[0].w);
    float s = f.mod_screen_print[0].z;
    vec2 um = px * f.geo.z;
    float wm = SCREEN_PRINT_MESH * smoothstep(1.5, 3.0, SCREEN_PRINT_MESH_UM / f.geo.z);
    float mesh = wm * cos(6.2831853 * um.x / SCREEN_PRINT_MESH_UM) * cos(6.2831853 * um.y / SCREEN_PRINT_MESH_UM);
    vec3 o = f.mod_screen_print[1].xyz;
    for (int k = 0; k < 3; ++k) {
        if (k >= n) break;
        float yk = y * (k == 0 ? 1.0 : (k == 1 ? screen_print_ratio.x : screen_print_ratio.y));
        float v = 1.16 * pow(yk, 1.0 / 3.0) - 0.16;
        vec4 ink = f.mod_screen_print[3 + k];
        float cov = 1.0 - smoothstep(ink.w - s, ink.w + s, v);
        float mottle = SCREEN_PRINT_MOTTLE * (value_noise(um / SCREEN_PRINT_MOTTLE_UM, 61u + uint(k)) - 0.5);
        float layer = clamp(SCREEN_PRINT_OPACITY * (1.0 + mottle + mesh), 0.0, 1.0);
        o = mix(o, ink.xyz, cov * layer);
    }
    return mix(c, o, f.mod_screen_print[0].y);
}
