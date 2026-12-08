// Color infrared film: estimated near infrared nir = dot(INFRARED_BASE, rgb) + foliage · INFRARED_FOLIAGE_GAIN ·
// max(0, g − max(r, b)) on linear sRGB (rgb ≥ 0). The base follows red more than blue (many materials reflect infrared
// like red); the second term adds the strong infrared of green foliage. Weights sum to 1: neutral gray stays gray.
// False color: (nir, r, g) as linear sRGB, mixed with amount. An estimate, not a measurement.
// mod_infrared[0] = (on, amount, foliage, 0)
const vec3 INFRARED_BASE = vec3(0.6, 0.3, 0.1);
const float INFRARED_FOLIAGE_GAIN = 4.0;

vec3 infrared_exposure_light(vec3 xyz, vec2 p, vec2 px) {
    vec3 rgb = max(XYZ_TO_SRGB_L * xyz, 0.0);
    float nir = dot(INFRARED_BASE, rgb) + f.mod_infrared[0].z * INFRARED_FOLIAGE_GAIN * max(rgb.g - max(rgb.r, rgb.b), 0.0);
    return mix(xyz, SRGB_TO_XYZ_L * vec3(nir, rgb.r, rgb.g), f.mod_infrared[0].y);
}
