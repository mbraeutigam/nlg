#version 450
#extension GL_GOOGLE_include_directive : require
// Source: the scene light itself, without the copy s0 (docs/49 MOD-02); body in scene_optics_sum.glsl
#define SO_DIRECT 1
#include "scene_optics_sum.glsl"
