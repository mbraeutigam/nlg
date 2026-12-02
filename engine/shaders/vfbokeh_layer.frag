#version 450
#extension GL_GOOGLE_include_directive : require
// Bokeh in the viewfinder, step 1: one depth layer at ¼, premultiplied (color · share, share). Share hard from the
// position among the layers (1 for the nearest layer, otherwise 0; docs/39 §17.6), from the downscaled image of vfbokeh_prep: no access to
// scene light or depth at full size, one texel per pixel.

#include "vfbokeh_common.glsl"

layout(set = 0, binding = 0) uniform sampler2D prep;  // rgb scene light, a position among the layers (¼)

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

void main() {
    vec4 s = texelFetch(prep, ivec2(gl_FragCoord.xy), 0);
    float w = floor(s.a + 0.5) == p.layer.x ? 1.0 : 0.0;
    color = vec4(s.rgb * w, w);
}
