// Photogravure, collotype, rotogravure. Luminance density of the output x = max(−log10 Y, 0); ink density with a soft
// shoulder D = Dmax · tanh(x / Dmax) (slope 1 in the highlights, reaches Dmax early: velvety shadows). Ink grain in
// cells of c µm on the film (q = µm / c), amplitude 0.6 faded in over 0.75 … 2 px per cell:
// kind 0 aquatint: D · (1 + A (1 − 2n)), n = value noise (resin particles keep the copper free of ink);
// kind 1 reticulated gelatin (cells 0.6 c): D · (1 + 1.4 A (0.357 − |2n − 1|)) (ink on the network of ridges);
// kind 2 square cell screen at 45°: walls (half width 0.12, so 0.24 of the cell) carry the ink only in the shadows,
// D · mix(1, (D/Dmax)², A · wall), wall anti-aliased over 1 px.
// Plate mark: outside the plate (margin 1.5 mm · plate_mark inside the frame edge) bare paper; inside a plate tone of
// density 0.05 · plate_mark; at the plate edge a shadow line of density 0.3 · plate_mark, exp(−(d / w)²),
// w = max(60 µm, 1 px).
// Ink by Beer-Lambert: paper · exp2(−D_total · s), s = relative ink density per channel · log2(10).
// mod_gravure[0] = (on, amount, kind, Dmax), [1] = (paper rgb, cell µm), [2] = (s rgb, plate_mark),
// [3] = (frame_w, frame_h, margin µm, 0)
const float GRAVURE_GRAIN = 0.6;
const float GRAVURE_COLLO_CELL = 0.6;
const float GRAVURE_COLLO_MEAN = 0.357;  // mean of |2n − 1| of the value noise
const float GRAVURE_COLLO_GAIN = 1.4;
const float GRAVURE_WALL = 0.12;  // half width of the cell wall (cells)
const float GRAVURE_TONE = 0.05;
const float GRAVURE_LINE = 0.3;
const float GRAVURE_LINE_UM = 60.0;

vec3 gravure_print_color(vec3 c, vec2 px) {
    vec4 h = f.mod_gravure[0];
    float dmax = h.w;
    float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 1e-4);
    float x = max(-log2(y) * 0.30102999566, 0.0);
    float d = dmax * tanh(x / dmax);
    vec2 um = px * f.geo.z;
    float cell = f.mod_gravure[1].w;
    if (h.z < 0.5) {
        float a = GRAVURE_GRAIN * smoothstep(0.75, 2.0, cell / f.geo.z);
        d *= 1.0 + a * (1.0 - 2.0 * value_noise(um / cell, 91u));
    } else if (h.z < 1.5) {
        float cc = GRAVURE_COLLO_CELL * cell;
        float a = GRAVURE_GRAIN * smoothstep(0.75, 2.0, cc / f.geo.z);
        float r = abs(2.0 * value_noise(um / cc, 93u) - 1.0);
        d *= 1.0 + GRAVURE_COLLO_GAIN * a * (GRAVURE_COLLO_MEAN - r);
    } else {
        float cpx = cell / f.geo.z;
        float a = GRAVURE_GRAIN * smoothstep(0.75, 2.0, cpx);
        vec2 q = vec2(um.x + um.y, um.y - um.x) * (0.70710678 / cell);
        vec2 g = abs(fract(q) - 0.5);
        float aa = 0.5 / max(cpx, 1e-3);
        float wall = smoothstep(0.5 - GRAVURE_WALL - aa, 0.5 - GRAVURE_WALL + aa, max(g.x, g.y));
        float t = d / dmax;
        d *= mix(1.0, t * t, a * wall);
    }
    vec4 pm = f.mod_gravure[2];
    vec4 fr = f.mod_gravure[3];
    vec2 hf = 0.5 * f.geo.xy * frame_turned(fr.xy);
    vec2 e = hf - abs(px - 0.5 * f.geo.xy);
    float de = min(e.x, e.y) * f.geo.z - fr.z;  // distance to the plate edge (µm, inside > 0)
    float inside = clamp(de / f.geo.z + 0.5, 0.0, 1.0);
    float lw = max(GRAVURE_LINE_UM, f.geo.z);
    float line = pm.w > 0.0 ? exp(-(de * de) / (lw * lw)) : 0.0;
    float dt = inside * (d + GRAVURE_TONE * pm.w) + GRAVURE_LINE * pm.w * line;
    vec3 o = f.mod_gravure[1].xyz * exp2(-dt * pm.xyz);
    return mix(c, o, h.y);
}
