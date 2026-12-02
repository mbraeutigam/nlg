#version 450
#extension GL_GOOGLE_include_directive : require
// Sabattier on black-and-white paper (docs/13 §6.4), Mackie lines step 1: first image at full resolution, then
// adj_blur. Source shader of the prepass TileBlurPrepass of the module sabattier_paper (configuration in
// sabattier_paper.cpp): from the paper density of the whole chain (with adjacency effects, grain and dodge and burn;
// chain_film delivers the paper density D before print.paper, here multiplied by p), like
// modules/sabattier_paper/lab.py.

#include "film_common.glsl"

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

void main() {
    vec2 px = global_px(gl_FragCoord.xy);
    vec2 p = film_uv(uv, px);
    LensLight L = chain_scene(p, px, 3);
    // Black-and-white paper (branch out_kind as in film_out): paper density D, here p(τ) · D. Other output type: full
    // output without aging, as formerly film_color(…, true)
    vec3 c = chain_film(L, p, px, true);
    bool paper = f.out_kind.x > 2.5 && !(f.out_kind.x > 3.5);
    color = vec4(paper ? vec3(sabattier_paper_first(c.r)) : c, 1.0);
}
