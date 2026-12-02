#version 450
#extension GL_GOOGLE_include_directive : require
// Bokeh in the viewfinder, step 3: lay a convolved layer over what exists so far, per channel with its own share
// (over: new = layer + (1 − share) · previous), in the downscaled grid of the sums (¼, not at output size). Two
// sums: behind and in front of the focal plane; the sharp plane only comes between them in vfbokeh_norm at full resolution.
// Previous from the other intermediate image (alternating per layer; an image is not read and written at the same time); the
// first layer of a sum starts at 0. The convolved layer may be coarser (factor layer.y) and is read filtered.

#include "vfbokeh_common.glsl"

layout(set = 0, binding = 0) uniform sampler2D conv_c;  // convolved layer: color · share per channel
layout(set = 0, binding = 1) uniform sampler2D conv_a;  // convolved layer: share per channel
layout(set = 0, binding = 2) uniform sampler2D prev_c;  // previous: color per channel (premultiplied)
layout(set = 0, binding = 3) uniform sampler2D prev_a;  // previous: share per channel

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 out_c;
layout(location = 1) out vec4 out_a;

void main() {
    // Location in the output image (pixel center), then in the convolved layer (own factor)
    vec2 px = gl_FragCoord.xy * p.lens.z;
    vec2 s = (px / p.layer.y) / vec2(textureSize(conv_c, 0));
    vec3 c = textureLod(conv_c, s, 0.0).rgb, a = textureLod(conv_a, s, 0.0).rgb;
    if (p.lens.y < 0.5) {
        ivec2 xy = ivec2(gl_FragCoord.xy);
        c += (1.0 - a) * texelFetch(prev_c, xy, 0).rgb;
        a += (1.0 - a) * texelFetch(prev_a, xy, 0).rgb;
    }
    out_c = vec4(c, 1.0);
    out_a = vec4(a, 1.0);
}
