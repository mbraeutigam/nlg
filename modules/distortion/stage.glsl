// Radial distortion (Brown–Conrady, one coefficient): a scene point at the radius r (half diagonal of the scene image =
// 1, equal-length axes) is imaged at r_d = r · (1 + k · r²); k < 0 barrel, k > 0 pincushion. The output point at the
// radius ρ lies at r_d = m · ρ in the distorted image, so the scene is sampled at the inverse r = u · m · ρ, with u from
// u + k (mρ)² u³ = 1 (4 Newton steps from u = 1 − k (mρ)², residual < 1e-9 for |k| ≤ 0.25).
// Fill scale m (the frame stays filled, no sample outside the scene): barrel m = 1 + k, the output corner samples the
// scene corner; pincushion m = 1 + k · e², e = short half side / half diagonal (the middle of the long edges is the
// tightest place there). Purely geometric, no blur. Earlier changes of the light are kept with keep_light (difference, never below the
// ratio form; film_common.glsl) at their place (README: right for smooth changes, misplaced for sharp ones).
// kind 1 to 3 (README): the scene is taken as a rectilinear image whose half diagonal covers the field angle th
// (tan th = half diagonal / focal length fs) and is reprojected. Fisheye (equisolid): rho = 2 fe sin(theta / 2), scaled
// so that rho_edge (half diagonal for kind 1, short half side for kind 2) holds the angle th_e of the scene there;
// kind 2 is black outside the circle (edge ramp of one scene pixel). Cylinder (kind 3): swing along the long side, x = fc phi, y = fc Y / sqrt(X² + Z²);
// fc from Phi / cos Phi = tan of the long half angle, so that the frame stays filled (6 Newton steps from atan).
// Shift (README): the lens images the upright view, the shift takes it from the tilted scene by the projective map
// q = d / (1 + s · d), with d scaled by 1 / (1 + S), S = |s.x| · X + |s.y| · Y (half sides X, Y): the frame stays filled.
// mod_distortion[0] = (on, k, kind, th); th only for kind > 0. [1] = (s.x, s.y in the axes of lens_aspect(), shift on, 0)
vec2 distortion_shift(vec2 p, vec2 asp) {
    vec2 s = f.mod_distortion[1].xy;
    vec2 d = (p - 0.5) * asp / (1.0 + dot(abs(s), 0.5 * asp));
    return 0.5 + d / (1.0 + dot(s, d)) / asp;
}

float distortion_wide(vec2 p, vec2 asp, int kind, float th, out vec2 q) {
    vec2 d = (p - 0.5) * asp;
    float R = length(0.5 * asp);
    float t = tan(th);
    float fs = R / t;
    if (kind == 3) {
        bool wide = asp.x >= asp.y;
        float L = 0.5 * max(asp.x, asp.y);
        float T = L / fs;
        float ph = atan(T);
        for (int i = 0; i < 6; ++i) {
            float cp = cos(ph);
            ph -= (ph / cp - T) * cp * cp / (cp + ph * sin(ph));
        }
        float fc = L / ph;
        float a = (wide ? d.x : d.y) / fc;
        float xs = fs * tan(a);
        float ys = fs * ((wide ? d.y : d.x) / fc) / cos(a);
        q = 0.5 + (wide ? vec2(xs, ys) : vec2(ys, xs)) / asp;
        return 1.0;
    }
    float re = kind == 1 ? R : 0.5 * min(asp.x, asp.y);
    float te = kind == 1 ? th : atan(re / R * t);
    float ra = length(d);
    float rho = ra / re;
    // kind 2: edge of the image circle as a ramp of one scene pixel (1 / long side in these axes)
    float cov = kind == 2 ? clamp((re - ra) * float(max(textureSize(scene_tex, 0).x, textureSize(scene_tex, 0).y)) + 0.5, 0.0, 1.0) : 1.0;
    // tan(theta) / ra without asin and without dividing by ra: x = sin(theta / 2), tan theta = 2x sqrt(1 - x²) / (1 - 2x²)
    float se = sin(0.5 * te);
    float x = min(rho, 1.0) * se;
    float s = 2.0 * se * fs * sqrt(1.0 - x * x) / (re * (1.0 - 2.0 * x * x));
    q = 0.5 + d * s / asp;
    return cov;
}

// Scene position of the output position p for the lens (kind 0)
vec2 distortion_lens(vec2 p, vec2 asp) {
    float k = f.mod_distortion[0].y;
    float e = min(asp.x, asp.y);
    float m = k < 0.0 ? 1.0 + k : 1.0 + k * e * e / dot(asp, asp);
    float t = m * length((p - 0.5) * asp) / length(0.5 * asp);
    float c = k * t * t;
    float u = 1.0 - c;
    for (int i = 0; i < 4; ++i) u -= (u + c * u * u * u - 1.0) / (1.0 + 3.0 * c * u * u);
    return 0.5 + (p - 0.5) * (m * u);
}

vec3 distortion_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec2 asp = lens_aspect();
    int kind = int(f.mod_distortion[0].z);
    vec2 q;
    // The shift has its own branch, so that the results without it stay bit-identical
    if (f.mod_distortion[1].z > 0.5) {
        float cov = 1.0;
        if (kind > 0) cov = distortion_wide(p, asp, kind, f.mod_distortion[0].w, q);
        else q = distortion_lens(p, asp);
        return cov * keep_light(xyz, scene_xyz(distortion_shift(q, asp)), scene_xyz(p));
    }
    if (kind > 0) {
        float cov = distortion_wide(p, asp, kind, f.mod_distortion[0].w, q);
        if (cov <= 0.0) return vec3(0.0);
        return cov * keep_light(xyz, scene_xyz(q), scene_xyz(p));
    }
    return keep_light(xyz, scene_xyz(distortion_lens(p, asp)), scene_xyz(p));
}
