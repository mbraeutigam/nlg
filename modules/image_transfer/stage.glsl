// Instant image transfer. Bleeding: scene.light averages the scene (linear sRGB, ≥ 0) at the point and at 12 points of
// the disk R = 0.6 mm · b on the film (b = bleed): two rings i = 0, 1 of 6 points k = 0 … 5, radius
// R · sqrt((i + j) / 2), angle 60° · (k + j + i / 2); j per pixel from the integer R2 dither. It hands on the ratio per
// channel ρ = (mean of the 13 points + 0.002) / (scene at the point + 0.002). aging.color takes the output as the dye
// image: c' = clamp(c · (1 − w + w · ρ), 10^−2.5, 1), w = 0.7 · b (slope 1 from scene to print). Density −log10 c'
// (0 … 2.5) times the transfer rate (0.78, 0.74, 0.60) of cyan, magenta, yellow, uneven by the fibres (value noise on
// 120 µm, ± 20 %, less in large pixels). Contact: n = 0.65 · value noise on 1.8 mm + 0.35 · on 220 µm; no dye where n
// is above t = 1 − 0.6 · dropout (soft ± 0.06). Print = paper · 10^−D, mixed with amount. Positions in µm on the film
// (frame.geo).
// mod_image_transfer[0] = (on, amount, b, t)
const vec3 IMAGE_TRANSFER_PAPER = vec3(0.90, 0.88, 0.82);
const vec3 IMAGE_TRANSFER_RATE = vec3(0.78, 0.74, 0.60);
const float IMAGE_TRANSFER_FIBRE_UM = 120.0;

vec3 image_transfer_ratio = vec3(1.0);  // ρ at the image point, set in scene.light, read in aging.color

vec3 image_transfer_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec2 r = 600.0 * f.mod_image_transfer[0].z / (36000.0 * lens_aspect());
    vec3 c0 = max(XYZ_TO_SRGB_L * scene_xyz(p), 0.0);
    vec3 sum = c0;
    float j = r2_dither(px);
    for (int i = 0; i < 12; ++i) {
        float ring = float(i / 6);
        float a = 1.04719755 * (float(i % 6) + j + 0.5 * ring);
        sum += max(XYZ_TO_SRGB_L * scene_xyz(p + sqrt(0.5 * (ring + j)) * r * vec2(cos(a), sin(a))), 0.0);
    }
    image_transfer_ratio = clamp((sum / 13.0 + 0.002) / (c0 + 0.002), 0.0, 64.0);
    return xyz;
}

vec3 image_transfer_aging_color(vec3 c, vec2 px) {
    vec4 h = f.mod_image_transfer[0];
    float w = 0.7 * h.z;
    vec3 cb = clamp(c * (1.0 - w + w * image_transfer_ratio), 0.00316227766, 1.0);
    vec2 um = px * f.geo.z;
    float g = 0.2 * min(1.0, IMAGE_TRANSFER_FIBRE_UM / f.geo.z);
    float fibre = 1.0 + g * (2.0 * value_noise(um / IMAGE_TRANSFER_FIBRE_UM, 133u) - 1.0);
    float n = 0.65 * value_noise(um / 1800.0, 131u) + 0.35 * value_noise(um / 220.0, 132u);
    float dye = fibre * (1.0 - smoothstep(h.w - 0.06, h.w + 0.06, n));
    vec3 pr = IMAGE_TRANSFER_PAPER * exp2(log2(cb) * IMAGE_TRANSFER_RATE * dye);
    return mix(c, pr, h.y);
}
