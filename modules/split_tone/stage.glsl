// Split toning: toning of the finished image according to its brightness Y (linear). Weight of the highlights w = soft transition
// over ±2.5 stops around the center (balance), factor 1 + (1 − w)·lo + w·hi per channel, then brought back to Y
// (brightness stays). Black stays black; toward white (Y 0.9 … 1) the toning fades out, white stays white.
// mod_split_tone[0] = (on, 0, 0, 0); [1] = (factor − 1 per channel in the shadows (strength included), center (log2 relative to
// 0.18)); [2] = (the same in the highlights, 2 + e (e −1 … 1 transition to all shadows or all highlights))
vec3 split_tone_print_color(vec3 c, vec2 px) {
    float y = dot(c, vec3(0.2126, 0.7152, 0.0722));
    if (y <= 1e-6 || y >= 1.0) return c;
    float w = smoothstep(-2.5, 2.5, log2(y / 0.18) - f.mod_split_tone[1].w);
    float e = f.mod_split_tone[2].w - 2.0;  // balance beyond 80/20: transition to uniform toning
    w = mix(w, e > 0.0 ? 1.0 : 0.0, abs(e));
    vec3 t = c * (1.0 + mix(f.mod_split_tone[1].xyz, f.mod_split_tone[2].xyz, w));
    float yt = dot(t, vec3(0.2126, 0.7152, 0.0722));
    t = max(t, 0.0) * (y / max(yt, 1e-6));
    return mix(t, c, smoothstep(0.9, 1.0, y));
}
