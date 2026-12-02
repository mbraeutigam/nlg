#version 450
// Bokeh in the viewfinder: halve the layer (mean of 2 × 2, one filtered read). Chain from ¼ up to
// the factor 4 · 2^k of the layer (more strongly blurred layers coarser, so that the kernel stays small); this way no
// image point averages many pixels at once (bad for the GPU).

layout(set = 0, binding = 0) uniform sampler2D src;

layout(location = 0) out vec4 color;

void main() { color = textureLod(src, gl_FragCoord.xy * 2.0 / vec2(textureSize(src, 0)), 0.0); }
