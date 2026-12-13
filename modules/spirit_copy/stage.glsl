// Spirit duplicator copy: x = max(−log10 Y, 0) density of the print (Y = luminance of the output). Thermal master: dye
// layer m = smoothstep(0.3, 1.2, x) (dark parts heat up and take the dye over), plus 0.015 tint of the whole sheet.
// Dye load of the copy L = (1 − 0.75 · run) · (1 − 0.6 · fade · v) · (1 + 0.25 · (1 + run) · (2 n − 1)),
// v = position along the sheet (0 at the leading edge = top of the upright photo, 1 at its bottom), n = value noise on
// 1.5 mm (uneven moistening).
// Color by Beer-Lambert: paper · (dye / paper)^(L · (m + 0.015)), dye = full violet layer. Mixed with amount.
// mod_spirit_copy[0] = (on, amount, run, fade), [1] = (cx, cy, c, 0): v = cx · px.x / width + cy · px.y / height + c
const vec3 SPIRIT_COPY_PAPER = vec3(0.86, 0.85, 0.80);
const vec3 SPIRIT_COPY_DYE = vec3(0.20, 0.04, 0.45);

vec3 spirit_copy_aging_color(vec3 c, vec2 px) {
    vec4 h = f.mod_spirit_copy[0];
    float y = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 1e-4);
    float x = max(-log2(y) * 0.30102999566, 0.0);
    float m = smoothstep(0.3, 1.2, x) + 0.015;
    float v = clamp(dot(vec3(px / f.geo.xy, 1.0), f.mod_spirit_copy[1].xyz), 0.0, 1.0);
    float n = value_noise(px * f.geo.z / 1500.0, 91u);
    float l = (1.0 - 0.75 * h.z) * (1.0 - 0.6 * h.w * v) * (1.0 + 0.25 * (1.0 + h.z) * (2.0 * n - 1.0));
    vec3 pr = SPIRIT_COPY_PAPER * pow(SPIRIT_COPY_DYE / SPIRIT_COPY_PAPER, vec3(l * m));
    return mix(c, pr, h.y);
}
