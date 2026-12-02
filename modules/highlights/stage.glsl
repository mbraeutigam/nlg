// Highlights: shoulder of the output over the brightness Y (linear), hue stays. Y' = Y + k·t·(1 − t)·(1 − 0.18) with
// t = (Y − 0.18)/(1 − 0.18): middle gray and white stay, in between brighter (k > 0, formerly into the white) or darker
// (k < 0, more detail at the top). Increasing for |k| < 1; above that (Y > 1) unchanged.
// mod_highlights[0] = (on, k, 0, 0)
vec3 highlights_print_color(vec3 c, vec2 px) {
    float k = f.mod_highlights[0].y;
    float y = dot(c, vec3(0.2126, 0.7152, 0.0722));
    if (y <= 0.18 || y >= 1.0) return c;
    float t = (y - 0.18) / 0.82;
    return c * ((y + k * t * (1.0 - t) * 0.82) / y);
}
