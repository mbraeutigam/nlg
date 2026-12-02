// Paper texture (wave N2, docs/33 L3): relief of the paper surface, light from the top left. Height h from two layers of
// value noise (vnoise of the core, size s and 0.37 · s); factor 1 + 0.12 · strength · (h(um) − h(um − 0.3 · s)).
// Position on the film in µm (px · µm per pixel): same size in viewfinder and photo.
// mod_paper_texture[0] = (on, strength 0 … 1, structure size (µm), 0)
vec3 paper_texture_aging_color(vec3 c, vec2 px) {
    vec2 um = px * f.geo.z;
    float s = max(f.mod_paper_texture[0].z, 5.0);
    float h0 = vnoise(um / s) * 0.65 + vnoise(um / (0.37 * s)) * 0.35;
    float h1 = vnoise((um + vec2(-0.3 * s, -0.3 * s)) / s) * 0.65
             + vnoise((um + vec2(-0.3 * s, -0.3 * s)) / (0.37 * s)) * 0.35;
    return c * (1.0 + f.mod_paper_texture[0].y * 0.12 * (h0 - h1));
}
