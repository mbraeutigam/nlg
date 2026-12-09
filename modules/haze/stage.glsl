// Atmospheric haze (Koschmieder): L = L0 · T + A · (1 − T), T = exp(−β_c · d) per channel of linear sRGB. Height y in the
// upright image crop (0 top … 1 bottom) from the position p in the film-pass image: y = cx · p.x + cy · p.y + c (the
// film pass runs on the unrotated image, pack_haze sets the axis from the EXIF orientation and the crop). Distance from
// a flat ground below the horizon y_h with a soft band at the horizon: d = (1 − y_h) / sqrt((a · (y − y_h))² + s²),
// a = 1 below, HAZE_UP above the horizon, s = HAZE_SOFT; 1 at the bottom edge, largest at the horizon, smaller again
// towards the top. With a depth map of the scene (scene_depth ≥ 0, relative inverse depth, 1 = near) the distance is
// d = 1 / max(z, HAZE_DEPTH_MIN) instead: the nearest object at 1, the sky at 1 / HAZE_DEPTH_MIN.
// β_c = density · (550 / λ_c)^k with λ = (610, 550, 465) nm. Airlight A: white of the scene light.
// mod_haze[0] = (on, y_h, 0, 0), mod_haze[1] = (A in linear sRGB, 0), mod_haze[2] = (β_r, β_g, β_b, 0),
// mod_haze[3] = (cx, cy, c, 0)
const float HAZE_SOFT = 0.1;
const float HAZE_UP = 0.5;
const float HAZE_DEPTH_MIN = 0.1;

vec3 haze_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec3 ax = f.mod_haze[3].xyz;
    float y = ax.x * p.x + ax.y * p.y + ax.z;
    float yh = f.mod_haze[0].y;
    float dy = (y > yh ? 1.0 : HAZE_UP) * (y - yh);
    float z = scene_depth(p);
    float d = z >= 0.0 ? 1.0 / max(z, HAZE_DEPTH_MIN) : max(1.0 - yh, 0.05) / sqrt(dy * dy + HAZE_SOFT * HAZE_SOFT);
    vec3 t = exp(-f.mod_haze[2].xyz * d);
    vec3 rgb = XYZ_TO_SRGB_L * xyz;
    return SRGB_TO_XYZ_L * (rgb * t + f.mod_haze[1].xyz * (1.0 - t));
}
