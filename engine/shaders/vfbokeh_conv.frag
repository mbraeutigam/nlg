#version 450
#extension GL_GOOGLE_include_directive : require
// Bokeh in the viewfinder, step 2: convolve the whole layer with the kernels of the lens (fixed kernel per layer and channel,
// no test per pixel pair). A separate kernel per channel (longitudinal chromatic aberration): color and share per channel into two targets.
// Kernels in a table (RGBA16F, rgb = kernel of red, green, blue, so one texel for all channels): column layer · n + j,
// row i. Zeros in the kernel of all channels are skipped. At the edge the edge pixel applies (clamp).

#include "vfbokeh_common.glsl"

layout(set = 0, binding = 0) uniform sampler2D src;   // layer, downscaled, premultiplied
layout(set = 0, binding = 1) uniform sampler2D kern;  // kernels

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;  // rgb color · share per channel
layout(location = 1) out vec4 alpha;  // rgb share per channel

void main() {
    ivec2 size = textureSize(src, 0);
    ivec2 xy = ivec2(gl_FragCoord.xy);
    // m: kernel size of this layer, centered in the cell of size n; outside it the cell is 0
    int n = int(p.layer.w), m = int(p.lens.x), h = n / 2, o = (n - m) / 2, l = int(p.layer.x);
    vec3 c = vec3(0.0), a = vec3(0.0);
    for (int i = o; i < o + m; ++i)
        for (int j = o; j < o + m; ++j) {
            vec3 k = texelFetch(kern, ivec2(l * n + j, i), 0).rgb;
            if (k == vec3(0.0)) continue;
            vec4 s = texelFetch(src, clamp(xy - ivec2(j - h, i - h), ivec2(0), size - 1), 0);
            c += k * s.rgb;
            a += k * s.a;
        }
    color = vec4(c, 1.0);
    alpha = vec4(a, 1.0);
}
