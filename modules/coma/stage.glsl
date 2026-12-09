// Coma (Seidel, third order): the ray through the pupil point (ρ, θ) of an image point at d (equal-length axes from the
// image center) lands at k · ρ² · ((2 + cos 2θ) · d + sin 2θ · J d), J = rotation by 90°, k = (comet length in the corner
// in half diagonals) / 3: circles of radius kρ²|d| whose centers move outwards by 2kρ²|d|, a comet of length 3k|d| that
// points away from the center. With s = ρ² (uniform over the pupil area) and φ = 2θ, the reference point is shifted to
// the centroid of the comet (offset − k d), so tap i maps d → A d, A = α I + β J, α = 1 + k (s (2 + cos φ) − 1),
// β = k s sin φ. The map is linear, so the scatter of the light is computed exactly as a gather: the light at d comes
// from A⁻¹ d = (α d − β J d) / (α² + β²) with the weight 1 / (α² + β²) (Jacobian); light is conserved per tap. The
// weights do not depend on d, so the sum is divided by the sum of the weights of the pixel: a uniform field and the
// center stay exact, a point keeps its light up to O(k²). Linear in the scene light, no light-source detection.
// Taps: s stratified, (i + j₁) / n, φ = 2π · fract(i · 0.618034 + j₂), j₁, j₂ per pixel from integer R2 hashes of px.
// Photo 32 taps, viewfinder 12 (coma_scene_light_viewfinder). Earlier changes of the light are kept with
// keep_light (difference, never below the ratio form; film_common.glsl).
// mod_coma[0] = (on, k, 0, 0)
vec2 coma_dither(vec2 px) {
    uvec2 ip = uvec2(px);
    return vec2(float((ip.x * 3242174889u + ip.y * 2447445413u) >> 8u),
                float((ip.x * 2447445413u + ip.y * 3242174889u) >> 8u)) * (1.0 / 16777216.0);
}

vec3 coma_spread(vec2 p, vec2 px, int n) {
    vec2 asp = lens_aspect();
    vec2 d = (p - 0.5) * asp;
    vec2 jd = vec2(-d.y, d.x);
    float k = f.mod_coma[0].y;
    vec2 j = coma_dither(px);
    vec3 acc = vec3(0.0);
    float sw = 0.0;
    for (int i = 0; i < n; ++i) {
        float s = (float(i) + j.x) / float(n);
        float phi = 6.2831853 * fract(float(i) * 0.618034 + j.y);
        float a = 1.0 + k * (s * (2.0 + cos(phi)) - 1.0);
        float b = k * s * sin(phi);
        float w = 1.0 / (a * a + b * b);
        acc += w * scene_xyz(0.5 + w * (a * d - b * jd) / asp);
        sw += w;
    }
    return acc / sw;
}

vec3 coma_scene_light(vec3 xyz, vec2 p, vec2 px) {
    return keep_light(xyz, coma_spread(p, px, 32), scene_xyz(p));
}

vec3 coma_scene_light_viewfinder(vec3 xyz, vec2 p, vec2 px) {
    return keep_light(xyz, coma_spread(p, px, 12), scene_xyz(p));
}
