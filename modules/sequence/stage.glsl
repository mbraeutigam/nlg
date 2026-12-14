// Frame sequence: geometry shared by the hook (single frame) and the fold of the burst (prepass/sequence_fold.frag).
// Positions p are uv of the scene image (sensor orientation); ux, uy map p to the upright image crop: x = ux.xy · p +
// ux.z (0 left … 1 right), y = uy.xy · p + uy.z (0 top … 1 bottom). size = scene image in pixels.
// mod_sequence[0] = (on, kind, slit, reverse), [1] = (ux, 1 = single frame shown in the cells of kind 3 or 4),
// [2] = (uy, factor of the longer exposure in low light, kind 4)
const float SEQUENCE_GAP = 0.012;         // unexposed gap between two cells, share of the short side of the crop
const float SEQUENCE_CELL_ASPECT = 1.25;  // photo booth: a cell is at most 5:4; the output has the format of the strip
const float SEQUENCE_PAPER_MIN = 0.012;   // direct-positive paper: reflectance of the black and of the white
const float SEQUENCE_PAPER_MAX = 0.87;
const float SEQUENCE_PAPER_K = 0.2434783;  // keeps a reflectance of 0.18: s / (1 - s), s = (0.18 - min) / (max - min)
const vec3 SEQUENCE_PAPER_BASE = vec3(1.0, 0.975, 0.93);
const vec3 SEQUENCE_WHITE = vec3(0.9505, 1.0, 1.089);  // SRGB_TO_XYZ_L * (1, 1, 1)

// Direction in p that moves one crop side along the upright axis a (the map is a turn by 90° steps with a scale)
vec2 sequence_dir(vec2 a) { return a / dot(a, a); }

// Bands of kinds 0 and 1 for frame k of n: weight of the frame at p (triangle or trapezoid in the time t = place along
// the axis in bands; all weights add up to 1) and its sample position q. Kind 0: q = p, crossfade width = slit, at
// least one pixel. Kind 1: full crossfade, the sample lies in the strip of width slit / n in front of the slit (image
// center), so a subject that crosses one strip per frame comes out whole.
float sequence_band(vec2 p, vec2 size, float kind, float slit, float rev, float k, float n, vec3 ux, vec3 uy, out vec2 q) {
    bool columns = kind > 0.5;
    vec3 ax = columns ? ux : uy;
    vec2 dir = sequence_dir(ax.xy);
    float a = dot(ax, vec3(p, 1.0));
    float s = (rev > 0.5 ? 1.0 - a : a) * n - 0.5;
    float c = columns ? 1.0 : max(slit, n / dot(abs(dir), size));
    q = columns ? p + dir * (0.5 + (rev > 0.5 ? k - s : s - k) * slit / n - a) : p;
    return clamp((0.5 * (1.0 + c) - abs(clamp(s, 0.0, n - 1.0) - k)) / c, 0.0, 1.0);
}

// Cells of kinds 3 (2 x 2) and 4 (4 along the long side of the crop): number of the cell at p in reading order, sample
// position q in the frame (the frame fills the cell, centered; kind 4: the whole scene at the zoom of the crop, because
// the crop is only the narrow strip), step = spacing of the 4 x 4 samples in p (box over one
// output pixel), cov = coverage 0 … 1 (0 in the gap, ramp of one pixel at the edge of the cell).
float sequence_cell(vec2 p, vec2 size, float kind, vec3 ux, vec3 uy, out vec2 q, out vec2 tap, out float cov) {
    vec2 dx = sequence_dir(ux.xy), dy = sequence_dir(uy.xy);
    vec2 crop = vec2(dot(abs(dx), size), dot(abs(dy), size));
    vec2 grid = kind < 3.5 ? vec2(2.0) : crop.x > crop.y ? vec2(4.0, 1.0) : vec2(1.0, 4.0);
    float gap = SEQUENCE_GAP * min(crop.x, crop.y), ramp = 0.5;
    vec2 cell = crop / grid, src = crop;
    if (kind > 3.5) {
        cell = (crop + gap) / grid;  // gaps only between the cells, none at the edge of the strip
        cell = min(cell, SEQUENCE_CELL_ASPECT * cell.yx);
        src = vec2(dot(normalize(abs(dx)), size), dot(normalize(abs(dy)), size));
        src *= max(crop.x, crop.y) / max(src.x, src.y);
        ramp = 1.0;  // the crop can lie half a pixel off the center: no dark line at the edge of the strip
    }
    vec2 a = vec2(dot(ux, vec3(p, 1.0)), dot(uy, vec3(p, 1.0)));
    vec2 x = (a - 0.5) * crop / cell + 0.5 * grid;
    vec2 i = clamp(floor(x), vec2(0.0), grid - 1.0);
    vec2 d = (x - i - 0.5) * cell;  // pixels from the center of the cell
    vec2 inner = cell - gap;
    vec2 e = clamp(0.5 * inner - abs(d) + ramp, 0.0, 1.0);
    float m = max(inner.x / src.x, inner.y / src.y);  // scale of the frame in the cell
    vec2 da = d / (m * crop);
    q = 0.5 + dx * da.x + dy * da.y;
    tap = 0.25 / (m * size);
    cov = e.x * e.y;
    return i.y * grid.x + i.x;
}

vec3 sequence_scene_light(vec3 xyz, vec2 p, vec2 px) {
    if (f.mod_sequence[1].w < 0.5) return xyz;
    vec2 q, tap;
    float cov;
    sequence_cell(p, vec2(textureSize(scene_tex, 0)), f.mod_sequence[0].y, f.mod_sequence[1].xyz, f.mod_sequence[2].xyz,
                  q, tap, cov);
    if (cov <= 0.0) return vec3(0.0);
    vec3 sum = vec3(0.0);
    for (int i = 0; i < 16; ++i) sum += scene_xyz(q + tap * (vec2(float(i % 4), float(i / 4)) - 1.5));
    return cov * keep_light(xyz, sum / 16.0, scene_xyz(p));
}

// Kind 4: the paper is orthochromatic, the light counts as neutral light of its blue and green part
vec3 sequence_exposure_light(vec3 xyz, vec2 p, vec2 px) {
    if (f.mod_sequence[0].y < 3.5) return xyz;
    vec3 v = max(dot(PLATE_W_ORTHO, XYZ_TO_SRGB_L * xyz), 0.0) * SEQUENCE_WHITE;
    if (f.mod_sequence[2].w > 1.0) v *= f.mod_sequence[2].w;
    return v;
}

// Kind 4: direct-positive paper, black-and-white and hard: reflectance min + (max − min) · s, s = v / (1 + v), v = K ·
// (Y / 0.18)²; slope 1.5 at middle gray, slightly warm base
vec3 sequence_print_color(vec3 c, vec2 px) {
    if (f.mod_sequence[0].y < 3.5) return c;
    float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 0.0) / 0.18;
    float v = SEQUENCE_PAPER_K * y * y;
    return SEQUENCE_PAPER_BASE * mix(SEQUENCE_PAPER_MIN, SEQUENCE_PAPER_MAX, v / (1.0 + v));
}
