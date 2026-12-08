// Instant film chemistry. The rollers spread the reagent along the long axis of the frame from the pod at the end with
// the larger coordinate (right or bottom). s = spread distance 0 (pod) … 1 (far edge), a = −1 … 1 across.
// (a) Reagent front: 1 − amount · (0.05 + 0.15 · a⁴) + 0.04 · amount · n(a, s), n a fixed sum of sines (blotchy edge);
//     beyond it the image stays undeveloped: mix to light blank (0.80, 0.80, 0.76) with weight 0.9 · smoothstep(±0.03).
// (b) Roller marks: factor 1 + 0.04 · amount · bands(s), three sines across the spread direction.
// (c) Cast: gain per channel exp(cast · (−0.12, 0.02, 0.05)), normalized to luminance 1 (pack_instant_chem).
// Frame: crop frame_w, frame_h centered in the output image (swapped in the rotated viewfinder), q in µm.
// mod_instant_chem[0] = (on, amount, 0, 0), [1] = (gain r, g, b, 0), [2] = (frame_w, frame_h, 0, 0)
const vec3 INSTANT_CHEM_BLANK = vec3(0.80, 0.80, 0.76);

// Fixed sum of sines over (a, s), amplitudes sum to 1
float instant_chem_wave(vec2 x) {
    return 0.35 * sin(dot(x, vec2(6.0, 3.4)) + 0.4) + 0.25 * sin(dot(x, vec2(-10.6, 8.2)) + 2.2) +
           0.20 * sin(dot(x, vec2(17.8, -4.6)) + 4.1) + 0.12 * sin(dot(x, vec2(-27.4, -18.2)) + 1.3) +
           0.08 * sin(dot(x, vec2(42.6, 13.4)) + 5.6);
}

vec3 instant_chem_aging_color(vec3 c, vec2 px) {
    vec3 o = c * f.mod_instant_chem[1].xyz;
    float amt = f.mod_instant_chem[0].y;
    if (amt > 0.0) {
        vec2 fr = f.mod_instant_chem[2].xy;
        vec2 ts = lens_aspect();
        if ((ts.x >= ts.y) != (f.geo.x >= f.geo.y)) fr = fr.yx;
        vec2 q = (px - 0.5 * f.geo.xy) * f.geo.z;
        vec2 hf = 0.5 * f.geo.xy * fr * f.geo.z;
        bool wide = hf.x >= hf.y;
        float a = wide ? q.y / hf.y : q.x / hf.x;
        float s = 0.5 * (1.0 - (wide ? q.x / hf.x : q.y / hf.y));
        float bands = 0.6 * sin(45.9 * s + 0.4) + 0.3 * sin(112.5 * s + 2.1) + 0.1 * sin(257.6 * s + 4.0);
        o *= 1.0 + 0.04 * amt * bands;
        float a2 = a * a;
        float front = 1.0 - amt * (0.05 + 0.15 * a2 * a2) + 0.04 * amt * instant_chem_wave(vec2(a, s));
        o = mix(o, INSTANT_CHEM_BLANK, 0.9 * smoothstep(front - 0.03, front + 0.03, s));
    }
    return o;
}
