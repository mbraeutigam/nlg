// Light sources (docs/13 §3.1): resample an image to a different size like ndimage.zoom(order=1) in the lab (corner to
// corner) and weight it with a factor. Used for downscaling, for upscaling with accumulation and for copying.
// Bloom "highlights only": mask m = (1 − k) + k · max(Y − threshold, 0) / Y on the resampled light (k = 0: no mask).
// Bloom tint (docs/39 §21): when accumulating, the scattered light is weighted per channel in linear sRGB with tint.rgb
// (Y = 1, the brightness stays); tint.w = 0: no tint, the result is bit-identical to before.
// Neutral bloom: before the tint the scattered light is mixed by the share white.w toward the white of the scene light
// (white.xyz, Y = 1) at equal brightness Y; white.w = 0: unchanged.

// Body of scene_optics_scale.frag (source: texture of the prepass) and scene_optics_scale_scene.frag (source: the
// scene light itself, docs/49 MOD-02); the including file defines SO_DIRECT as 0 or 1.

layout(push_constant) uniform Params {
    vec4 map;   // xy (n_src − 1) / (n_dst − 1) per axis, zw size of the source
    vec4 gain;  // x factor, y share k of the mask, z threshold (Y), w 1 = remainder c − factor · m · c instead of factor · m · c
    vec4 tint;   // rgb factor per channel (linear sRGB), w 1 = tint on
    vec4 white;  // xyz white of the scene light (XYZ, Y = 1), w neutral share (0 = off)
#if SO_DIRECT
    vec4 row0, row1;  // uv mapping of the caller (viewfinder.vert), st = pixel center / size of the source
#endif
} p;

#if SO_DIRECT
#include "film_common.glsl"
// Scene light at the source position q (pixels, center at q + 0.5), as scene_optics_src.frag would have stored it
vec3 tap(vec2 q) {
    const vec3 st = vec3((q + 0.5) / p.map.zw, 1.0);
    return scene_xyz(vec2(dot(p.row0.xyz, st), dot(p.row1.xyz, st))) * f.mod_scene_optics[0].y;
}
#else
layout(set = 0, binding = 0) uniform sampler2D src;
vec3 tap(vec2 q) { return textureLod(src, (q + 0.5) / p.map.zw, 0.0).rgb; }
#endif

layout(location = 0) out vec4 color;

// sRGB (D65) ↔ XYZ, columns like film_common.glsl
const mat3 SRGB_TO_XYZ = mat3(0.4124, 0.2126, 0.0193, 0.3576, 0.7152, 0.1192, 0.1805, 0.0722, 0.9505);
const mat3 XYZ_TO_SRGB = mat3(3.2406, -0.9689, 0.0557, -1.5372, 1.8758, -0.2040, -0.4986, 0.0415, 1.0570);

void main() {
    vec2 s = (gl_FragCoord.xy - 0.5) * p.map.xy;
    // Downscaling: n = round(ratio) samples per axis, evenly over the footprint of the target pixel inside the image,
    // so that every source pixel counts (docs/49 MOD-01, lab modkit.footprint_resize); ratio < 1.5: one sample as before
    const ivec2 n = max(ivec2(1), ivec2(floor(p.map.xy + 0.5)));
    vec3 c;
    if (n.x * n.y == 1) {
        c = tap(s);
    } else {
        const vec2 lo = max(s - 0.5 * p.map.xy, vec2(0.0)), hi = min(s + 0.5 * p.map.xy, p.map.zw - 1.0);
        const vec2 step = (hi - lo) / vec2(n);
        c = vec3(0.0);
        for (int j = 0; j < n.y; ++j)
            for (int i = 0; i < n.x; ++i)
                c += tap(lo + (vec2(i, j) + 0.5) * step);
        c /= float(n.x * n.y);
    }
    float m = 1.0;
    if (p.gain.y > 0.0) {
        float y = max(c.g, 1e-6);  // Y of the scene (XYZ)
        m = (1.0 - p.gain.y) + p.gain.y * max(y - p.gain.z, 0.0) / y;
    }
    if (p.gain.w > 0.5) {
        color = vec4(c - p.gain.x * m * c, 1.0);
    } else {
        vec3 a = p.gain.x * m * c;
        if (p.white.w > 0.0) a = mix(a, a.y * p.white.xyz, p.white.w);
        if (p.tint.w > 0.5) a = SRGB_TO_XYZ * (p.tint.rgb * (XYZ_TO_SRGB * a));
        color = vec4(a, 1.0);
    }
}
