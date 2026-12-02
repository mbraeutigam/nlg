#version 450
#extension GL_GOOGLE_include_directive : require
// Multiple exposure (docs/13 §4.1): exposure H of a further partial exposure (own time for the
// reciprocity), added into the texture multi_exposure_sum. In the viewfinder the ghost image of the previous capture.
// Uses only the core (scene_xyz, expose_t with the hook exposure.model), no chains. The time of the further
// exposures is in the uniform of the module (mod_multi_exposure[0].z, modules/multi_exposure).

#include "film_common.glsl"

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

void main() {
    color = vec4(pow(vec3(10.0), expose_t(scene_xyz(uv), gl_FragCoord.xy, f.mod_multi_exposure[0].z)), 1.0);
}
