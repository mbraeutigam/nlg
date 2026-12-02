// Fading and yellowing (wave N2, docs/33) on the finished output (linear).
// Fading: less density per dye, at most 60 % (without any dye dark gray would turn into a pure color).
// Yellowing: factor (1, 0.95, 0.80) proportionally.
// mod_aging[0] = (an, fading 0 … 1, yellowing 0 … 1, 0);
// mod_aging[1] = (share per dye: cyan → red, magenta → green, yellow → blue, 0)
vec3 aging_aging_color(vec3 c, vec2 px) {
    if (f.mod_aging[0].y > 0.0) c = pow(max(c, 0.0), vec3(1.0) - 0.6 * f.mod_aging[0].y * f.mod_aging[1].xyz);
    if (f.mod_aging[0].z > 0.0) c *= mix(vec3(1.0), vec3(1.0, 0.95, 0.80), f.mod_aging[0].z);
    return c;
}
