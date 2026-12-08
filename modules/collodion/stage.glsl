// Wet-plate collodion: sensitivity S = dot(w, rgb) on linear sRGB, w = mix(blue only, blue + green, ortho), each w sums
// to 1 (neutral gray stays). Output: neutral light (D65 white, Y = S), mixed with amount. Plate edge: light factor from
// COLLODION_EDGE_MIN at the border of the image crop to 1 at the width W = 0.06 · edge · (1 + 0.6 · n) (long side = 1),
// n = sum of three fixed sines (wavy, deterministic). Weights are analytic, not measured.
// mod_collodion[0] = (on, amount, ortho, edge), mod_collodion[1] = (frame_w, frame_h, 0, 0)
const vec3 COLLODION_W_BLUE = vec3(0.00, 0.12, 0.88);
const vec3 COLLODION_W_ORTHO = vec3(0.02, 0.48, 0.50);
const vec3 COLLODION_WHITE = vec3(0.9505, 1.0, 1.089);  // SRGB_TO_XYZ_L * (1, 1, 1)
const float COLLODION_EDGE_MIN = 0.1;

vec3 collodion_exposure_light(vec3 xyz, vec2 p, vec2 px) {
    vec3 w = mix(COLLODION_W_BLUE, COLLODION_W_ORTHO, f.mod_collodion[0].z);
    float s = max(dot(w, XYZ_TO_SRGB_L * xyz), 0.0);
    vec3 v = mix(xyz, s * COLLODION_WHITE, f.mod_collodion[0].y);
    if (f.mod_collodion[0].w > 0.0) {
        vec2 asp = lens_aspect();
        vec2 d = (p - 0.5) * asp;
        vec2 c = 0.5 * asp * f.mod_collodion[1].xy;
        float dist = min(c.x - abs(d.x), c.y - abs(d.y));
        float n = 0.45 * sin(29.0 * d.x + 1.7) + 0.35 * sin(47.0 * d.y + 0.4) + 0.2 * sin(83.0 * (d.x - d.y) + 2.9);
        float wdt = 0.06 * f.mod_collodion[0].w * (1.0 + 0.6 * n);
        v *= mix(COLLODION_EDGE_MIN, 1.0, smoothstep(0.0, wdt, dist));
    }
    return v;
}
