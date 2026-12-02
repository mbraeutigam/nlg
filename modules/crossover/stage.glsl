// Color crossover (docs/33 F1): density offset per layer, blended from the shadows to the highlights according to the
// exposure relative to middle gray (±3 stops). log_h = log10 H per layer, f.expo.y = log10 h_white + EV · log10 2.
// mod_crossover[0] = (an, offset shadows r, g, b), [1] = (offset highlights r, g, b, 0)
vec3 crossover_negative_density(vec3 dens, vec3 log_h, vec2 px) {
    float stops = ((log_h.r + log_h.g + log_h.b) / 3.0 - (f.expo.y + log(0.18) / LN10)) / LOG10_2;
    return max(dens + mix(f.mod_crossover[0].yzw, f.mod_crossover[1].xyz, smoothstep(-3.0, 3.0, stops)), 0.0);
}
