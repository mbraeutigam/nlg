// Ground fog: exponential height fog ρ(h) = β · exp(−h / H) over a flat ground, transmission T = exp(−τ)
// (Koschmieder), L = L0 · T + A · (1 − T), the same T for all channels (white fog). Height y in the upright image crop
// (0 top … 1 bottom) from the position p in the film-pass image: y = cx · p.x + cy · p.y + c (pack_ground_fog sets the
// axis from the EXIF orientation and the crop, like haze). Camera height h_c = max(1 − y_h, 0.05): the ground at the
// bottom edge is at distance 1. The view ray rises with the slope a = y_h − y: h(s) = h_c + a · s, so
// τ = β · d · exp(−h_c / H) · (1 − e^−x) / x, x = a · d / H, H = thickness · h_c (for small x the series
// 1 − x / 2 + x² / 6).
// Distance d: with a depth map (scene_depth ≥ 0, 1 = near) 1 / max(z, GROUND_FOG_DEPTH_MIN); without one the flat
// ground h_c / sqrt(dy² + s²), dy = max(y − y_h, 0), s = GROUND_FOG_SOFT (above the horizon a backdrop at the horizon
// distance). A ray below the horizon ends on the ground at the latest: d ≤ h_c / −a.
// mod_ground_fog[0] = (on, y_h, β, thickness), mod_ground_fog[1] = (A in XYZ, h_c), mod_ground_fog[2] = (cx, cy, c, 0)
const float GROUND_FOG_SOFT = 0.1;
const float GROUND_FOG_DEPTH_MIN = 0.1;
const float GROUND_FOG_SMALL_X = 1e-3;

vec3 ground_fog_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec3 ax = f.mod_ground_fog[2].xyz;
    float y = ax.x * p.x + ax.y * p.y + ax.z;
    float yh = f.mod_ground_fog[0].y;
    float thickness = f.mod_ground_fog[0].w;
    float hc = f.mod_ground_fog[1].w;
    float dy = max(y - yh, 0.0);
    float z = scene_depth(p);
    float d = z >= 0.0 ? 1.0 / max(z, GROUND_FOG_DEPTH_MIN) : hc / sqrt(dy * dy + GROUND_FOG_SOFT * GROUND_FOG_SOFT);
    float a = yh - y;
    if (a < 0.0) d = min(d, hc / -a);
    float x = a * d / (thickness * hc);
    float mean = abs(x) < GROUND_FOG_SMALL_X ? 1.0 - x / 2.0 + x * x / 6.0 : (1.0 - exp(-x)) / x;
    float t = exp(-f.mod_ground_fog[0].z * d * exp(-1.0 / thickness) * mean);
    return xyz * t + f.mod_ground_fog[1].xyz * (1.0 - t);
}
