// Hand colouring: a transparent glaze over the print. Paint colour from the scene, strongly low-passed: the scene is
// sampled at the corners of a 1.2 mm grid on the film (each corner the mean of 5 taps, ± 0.35 cell), and the corners
// are blended smoothly, like a coarse mip level of the scene. The lookup point is moved by up to bleed µm along core
// value noise (4 mm cells): the brush does not follow the outline. Transmission of the paint T0 = (rgb + ε) /
// (max(rgb) + ε) (max channel 1, dark scene parts neutral), T = T0^saturation (Beer–Lambert, density ∝ concentration).
// Glaze c · mix(1, T, w), w = amount · clamp(1 − Rs / Y, 0, 1): the surface reflection Rs = 0.04 of the paint layer
// stays white, so shadows stay neutral and light parts take the full tint. scene.light computes T0 and passes it on
// in hand_color_paint; print.color applies the glaze. mod_hand_color[0] = (on, amount, saturation, bleed in µm).
const float HAND_COLOR_CELL_UM = 1200.0;
const float HAND_COLOR_TAP = 0.35;
const float HAND_COLOR_NOISE_UM = 4000.0;
const float HAND_COLOR_EPS = 0.005;
const float HAND_COLOR_SURFACE = 0.04;

vec3 hand_color_paint = vec3(1.0);  // T0 at the image point, set in scene.light, read in print.color

// Mean scene colour (XYZ) around the grid corner k; to_uv converts µm on the film to uv
vec3 hand_color_corner(vec2 k, vec2 to_uv) {
    vec2 c = k * HAND_COLOR_CELL_UM;
    float o = HAND_COLOR_TAP * HAND_COLOR_CELL_UM;
    vec3 s = scene_xyz(c * to_uv) + scene_xyz((c + vec2(o, 0.0)) * to_uv) + scene_xyz((c - vec2(o, 0.0)) * to_uv) +
             scene_xyz((c + vec2(0.0, o)) * to_uv) + scene_xyz((c - vec2(0.0, o)) * to_uv);
    return s * 0.2;
}

vec3 hand_color_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec2 asp = lens_aspect();
    vec2 to_uv = 1.0 / (36000.0 * asp);
    vec2 q = p * asp * 36000.0;
    vec2 qn = q / HAND_COLOR_NOISE_UM;
    q += f.mod_hand_color[0].w * vec2(2.0 * value_noise(qn, 71u) - 1.0, 2.0 * value_noise(qn, 72u) - 1.0);
    vec2 g = q / HAND_COLOR_CELL_UM;
    vec2 i = floor(g);
    vec2 t = g - i;
    t = t * t * (3.0 - 2.0 * t);
    vec3 m = mix(mix(hand_color_corner(i, to_uv), hand_color_corner(i + vec2(1.0, 0.0), to_uv), t.x),
                 mix(hand_color_corner(i + vec2(0.0, 1.0), to_uv), hand_color_corner(i + vec2(1.0, 1.0), to_uv), t.x),
                 t.y);
    vec3 rgb = max(XYZ_TO_SRGB_L * m, 0.0);
    hand_color_paint = (rgb + HAND_COLOR_EPS) / (max(rgb.r, max(rgb.g, rgb.b)) + HAND_COLOR_EPS);
    return xyz;
}

vec3 hand_color_print_color(vec3 c, vec2 px) {
    float y = dot(c, vec3(0.2126, 0.7152, 0.0722));
    float w = f.mod_hand_color[0].y * clamp(1.0 - HAND_COLOR_SURFACE / max(y, 1e-6), 0.0, 1.0);
    vec3 paint = pow(hand_color_paint, vec3(f.mod_hand_color[0].z));
    return c * mix(vec3(1.0), paint, w);
}
