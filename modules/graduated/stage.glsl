// Graduated filter (docs/13 §3.3): second table A with filter (graduated_a_lut, baked from a_lut_grad), mixed
// linearly with the exposure without filter using the gradient mask. px = pixel center in the whole output image.
// mod_graduated[0] = (on, angle (rad), position (mm), width (mm)), [1] = (soft, reversed, 0, 0)

// Gradient mask (masks.gradient): 1 on the dense side; origin at the image center, y pointing up, mm
float graduated_mask(vec2 px) {
    float s = f.geo.z / 1000.0;
    float x = (px.x - 0.5 * f.geo.x) * s;
    float y = (0.5 * f.geo.y - px.y) * s;
    float u = -x * sin(f.mod_graduated[0].y) + y * cos(f.mod_graduated[0].y) - f.mod_graduated[0].z;
    float width = max(f.mod_graduated[0].w, 1e-3);
    float t = clamp(u / width + 0.5, 0.0, 1.0);
    float m = f.mod_graduated[1].x > 0.5 ? t * t * (3.0 - 2.0 * t) : t;
    if (f.mod_graduated[1].y > 0.5) m *= exp(-max(u, 0.0) / (6.0 * width));
    return m;
}

// H = (1 − m) · H(A) + m · H(A with filter), exact (13 §3.3); lut = coordinate in the A-LUT
vec3 graduated_exposure_model(vec3 ln_h, vec3 lut, vec2 px) {
    vec3 h1 = exp(ln_h), h2 = exp(textureLod(graduated_a_lut, lut, 0.0).rgb);
    return log(max(h1 + graduated_mask(px) * (h2 - h1), 1e-30));
}
