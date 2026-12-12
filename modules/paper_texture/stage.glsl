// Paper texture (wave N2, docs/33 L3): relief of the paper surface, light from the top left. Height h from two layers of
// value noise (vnoise of the core, size s and 0.37 · s); factor 1 + 0.12 · strength · (h(um) − h(um − 0.3 · s)).
// Position on the film in µm (px · µm per pixel): same size in viewfinder and photo.
// mod_paper_texture[0] = (on, strength 0 … 1, structure size (µm), kind)
// kind 1 to 3 (README): own height h and the same relief from the top left. 1 watercolour paper: coarser noise, ink
// density scaled by 1 + 0.4 · strength · (0.5 − h) (it collects in the hollows). 2 Japanese paper: three layers of
// stretched value noise in three directions (cells 6 s along and 0.5 s across the fibre, slightly bent), thresholded;
// fibres reflect more, the thin paper between them less (mean PAPER_TEXTURE_FIBRE_MEAN: the paper white stays on
// average). 3 canvas: plain weave of threads with spacing s, thread on top alternating per cell, thickness varying.
// mod_paper_texture[0].w = kind (0 = photo paper as before)
const vec2 PAPER_TEXTURE_DIRS[3] = vec2[3](vec2(0.95534, 0.29552), vec2(-0.73369, 0.67948), vec2(-0.22165, -0.97513));
const float PAPER_TEXTURE_FIBRE_MEAN = 0.183;

float paper_texture_fibres(vec2 um, float s) {
    float F = 0.0;
    for (int i = 0; i < 3; ++i) {
        vec2 d = PAPER_TEXTURE_DIRS[i];
        float o = float(i);
        float bend = 1.5 * vnoise(um / (6.0 * s) + 31.0 * o);
        vec2 q = vec2(dot(um, d) / (6.0 * s), (d.x * um.y - d.y * um.x) / (0.5 * s) + bend) + 17.0 * o;
        F += smoothstep(0.75, 0.92, vnoise(q));
    }
    return min(F, 1.0);
}

float paper_texture_weave(vec2 um, float s) {
    vec2 q = um / s;
    vec2 i = floor(q);
    vec2 t = q - i;
    float sx = sin(3.14159265 * t.x), sy = sin(3.14159265 * t.y);
    bool warp = mod(i.x + i.y, 2.0) < 0.5;
    float h = warp ? sx * (0.4 + 0.6 * sy) : sy * (0.4 + 0.6 * sx);
    return h * (0.8 + 0.4 * vnoise(um / (5.0 * s)));
}

float paper_texture_height(vec2 um, float s, int kind) {
    if (kind == 1) return vnoise(um / s) * 0.7 + vnoise(um / (0.45 * s)) * 0.3;
    if (kind == 2) return paper_texture_fibres(um, s);
    return paper_texture_weave(um, s);
}

vec3 paper_texture_aging_color(vec3 c, vec2 px) {
    vec2 um = px * f.geo.z;
    float s = max(f.mod_paper_texture[0].z, 5.0);
    int kind = int(f.mod_paper_texture[0].w);
    if (kind > 0) {
        float a = f.mod_paper_texture[0].y;
        float h0 = paper_texture_height(um, s, kind);
        float h1 = paper_texture_height(um + vec2(-0.3 * s, -0.3 * s), s, kind);
        if (kind == 1) return pow(max(c, vec3(0.0)), vec3(1.0 + 0.4 * a * (0.5 - h0))) * (1.0 + a * 0.18 * (h0 - h1));
        if (kind == 2) return c * ((1.0 + a * 0.12 * (h0 - h1)) * (1.0 + a * 0.15 * (h0 - PAPER_TEXTURE_FIBRE_MEAN)));
        return c * (1.0 + a * 0.3 * (h0 - h1));
    }
    float h0 = vnoise(um / s) * 0.65 + vnoise(um / (0.37 * s)) * 0.35;
    float h1 = vnoise((um + vec2(-0.3 * s, -0.3 * s)) / s) * 0.65
             + vnoise((um + vec2(-0.3 * s, -0.3 * s)) / (0.37 * s)) * 0.35;
    return c * (1.0 + f.mod_paper_texture[0].y * 0.12 * (h0 - h1));
}
