#version 450
#extension GL_GOOGLE_include_directive : require
// Source shader of the prepass TileBlurPrepass of the module adjacency (configuration in adjacency.cpp).
// Adjacency effects, step 1: density at full resolution (with halation), as before the adjacency effects in the lab:
// chains up to chain_negative_develop, without negative.density.

#include "film_common.glsl"

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

void main() {
    vec2 px = global_px(gl_FragCoord.xy);
    vec2 p = film_uv(uv, px);
    color = vec4(chain_negative_develop(chain_logh(chain_scene(p, px, 3), p, px), px), 1.0);
}
