#version 450
#extension GL_GOOGLE_include_directive : require
// Source: texture of the prepass (s0 or s1); body in scene_optics_scale.glsl
#define SO_DIRECT 0
#include "scene_optics_scale.glsl"
