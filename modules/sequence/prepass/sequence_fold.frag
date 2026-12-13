#version 450
#extension GL_GOOGLE_include_directive : require
// Fold of a burst (docs/50 #41 to #45): share of frame k in the folded scene image (XYZ, sensor orientation), added up
// over the frames by MultiExposure::record_fold. scene_tex = frame k (also the main frame, k = 0), main_tex = the main
// frame. Uses only the core texture scene_tex and the geometry of modules/sequence/stage.glsl, nothing from set 1.

#include "film_common.glsl"

layout(set = 2, binding = 0) uniform sampler2D main_tex;

layout(push_constant) uniform Params {
    layout(offset = 32) vec4 mode;  // frame k, kind, slit, reverse
    vec4 ux;                        // upright x axis of the crop, w = number of frames n
    vec4 uy;                        // upright y axis of the crop
} fold;

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

void main() {
    vec2 size = vec2(textureSize(scene_tex, 0));
    vec2 p = gl_FragCoord.xy / size;
    float k = fold.mode.x, kind = fold.mode.y, n = fold.ux.w;
    vec3 c = vec3(0.0);
    if (kind < 1.5) {
        vec2 q;
        float w = sequence_band(p, size, kind, fold.mode.z, fold.mode.w, k, n, fold.ux.xyz, fold.uy.xyz, q);
        if (w > 0.0) c = w * textureLod(scene_tex, q, 0.0).rgb;
    } else if (kind < 2.5) {
        // Chronophotography: the light above the first frame adds up. Gate over the ratio of the luminances (all three
        // channels alike, mean of 4 x 4 samples 2 px apart), so noise and small changes of the still background do not add up.
        c = texelFetch(scene_tex, ivec2(gl_FragCoord.xy), 0).rgb;
        if (k > 0.5) {
            float yc = 0.0, yb = 0.0;
            for (int i = 0; i < 16; ++i) {
                vec2 q = p + 2.0 * (vec2(float(i % 4), float(i / 4)) - 1.5) / size;
                yc += textureLod(scene_tex, q, 0.0).y;
                yb += textureLod(main_tex, q, 0.0).y;
            }
            float ev = log2((max(yc / 16.0, 0.0) + 0.005) / (max(yb / 16.0, 0.0) + 0.005));
            c = max(c - texelFetch(main_tex, ivec2(gl_FragCoord.xy), 0).rgb, 0.0) * smoothstep(0.15, 0.5, ev);
        }
    } else {
        vec2 q, tap;
        float cov;
        float cell = sequence_cell(p, size, kind, fold.ux.xyz, fold.uy.xyz, q, tap, cov);
        if (cov > 0.0 && abs(mod(cell, n) - k) < 0.5) {
            for (int i = 0; i < 16; ++i) c += textureLod(scene_tex, q + tap * (vec2(float(i % 4), float(i / 4)) - 1.5), 0.0).rgb;
            c *= cov / 16.0;
        }
    }
    color = vec4(c, 1.0);
}
