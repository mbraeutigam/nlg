// Bas-relief: sandwich of the negative and a black-and-white contact positive, shifted by d on the film. The print of
// the sandwich is the light xyz at p times the transmission of the positive at p + d, which is inverse to the
// luminance there: xyz · ((M + ε) / (Y(p + d) + ε))^w. Even areas go to the middle grey M = 0.18 (w = 1), edges get a
// light and a dark side. ε = 0.01: toe of the positive (it cannot become clearer than its base). w = amount (contrast
// of the positive relative to the negative).
// mod_bas_relief[0] = (on, w, d.x, d.y in µm on the film)
const float BAS_RELIEF_MID = 0.18;
const float BAS_RELIEF_TOE = 0.01;

vec3 bas_relief_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec2 d = f.mod_bas_relief[0].zw / (36000.0 * lens_aspect());
    float ys = max(scene_xyz(p + d).y, 0.0);
    return xyz * pow((BAS_RELIEF_MID + BAS_RELIEF_TOE) / (ys + BAS_RELIEF_TOE), f.mod_bas_relief[0].y);
}
