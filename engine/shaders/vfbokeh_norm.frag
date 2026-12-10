#version 450
#extension GL_GOOGLE_include_directive : require
// Bokeh in the viewfinder, step 4 at full resolution: back (sum of the layers behind the focal plane), over it the
// sharp plane from the scene light, over it the front (over per channel, like the photo from back to front); finally divide by
// the share. Without share the scene light remains.

#include "vfbokeh_common.glsl"

layout(set = 0, binding = 0) uniform sampler2D back_c;
layout(set = 0, binding = 1) uniform sampler2D back_a;
layout(set = 0, binding = 2) uniform sampler2D front_c;
layout(set = 0, binding = 3) uniform sampler2D front_a;
layout(set = 0, binding = 4) uniform sampler2D scene;
layout(set = 0, binding = 5) uniform sampler2D depth_tex;

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

void main() {
    vec2 size = vec2(textureSize(scene, 0));
    vec2 px = gl_FragCoord.xy;
    vec3 s = texelFetch(scene, ivec2(px), 0).rgb;
    // The same location in the ¼ sums: p.lens.z output pixels per texel, as the passes that fill them (VF-09; with
    // px / size, a size that is not a multiple of 4 stretched the sums by up to 2 px at the right and bottom edge)
    vec2 q = px / (p.lens.z * vec2(textureSize(back_c, 0)));
    vec3 c = vec3(0.0), a = vec3(0.0);
    if (p.layer.z > 0.5) {
        c = textureLod(back_c, q, 0.0).rgb;
        a = textureLod(back_a, q, 0.0).rgb;
    }
    // Sharp plane: pixels whose nearest layer lies in p.layer.x … p.layer.y (hard assignment)
    float w = sharp_weight(textureLod(depth_tex, buffer_uv(px, size), 0.0).r, px, size);
    c = s * w + (1.0 - w) * c;
    a = vec3(w) + (1.0 - w) * a;
    if (p.layer.w > 0.5) {
        vec3 fc = textureLod(front_c, q, 0.0).rgb, fa = textureLod(front_a, q, 0.0).rgb;
        c = fc + (1.0 - fa) * c;
        a = fa + (1.0 - fa) * a;
    }
    color = vec4(mix(s, c / max(a, vec3(1e-4)), step(vec3(1e-4), a)), 1.0);
}
