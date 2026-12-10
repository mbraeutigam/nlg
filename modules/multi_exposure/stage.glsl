// Multiple exposure (docs/13 §4.1): H = (H₁ + weight · Σ Hₖ) · 2^EV · (1 + n)^(−intermittency). Texture
// multi_exposure_sum = sum of the further exposures H at output size (bound by the caller); px = pixel center in the
// whole output image.
// mod_multi_exposure[0] = (on, 2^EV · (1 + n)^(−p), log10 t of the further ones, texture bound ∧ n > 0)
// [1] = (weight of the earlier partial exposures relative to the last, position on, 0, 0), [2] = inverse 2×2 matrix
// (row by row), [3] = (offset px, center px)
vec3 multi_exposure_exposure_sum(vec3 log_h, vec2 px) {
    vec3 lin = pow(vec3(10.0), log_h);
    if (f.mod_multi_exposure[0].w > 0.5) {
        vec2 q = px;
        if (f.mod_multi_exposure[1].y > 0.5) {  // position (docs/26 §6): q = M⁻¹ (p − center − offset) + center
            vec4 m_inv = f.mod_multi_exposure[2];
            vec2 mid = f.mod_multi_exposure[3].zw;
            vec2 d = px - mid - f.mod_multi_exposure[3].xy;
            q = vec2(dot(m_inv.xy, d), dot(m_inv.zw, d)) + mid;
        }
        ivec2 qi = ivec2(floor(q));
        ivec2 size = textureSize(multi_exposure_sum, 0);
        if (all(greaterThanEqual(qi, ivec2(0))) && all(lessThan(qi, size))) {  // outside: unexposed (H = 0)
            // Position on: bilinear read, so edges have no stair steps under rotation or scale (docs/49 MOD-06).
            // Off: fetch the exact texel
            vec3 e = f.mod_multi_exposure[1].y > 0.5 ? textureLod(multi_exposure_sum, q / vec2(size), 0.0).rgb
                                                    : texelFetch(multi_exposure_sum, qi, 0).rgb;
            lin += e * f.mod_multi_exposure[1].x;
        }
    }
    return log(max(lin * f.mod_multi_exposure[0].y, 1e-12)) / LN10;
}
