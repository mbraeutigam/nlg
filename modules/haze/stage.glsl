// Atmospheric haze (Koschmieder): L = L0 · T + A · (1 − T), T = exp(−β_c · d) per channel of linear sRGB. Distance d from
// a flat ground below the horizon line y_h (uv of the image crop, 0 top … 1 bottom): d = (1 − y_h) / (y − y_h), 1 at the
// bottom edge, growing towards the horizon, at most HAZE_D_MAX; the sky above the horizon is at HAZE_D_MAX.
// β_c = density · (550 / λ_c)^k with λ = (610, 550, 465) nm (Rayleigh-like). Airlight A: slightly blue white.
// mod_haze[0] = (on, y_h, crop frame_h, 0), mod_haze[1] = (A in linear sRGB, 0), mod_haze[2] = (β_r, β_g, β_b, 0)
const float HAZE_D_MAX = 40.0;

vec3 haze_scene_light(vec3 xyz, vec2 p, vec2 px) {
    float y = (p.y - 0.5) / f.mod_haze[0].z + 0.5;
    float yh = f.mod_haze[0].y;
    float d = y > yh ? min(max(1.0 - yh, 1e-3) / (y - yh), HAZE_D_MAX) : HAZE_D_MAX;
    vec3 t = exp(-f.mod_haze[2].xyz * d);
    vec3 rgb = XYZ_TO_SRGB_L * xyz;
    return SRGB_TO_XYZ_L * (rgb * t + f.mod_haze[1].xyz * (1.0 - t));
}
