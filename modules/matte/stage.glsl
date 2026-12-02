// Matte: raised black m (linear): output m + (1 − m)·c, white stays.
// mod_matte[0] = (on, m, 0, 0)
vec3 matte_print_color(vec3 c, vec2 px) {
    return f.mod_matte[0].y + (1.0 - f.mod_matte[0].y) * c;
}
