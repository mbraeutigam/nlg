#version 450
#extension GL_GOOGLE_include_directive : require
// Light sources (docs/13 §3.1), step 1: scene light (XYZ) at full output size, input of the blurs.
// Uses only the core (scene_xyz), no hooks and no chains.

#include "film_common.glsl"

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

// Prescaling f.mod_scene_optics[0].y (optics_prescale, modules/scene_optics): in the strongly brightened viewfinder
// the scene values lie so low that they would become subnormal in fp16 and be lost in the chain; the hook scene.source
// divides by it again when reading.
void main() { color = vec4(scene_xyz(uv) * f.mod_scene_optics[0].y, 1.0); }
