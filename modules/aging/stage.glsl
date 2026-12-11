// Fading and yellowing (wave N2, docs/33) on the finished output (linear).
// Fading: less density per dye, at most 60 % (without any dye dark gray would turn into a pure color).
// Yellowing: factor (1, 0.95, 0.80) proportionally.
// mod_aging[0] = (an, fading 0 … 1, yellowing 0 … 1, 0);
// Silver mirroring: in dense areas (luminance density D = −log10 Y) the output mixes toward a cool grey-blue sheen,
// m = 0.85 · silvering · smoothstep(0.5, 1.5, D) · edge, edge = 0.3 + 0.7 · exp(−e / 0.15), e = distance to the nearest
// edge of the frame over the short half side (0 at the edge, 1 in the middle).
// mod_aging[1] = (share per dye: cyan → red, magenta → green, yellow → blue, 0)
// mod_aging[2] = (silvering, frame_w, frame_h, 0)
const vec3 AGING_SHEEN = vec3(0.10, 0.12, 0.16);  // linear sRGB: silver mirror reflecting a dim room, cool grey-blue

vec3 aging_aging_color(vec3 c, vec2 px) {
    if (f.mod_aging[0].y > 0.0) c = pow(max(c, 0.0), vec3(1.0) - 0.6 * f.mod_aging[0].y * f.mod_aging[1].xyz);
    if (f.mod_aging[0].z > 0.0) c *= mix(vec3(1.0), vec3(1.0, 0.95, 0.80), f.mod_aging[0].z);
    if (f.mod_aging[2].x > 0.0) {
        vec2 hf = 0.5 * f.geo.xy * frame_turned(f.mod_aging[2].yz);  // half extents of the frame (px)
        vec2 d = hf - abs(px - 0.5 * f.geo.xy);                       // distance to the edges (px)
        float e = clamp(min(d.x, d.y) / max(min(hf.x, hf.y), 1.0), 0.0, 1.0);
        float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 1e-6);
        float dens = -log2(y) * 0.30102999566;
        float m = 0.85 * f.mod_aging[2].x * smoothstep(0.5, 1.5, dens) * (0.3 + 0.7 * exp(-e / 0.15));
        c = mix(c, AGING_SHEEN, m);
    }
    return c;
}
