#version 450
#extension GL_GOOGLE_include_directive : require
// Bokeh in the viewfinder, step 0: downscale the scene light once to ¼ (mean over 4 × 4: four filtered reads, each
// averages a 2 × 2 field via bilinear filter), plus the position among the layers at the block center (the depth map, 518 px,
// is coarser than a block, a mean would bring nothing). The layers then read only this small image instead of the
// full scene light each (that previously cost about 33 ms, the bottleneck in the viewfinder).

#include "vfbokeh_common.glsl"

layout(set = 0, binding = 0) uniform sampler2D scene;      // scene light at output size
layout(set = 0, binding = 1) uniform sampler2D depth_tex;  // depth, position of the camera buffer, 1 = near

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;  // rgb mean scene light, a position among the layers

void main() {
    vec2 size = vec2(textureSize(scene, 0));
    vec2 centre = gl_FragCoord.xy * 4.0;  // center of the block in the output image
    vec3 c = vec3(0.0);
    for (int y = -1; y <= 1; y += 2)
        for (int x = -1; x <= 1; x += 2) c += textureLod(scene, (centre + vec2(x, y)) / size, 0.0).rgb;
    color = vec4(c * 0.25, layer_pos(textureLod(depth_tex, buffer_uv(centre, size), 0.0).r, centre, size));
}
