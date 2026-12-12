#version 450
#extension GL_GOOGLE_include_directive : require
// Multiple exposure (docs/13 §4.1): exposure H of a further partial exposure (own time for the
// reciprocity), added into the texture multi_exposure_sum. In the viewfinder the ghost image of the previous capture.
// Uses only the core (scene_xyz, expose_t with the hook exposure.model), no chains. The time of the further
// exposures is in the uniform of the module (mod_multi_exposure[0].z, modules/multi_exposure).
// Burst modes (docs/50 C1): per-frame weights after the uv mapping of the vertex shader. w.rgb = weight per layer,
// w.a > 0.5: time of the main exposure (f.recip.z) instead of the time of the multiple exposure. Multiple
// exposure: (1, 1, 1, 0).

#include "film_common.glsl"

layout(push_constant) uniform Params {
    layout(offset = 32) vec4 w;
} pick;

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

void main() {
    const float log_t = pick.w.a > 0.5 ? f.recip.z : f.mod_multi_exposure[0].z;
    color = vec4(pow(vec3(10.0), expose_t(scene_xyz(uv), gl_FragCoord.xy, log_t)) * pick.w.rgb, 1.0);
}
