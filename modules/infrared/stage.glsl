// Color infrared film: estimated near infrared nir = dot(INFRARED_BASE, rgb) + foliage · INFRARED_FOLIAGE_GAIN ·
// max(0, g − max(r, b)) on linear sRGB (rgb ≥ 0). The base follows red more than blue (many materials reflect infrared
// like red); the second term adds the strong infrared of green foliage. Weights sum to 1: neutral gray stays gray.
// False color: (nir, r, g) as linear sRGB, mixed with amount. An estimate, not a measurement.
// Kind k > 0 (black-and-white infrared film behind a deep red filter): grey image of nir minus the blue excess of the
// sky, bw = max(nir − INFRARED_SKY_GAIN · max(0, b − max(r, g)), 0.1 · nir); the false color goes to vec3(bw) by k.
// mod_infrared[0] = (on, amount, foliage, k)
const vec3 INFRARED_BASE = vec3(0.6, 0.3, 0.1);
const float INFRARED_FOLIAGE_GAIN = 4.0;
const float INFRARED_SKY_GAIN = 1.0;

vec3 infrared_exposure_light(vec3 xyz, vec2 p, vec2 px) {
    vec3 rgb = max(XYZ_TO_SRGB_L * xyz, 0.0);
    float nir = dot(INFRARED_BASE, rgb) + f.mod_infrared[0].z * INFRARED_FOLIAGE_GAIN * max(rgb.g - max(rgb.r, rgb.b), 0.0);
    vec3 fc = vec3(nir, rgb.r, rgb.g);
    float k = f.mod_infrared[0].w;
    if (k > 0.0)
        fc = mix(fc, vec3(max(nir - INFRARED_SKY_GAIN * max(rgb.b - max(rgb.r, rgb.g), 0.0), 0.1 * nir)), k);
    return mix(xyz, SRGB_TO_XYZ_L * fc, f.mod_infrared[0].y);
}
