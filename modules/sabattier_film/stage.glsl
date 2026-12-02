// Sabattier on film (docs/13 §6.4), with Mackie lines d₂ ← d₂ · e^(−m · max(0, G ⊛ d₁τ − d₁τ)) from the texture
// sabattier_film_mackie (prepass sabattier_film_src → adj_blur, strip size). px = pixel center in the whole output image.
// mod_sabattier_film[0] = (on = selected, p(τ), q(τ), Mackie strength m or 0 without texture),
// [1] = (H₂ per layer r, g, b, 0), [2] = (D-max per layer r, g, b, 0)

// First image at time τ: d₁τ = p · (D − fog); input of the Mackie lines (sabattier_film_src)
vec3 sabattier_film_first(vec3 dens) {
    vec3 span = max(f.mod_sabattier_film[2].xyz - f.fog.xyz, vec3(1e-3));
    return f.mod_sabattier_film[0].y * clamp(dens - f.fog.xyz, vec3(0.0), span);
}

vec3 sabattier_film_negative_develop(vec3 dens, vec3 log_h, vec2 px) {
    vec3 span = max(f.mod_sabattier_film[2].xyz - f.fog.xyz, vec3(1e-3));
    vec3 d = clamp(dens - f.fog.xyz, vec3(0.0), span);
    vec3 d1t = f.mod_sabattier_film[0].y * d;
    vec3 h2 = f.mod_sabattier_film[1].xyz * pow(vec3(10.0), -d1t) * max(1.0 - d1t / span, 0.0);
    vec3 out_d;
    for (int i = 0; i < 3; ++i) {
        float c2 = curve(d_curves, (log(max(h2[i], 1e-12)) / LN10 - f.d_lo[i]) / (f.d_hi[i] - f.d_lo[i]), i, 1024.0, 3.0)
                   - f.fog[i];
        float d2 = f.mod_sabattier_film[0].z * max(c2, 0.0);
        float m = f.mod_sabattier_film[0].w;
        if (m > 0.0) d2 *= exp(-m * max(0.0, texelFetch(sabattier_film_mackie, ivec2(px - f.tile.xy), 0)[i] - d1t[i]));
        out_d[i] = f.fog[i] + min(d[i] + d2, span[i]);
    }
    return out_d;
}
