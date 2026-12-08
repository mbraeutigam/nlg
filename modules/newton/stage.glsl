// Newton's rings: air gap t(r) = r² / (2R) between the curved film and the flat glass around a contact point. Thin air
// film in transmission: factor 1 + V · cos(4π t / λ) per channel (λ = 610, 550, 465 nm). The visibility V fades with the
// ring order m = 2t / 550 nm (coherence, exp(−m / 6)) and toward the edge of the patch (from half its radius).
// R follows from the patch radius r_p: 12 rings at 550 nm up to r_p (in pack_newton).
// Position on the film: q in µm from the frame center (crop frame_w, frame_h, centered; swapped in the rotated viewfinder).
// mod_newton[0] = (on, V, count, 0), [1] = (frame_w, frame_h, 0, 0),
// [2 … 5] per patch: (x, y as a fraction of the half frame, radius r_p (µm), 1 / (2R) (1/µm))
const vec3 NEWTON_LAMBDA = vec3(0.610, 0.550, 0.465);  // µm
const float NEWTON_COHERENCE = 6.0;                    // ring order at which V falls to 1/e

vec3 newton_aging_color(vec3 c, vec2 px) {
    vec2 fr = f.mod_newton[1].xy;
    vec2 ts = lens_aspect();
    if ((ts.x >= ts.y) != (f.geo.x >= f.geo.y)) fr = fr.yx;
    vec2 q = (px - 0.5 * f.geo.xy) * f.geo.z;
    vec2 hf = 0.5 * f.geo.xy * fr * f.geo.z;
    int n = int(f.mod_newton[0].z + 0.5);
    vec3 g = vec3(1.0);
    for (int i = 0; i < 4; ++i) {
        if (i >= n) break;
        vec4 pt = f.mod_newton[2 + i];
        float r = length(q - pt.xy * hf);
        if (r >= pt.z) continue;
        float t = r * r * pt.w;
        float v = f.mod_newton[0].y * exp(-2.0 * t / (0.550 * NEWTON_COHERENCE)) *
                  (1.0 - smoothstep(0.5 * pt.z, pt.z, r));
        g *= 1.0 + v * cos(12.5663706 * t / NEWTON_LAMBDA);
    }
    return c * g;
}
