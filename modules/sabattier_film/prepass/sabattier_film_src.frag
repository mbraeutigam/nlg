#version 450
#extension GL_GOOGLE_include_directive : require
// Sabattier on film (docs/13 §6.4), Mackie lines step 1: first image d₁τ at full resolution, then adj_blur.
// Source shader of the prepass TileBlurPrepass of the module sabattier_film (configuration in sabattier_film.cpp): from
// the developed density (with halation, before the hook negative.develop), like modules/sabattier_film/lab.py.

#include "film_common.glsl"

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

void main() {
    vec2 px = global_px(gl_FragCoord.xy);
    vec2 p = film_uv(uv, px);
    LensLight L = chain_scene(p, px, 3);
    color = vec4(sabattier_film_first(develop(chain_logh(L, p, px))), 1.0);
}
