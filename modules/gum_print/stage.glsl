// Gum print. Lightness of the output v = L*/100 = 1.16 · Y^(1/3) − 0.16. Brush noise s = value_noise in stroke
// coordinates (along, across the direction of the strokes, 6 mm × 0.6 mm on the film) − 0.5, own stream per coat;
// bristle streaks b (2 mm × 0.12 mm), faded out below ~2 px per streak.
// Gum bichromate: coat k of n = round(c) holds pigment where v + 0.25 · brush · s < t_k = 1 − (k + 1) / (c + 1), soft
// step of half width 0.5 / (c + 1), c = coats unrounded (short tonal range per coat; the noise shifts the edge:
// unevenly washed-off gum).
// Bromoil: one ink layer, tone a = 1 − v + 0.25 · brush · s, ink grain: a · (1 + 0.4 (2g − 1)) with value noise g
// of 40 µm cells, faded in over 1 … 2 px per cell.
// Carbon: one continuous pigment layer, tone = clamp(max(−log10 Y, 0) / 2.2, 0, 1) (the gelatin relief is as thick as
// the exposure through the negative), brush 0 (smooth transfer); further tissues in register (coats > 1) add
// 0.25 · (coats − 1) · tone² (multiple carbon: deeper shadows).
// Pigment by Beer-Lambert: paper · exp2(Σ tone_k · layer_k · log2 T_k), layer_k = 1 + brush · (0.6 s + 0.5 b).
// mod_gum_print[0] = (on, amount, mode 0 gum / 1 bromoil / 2 carbon, n), [1] = (paper rgb, brush),
// [2] = (cos, sin of the stroke direction, half width of the tone step, carbon extra), [3 + k] = (log2 transmission
// of coat k rgb, threshold t_k)
const float GUM_PRINT_ALONG_UM = 6000.0;
const float GUM_PRINT_ACROSS_UM = 600.0;
const float GUM_PRINT_BRISTLE_ALONG_UM = 2000.0;
const float GUM_PRINT_BRISTLE_ACROSS_UM = 120.0;
const float GUM_PRINT_EDGE = 0.25;
const float GUM_PRINT_LAYER = 0.6;
const float GUM_PRINT_BRISTLE = 0.5;
const float GUM_PRINT_GRAIN_UM = 40.0;
const float GUM_PRINT_GRAIN = 0.4;
const float GUM_PRINT_CARBON_RANGE = 2.2;

vec3 gum_print_print_color(vec3 c, vec2 px) {
    vec4 h = f.mod_gum_print[0];
    float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 0.0);
    float v = 1.16 * pow(y, 1.0 / 3.0) - 0.16;
    vec2 um = px * f.geo.z;
    vec2 d = f.mod_gum_print[2].xy;
    vec2 q = vec2(d.x * um.x + d.y * um.y, d.x * um.y - d.y * um.x);  // along, across the strokes
    float brush = f.mod_gum_print[1].w;
    float w = f.mod_gum_print[2].z;
    float wb = smoothstep(1.5, 3.0, GUM_PRINT_BRISTLE_ACROSS_UM / f.geo.z);
    float wg = smoothstep(1.0, 2.0, GUM_PRINT_GRAIN_UM / f.geo.z);
    int n = int(h.w);
    vec3 lt = vec3(0.0);
    for (int k = 0; k < 3; ++k) {
        if (k >= n) break;
        float s = value_noise(q / vec2(GUM_PRINT_ALONG_UM, GUM_PRINT_ACROSS_UM), 71u + uint(k)) - 0.5;
        float b = wb * (value_noise(q / vec2(GUM_PRINT_BRISTLE_ALONG_UM, GUM_PRINT_BRISTLE_ACROSS_UM), 75u + uint(k)) - 0.5);
        vec4 pg = f.mod_gum_print[3 + k];
        float tone;
        if (h.z > 1.5) {
            tone = clamp(max(-log2(max(y, 1e-4)) * 0.30102999566, 0.0) / GUM_PRINT_CARBON_RANGE, 0.0, 1.0);
            tone += f.mod_gum_print[2].w * tone * tone;
        } else if (h.z > 0.5) {
            float a = clamp(1.0 - v + GUM_PRINT_EDGE * brush * s, 0.0, 1.0);
            float g = value_noise(um / GUM_PRINT_GRAIN_UM, 81u);
            tone = clamp(a * (1.0 + wg * GUM_PRINT_GRAIN * (2.0 * g - 1.0)), 0.0, 1.0);
        } else {
            tone = 1.0 - smoothstep(pg.w - w, pg.w + w, v + GUM_PRINT_EDGE * brush * s);
        }
        float layer = max(1.0 + brush * (GUM_PRINT_LAYER * s + GUM_PRINT_BRISTLE * b), 0.0);
        lt += tone * layer * pg.xyz;
    }
    vec3 o = f.mod_gum_print[1].xyz * exp2(lt);
    return mix(c, o, h.y);
}
