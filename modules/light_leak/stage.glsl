// Light leak (docs/13 §5.4): texture light_leak_leak at ¼ resolution (baked from the table leak), relative to
// h_white; H' = H + leak · h_white, independent of the exposure compensation. px = pixel center in the whole output
// image. mod_light_leak[0] = (on, h_white, width, height of the texture)
vec3 light_leak_exposure_sum(vec3 log_h, vec2 px) {
    vec3 lk = textureLod(light_leak_leak, quarter_coord(px, f.mod_light_leak[0].zw), 0.0).rgb;
    return log(max(pow(vec3(10.0), log_h) + lk * f.mod_light_leak[0].y, 1e-12)) / LN10;
}
