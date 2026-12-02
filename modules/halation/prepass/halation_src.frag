#version 450
#extension GL_GOOGLE_include_directive : require
// Halation, step 1 (docs/08 §4): exposure of the red layer, downscaled by the factor f (mean over f × f
// pixels of the output image, edge repeated) – like halo() in modules/halation/lab.py. Reads the camera image
// directly at low resolution; a full intermediate image of the exposure is not needed.

#include "film_common.glsl"

layout(push_constant) uniform Params {
    vec4 row0;  // screen → camera buffer, as in the vertex shader; w: exposures per axis (0 = f, viewfinder 2)
    vec4 row1;
} p;

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

void main() {
    const float fct = f.mod_halation[0].z;    // downscale f (modules/halation, pack_halation)
    const vec2 full = f.mod_halation[2].zw;  // size of the output image
    const vec2 base = (gl_FragCoord.xy - 0.5) * fct;
    // Photo: every pixel of the output image. Viewfinder: n × n points at the center of equally sized sub-blocks; the
    // linear filtering of the camera image roughly averages the neighbors there (approximation, preview only).
    const int n = p.row0.w > 0.5 ? int(p.row0.w + 0.5) : int(fct + 0.5);
    const float step = fct / float(n);
    float sum = 0.0;
    for (int j = 0; j < n; ++j) {
        for (int i = 0; i < n; ++i) {
            vec2 px = min(base + (vec2(i, j) + 0.5) * step, full - 0.5);
            vec2 st = px / full;
            vec2 q = vec2(dot(p.row0.xyz, vec3(st, 1.0)), dot(p.row1.xyz, vec3(st, 1.0)));
            sum += pow(10.0, chain_exposure(chain_scene(q, px, 1), q, px, 1).r);  // only the red layer is needed
        }
    }
    color = vec4(sum / float(n * n), 0.0, 0.0, 1.0);
}
