// Dodge and burn (docs/13 §6.2): texture dodge_ev at ¼ resolution (baked from the table print_ev) in EV,
// added to the start value. px = pixel center in the whole output image.
// mod_dodge[0] = (an, 0, width, height of the texture)
float dodge_print_ev(float ev, vec2 px) {
    return ev + textureLod(dodge_ev, quarter_coord(px, f.mod_dodge[0].zw), 0.0).r;
}
