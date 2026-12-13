// Glass lantern slide: q = position in mm on the slide from the centre of the image crop, short side of the crop =
// 82.55 mm (3 1/4 inch). Opening of the paper mask: rounded rectangle, mask_mm inside the edge of the glass, corner
// radius = corner · half of its short side; o = signed distance to it (> 0 = under the mask). Binding tape: e = distance
// from the edge of the glass inwards + 0.3 mm · (2 n₁ − 1) (laid by hand, value noise n₁ on 15 mm), tape where e <
// tape_mm, with fibres: mean n of two value noises on 1.4 mm × 0.12 mm, turned by + 0.5 and − 0.6 rad, brightness
// 1 ± 0.4, less in large pixels. Edges smoothed over ± 0.7 px. Mixed with amount.
// mod_lantern_slide[0] = (on, amount, mask_mm, tape_mm), [1] = (crop frame_w, frame_h, corner, 0)
const float LANTERN_SLIDE_SHORT_MM = 82.55;
const float LANTERN_SLIDE_MASK = 0.012;
const float LANTERN_SLIDE_TAPE = 0.035;
const vec2 LANTERN_SLIDE_FIBRE_MM = vec2(1.4, 0.12);  // length, width
const vec2 LANTERN_SLIDE_DIR1 = vec2(0.87758256, 0.47942554);   // cos, sin of 0.5
const vec2 LANTERN_SLIDE_DIR2 = vec2(0.82533561, -0.56464247);  // cos, sin of -0.6

float lantern_slide_fibre(vec2 q, vec2 d, uint s) {
    return value_noise(vec2(dot(q, d), dot(q, vec2(-d.y, d.x))) / LANTERN_SLIDE_FIBRE_MM, s);
}

vec3 lantern_slide_aging_color(vec3 c, vec2 px) {
    vec4 h = f.mod_lantern_slide[0];
    vec2 hp = 0.5 * f.geo.xy * frame_turned(f.mod_lantern_slide[1].xy);
    float s = 0.5 * LANTERN_SLIDE_SHORT_MM / min(hp.x, hp.y);
    vec2 q = (px - 0.5 * f.geo.xy) * s;
    vec2 aq = abs(q);
    vec2 hf = hp * s;
    vec2 b = hf - h.z;
    float r = f.mod_lantern_slide[1].z * min(b.x, b.y);
    vec2 d = aq - b + r;
    float o = length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - r;
    float e = min(hf.x - aq.x, hf.y - aq.y) + 0.3 * (2.0 * value_noise(q / 15.0, 141u) - 1.0);
    float a = 0.7 * s;
    float mask = smoothstep(-a, a, o);
    float tape = 1.0 - smoothstep(h.w - a, h.w + a, e);
    float g = 0.4 * min(1.0, LANTERN_SLIDE_FIBRE_MM.y / s);
    float n = 0.5 * (lantern_slide_fibre(q, LANTERN_SLIDE_DIR1, 142u) +
                     lantern_slide_fibre(q, LANTERN_SLIDE_DIR2, 143u));
    float fibre = 1.0 + g * (2.0 * n - 1.0);
    vec3 m = mix(c, vec3(LANTERN_SLIDE_MASK), h.y * mask);
    return mix(m, vec3(LANTERN_SLIDE_TAPE * fibre), h.y * tape);
}
