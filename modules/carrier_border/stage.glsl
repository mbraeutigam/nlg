// Filed negative carrier: q = position in µm on the film from the centre of the image crop, e = distance from the
// edge of the crop inwards (µm), W = border width. Edge of the film gate (straight) at e = W, filed edge of the carrier
// at e_f = W · (0.35 + 0.3 · r · (2 n₁ − 1)) + 0.12 · W · r · (2 n₂ − 1), value noise n₁ on 2 mm, n₂ on 0.25 mm
// (file marks), r = rough. Between e_f and W the clear film prints black (density 1.9), outside e_f the paper stays
// white (covered by the easel). Edges smoothed over ± 0.7 px. Mixed with amount.
// mod_carrier_border[0] = (on, amount, W in µm, rough), [1] = (crop frame_w, frame_h, 0, 0)
const float CARRIER_BORDER_BLACK = 0.0126;
const float CARRIER_BORDER_PAPER = 0.88;

vec3 carrier_border_aging_color(vec3 c, vec2 px) {
    vec4 h = f.mod_carrier_border[0];
    vec2 fr = frame_turned(f.mod_carrier_border[1].xy);
    vec2 q = (px - 0.5 * f.geo.xy) * f.geo.z;
    vec2 hf = 0.5 * f.geo.xy * fr * f.geo.z;
    float e = min(hf.x - abs(q.x), hf.y - abs(q.y));
    float r = h.w;
    float ef = h.z * (0.35 + 0.3 * r * (2.0 * value_noise(q / 2000.0, 101u) - 1.0)) +
               0.12 * h.z * r * (2.0 * value_noise(q / 250.0, 102u) - 1.0);
    float a = 0.7 * f.geo.z;
    float paper = 1.0 - smoothstep(ef - a, ef + a, e);
    float black = (1.0 - paper) * (1.0 - smoothstep(h.z - a, h.z + a, e));
    vec3 o = mix(c, vec3(CARRIER_BORDER_BLACK), h.y * black);
    return mix(o, vec3(CARRIER_BORDER_PAPER), h.y * paper);
}
