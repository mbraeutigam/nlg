#version 450
#extension GL_GOOGLE_include_directive : require
// Film preview (docs/08 §4, docs/12 M2/M4): one merged pass from the tables of the lab
// (lab/nlglab/preview.py, PreviewRenderer). Scene → A (model grid) → reciprocity → + halation → D (gradation
// with push uniforms) → grain → B → output (scan, projection, print copy or B&W paper); the chains chain_scene and
// chain_film (gen/module_hooks.glsl) call the core in film_common.glsl and the hooks of the modules.
// Adjacency effects via adjacency_src + adj_blur. Creative blocks (docs/13 §7): graduated filter,
// light sources (scene_optics_*), light leak, Sabattier with Mackie lines (sabattier_film_src, sabattier_paper_src),
// dodge and burn, toning (in paper_view). Not yet here: lab automatic mode.

#include "film_common.glsl"

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

void main() {
    vec2 px = global_px(gl_FragCoord.xy);
    vec2 p = film_uv(uv, px);
    LensLight L = chain_scene(p, px, 3);  // once per pixel: exposure and neutral reference of the strength
    vec3 outc = film_with_strength(chain_film(L, p, px, false), L, p, px);  // strength (docs/27)
    if (f.expo.w > 0.5) {
        // Viewfinder (8-bit UNORM swapchain): ordered dither of ±0.5/255 against bands in smooth areas (docs/49
        // VF-14); 4×4 Bayer matrix. The photo path writes linear fp16 and dithers on the CPU.
        const float bayer[16] = float[16](0.0, 8.0, 2.0, 10.0, 12.0, 4.0, 14.0, 6.0, 3.0, 11.0, 1.0, 9.0, 15.0, 7.0,
                                          13.0, 5.0);
        const ivec2 q = ivec2(gl_FragCoord.xy) & 3;
        color = vec4(linear_to_srgb(outc) + ((bayer[q.y * 4 + q.x] + 0.5) / 16.0 - 0.5) / 255.0, 1.0);
    } else {
        color = vec4(outc, 1.0);
    }
}
