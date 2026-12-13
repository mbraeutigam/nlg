// Dust and scratches (wave N2, docs/33 F7). Dust specks: cells of 600 µm, at most one speck per cell
// (probability 0.08 · dust), radius size · (0.3 … 1), soft edge from 0.6 · radius. Scratches: bands of
// 2500 µm, each band with probability 0.35 · scratches has a slightly waved line (along the film), vertical in the
// upright photo, coverage 0.8. Covered spots go to the color of the dust: light 0.95 (from the negative), dark 0.02 (slide).
// Location on the film in µm (px · µm per pixel): the same size in viewfinder and photo.
// mod_dust[0] = (an, dust 0 … 1, size (µm), scratches 0 … 1); [1] = (light (1) or dark (0), upright photo turned by 90°
// against the film-pass image, 0, 0)
vec3 dust_aging_color(vec3 c, vec2 px) {
    vec2 um = px * f.geo.z;
    float m = 0.0;
    if (f.mod_dust[0].y > 0.0) {  // dust specks: at most one per cell
        float cell = 600.0;
        vec2 ci = floor(um / cell);
        for (int j = -1; j <= 1; ++j)
            for (int i = -1; i <= 1; ++i) {
                vec2 cc = ci + vec2(i, j);
                if (hash12(cc + 17.0) > 0.08 * f.mod_dust[0].y) continue;
                vec2 pos = (cc + vec2(hash12(cc + 3.1), hash12(cc + 7.7))) * cell;
                float r = f.mod_dust[0].z * (0.3 + 0.7 * hash12(cc + 11.3));
                float w = max(r, 0.7 * f.geo.z);  // radius at least 0.7 px, coverage scaled by area (docs/49 MOD-07)
                m = max(m, (r / w) * (r / w) * (1.0 - smoothstep(0.6 * w, w, length(um - pos))));
            }
    }
    if (f.mod_dust[0].w > 0.0) {  // scratches along the film (vertical in the upright photo), slightly waved
        // The viewfinder shows the camera image turned: then the axes swap once more
        if (frame_turned(vec2(f.mod_dust[1].y, 1.0 - f.mod_dust[1].y)).x > 0.5) um = um.yx;
        float band = 2500.0;
        float bi = floor(um.x / band);
        if (hash12(vec2(bi, 5.0)) < 0.35 * f.mod_dust[0].w) {
            float x0 = (bi + hash12(vec2(bi, 9.0))) * band + 40.0 * sin(um.y / 900.0 + bi);
            // Full-cover half-width at least 0.7 px, coverage scaled down to keep its mean (docs/49 MOD-07, like
            // reticulation)
            float k = max(1.0, 0.7 * f.geo.z / 4.0);
            m = max(m, 0.8 / k * (1.0 - smoothstep(4.0 * k, 9.0 * k, abs(um.x - x0))));
        }
    }
    return mix(c, f.mod_dust[1].x > 0.5 ? vec3(0.95) : vec3(0.02), clamp(m, 0.0, 1.0));
}
