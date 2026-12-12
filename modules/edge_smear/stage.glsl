// Vaseline edge: grease on a filter with a clear centre. r = distance from the centre relative to the corner of the
// image crop (0 centre, 1 corner, like vignette); grease weight w = smoothstep(clear, clear + 0.35, r).
// The grease spreads the light along e, the radial direction turned by the angle (0 radial, 90 around the centre).
// This is a line blur of the scene over +-L * w, with L = streak length on the film (35 mm scale, long side 36 mm).
// The n taps sit at t = -1 + 2 (i + j) / n; j is per pixel from the integer R2 dither. Photo: 16 taps, viewfinder: 8
// (edge_smear_scene_light_viewfinder). The scattered share amount * w replaces the light at the point; earlier
// changes of the light are kept with keep_light.
// Spot filter: the tinted glass multiplies the edge by 1 - w * loss in linear sRGB. The code subtracts w * loss
// instead of multiplying, so that the light stays exact without tint. The loss per channel comes from hue and colour
// (see pack).
// mod_edge_smear[0] = (on, amount, clear, L in um), [1] = (cos angle, sin angle, frame_w, frame_h),
// [2] = (loss r, g, b, 0)
const float EDGE_SMEAR_SOFT = 0.35;

vec3 edge_smear_light(vec3 xyz, vec2 p, vec2 px, int n) {
    vec4 h = f.mod_edge_smear[0];
    vec2 asp = lens_aspect();
    vec2 d = (p - 0.5) * asp;
    vec2 c = 0.5 * asp * f.mod_edge_smear[1].zw;
    float r = sqrt(dot(d, d) / dot(c, c));
    float w = smoothstep(h.z, h.z + EDGE_SMEAR_SOFT, r);
    if (w <= 0.0) return xyz;
    vec2 er = dot(d, d) > 1e-12 ? normalize(d) : vec2(1.0, 0.0);
    vec2 e = f.mod_edge_smear[1].x * er + f.mod_edge_smear[1].y * vec2(-er.y, er.x);
    vec2 step_uv = h.w * w * e / (36000.0 * asp);
    float j = r2_dither(px);
    vec3 acc = vec3(0.0);
    for (int i = 0; i < n; ++i) acc += scene_xyz(p + (-1.0 + 2.0 * (float(i) + j) / float(n)) * step_uv);
    vec3 s0 = scene_xyz(p);
    vec3 out_xyz = keep_light(xyz, mix(s0, acc / float(n), h.y * w), s0);
    return out_xyz - SRGB_TO_XYZ_L * ((XYZ_TO_SRGB_L * out_xyz) * (w * f.mod_edge_smear[2].xyz));
}

vec3 edge_smear_scene_light(vec3 xyz, vec2 p, vec2 px) {
    return edge_smear_light(xyz, p, px, 16);
}

vec3 edge_smear_scene_light_viewfinder(vec3 xyz, vec2 p, vec2 px) {
    return edge_smear_light(xyz, p, px, 8);
}
