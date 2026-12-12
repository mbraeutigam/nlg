// Opalotype: image layer of single-pass transmission t = sqrt(Y) on opal glass (the light passes it twice, so the
// print reproduces the luminance Y of the output). A share s of the light spreads sideways in the glass and leaves
// through the image around the point: reflectance r = t · ((1 − s) · t + s · t̄), t̄ = sqrt(Y · ρ). A hook sees one
// image point only, so the hook scene.light averages the scene luminance on the point and two rings of 6 points
// (radius R / 2 and R, the outer ring turned by 30°) and passes ρ = Ȳ / Y(p) on in opalotype_ratio (the film keeps
// the local ratio of the light, slope 1). t and t̄ are limited to 0.1 … 1 (density 1 per pass). Colour: warm-black
// image tone r^(0.96, 1, 1.08) on the creamy glass (0.90, 0.88, 0.80). Result mixed with amount.
// mod_opalotype[0] = (on, amount, s, R in µm on the film)
const vec3 OPALOTYPE_GLASS = vec3(0.90, 0.88, 0.80);
const vec3 OPALOTYPE_TONE = vec3(0.96, 1.0, 1.08);

float opalotype_ratio = 1.0;  // ρ at the image point, set in scene.light, read in print.color

vec3 opalotype_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec2 r = f.mod_opalotype[0].w / (36000.0 * lens_aspect());
    float y0 = max(scene_xyz(p).y, 0.0);
    float sum = y0;
    for (int k = 0; k < 6; ++k) {
        float a = 1.04719755 * float(k);
        float b = a + 0.52359878;
        sum += max(scene_xyz(p + 0.5 * r * vec2(cos(a), sin(a))).y, 0.0);
        sum += max(scene_xyz(p + r * vec2(cos(b), sin(b))).y, 0.0);
    }
    opalotype_ratio = clamp(sum / 13.0 / max(y0, 1e-6), 0.0, 64.0);
    return xyz;
}

vec3 opalotype_print_color(vec3 c, vec2 px) {
    float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 0.0);
    float s = f.mod_opalotype[0].z;
    float t = sqrt(clamp(y, 0.01, 1.0));
    float tb = sqrt(clamp(y * opalotype_ratio, 0.01, 1.0));
    float r = t * ((1.0 - s) * t + s * tb);
    vec3 pr = OPALOTYPE_GLASS * pow(vec3(r), OPALOTYPE_TONE);
    return mix(c, pr, f.mod_opalotype[0].y);
}
