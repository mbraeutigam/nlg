#version 450
#extension GL_GOOGLE_include_directive : require
// Adjacency effects, steps 2 and 3: Gaussian per layer with its own σ (horizontal, then vertical).
// Kernel like scipy.ndimage.gaussian_filter: radius ⌊4σ + 0.5⌋, edge repeated; σ < 0.15 without blurring.

layout(set = 0, binding = 0) uniform sampler2D src;

layout(push_constant) uniform Params {
    vec4 dir_sigma;  // xy direction, z σ red, w σ green
    vec4 sigma_b;    // x σ blue, y factor (if z > 0.5; for adding up with the light sources)
} p;

layout(location = 0) out vec4 color;

#include "gauss_blur.glsl"

float blur(int channel, float sigma) { return gauss_blur(src, ivec2(p.dir_sigma.xy), channel, sigma); }

// Same σ in all layers (light sources, diffusion, bloom): one loop for all three. Taps k and k + 1 share one
// bilinear fetch at k + w(k+1) / (w(k) + w(k+1)) (docs/49 FILM-04): half the fetches, equal to blur() up to the
// filter precision of the GPU. Needs a linear sampler (tile_blur_prepass.cpp, scene_optics.cpp).
vec3 blur3(float sigma) {
    ivec2 c = ivec2(gl_FragCoord.xy);
    if (sigma < 0.15) return texelFetch(src, c, 0).rgb;
    vec2 size = vec2(textureSize(src, 0));
    int radius = int(4.0 * sigma + 0.5);
    vec2 d = p.dir_sigma.xy / size;
    vec2 pc = (vec2(c) + 0.5) / size;
    vec3 sum = texelFetch(src, c, 0).rgb;
    float wsum = 1.0;
    for (int k = 1; k <= radius; k += 2) {
        float wa = exp(-0.5 * float(k * k) / (sigma * sigma));
        float wb = k < radius ? exp(-0.5 * float((k + 1) * (k + 1)) / (sigma * sigma)) : 0.0;
        float wab = wa + wb;
        vec2 o = d * (float(k) + wb / wab);
        sum += wab * (texture(src, pc + o).rgb + texture(src, pc - o).rgb);
        wsum += 2.0 * wab;
    }
    return sum / wsum;
}

void main() {
    float g = p.sigma_b.z > 0.5 ? p.sigma_b.y : 1.0;
    vec3 v = p.dir_sigma.z == p.dir_sigma.w && p.dir_sigma.z == p.sigma_b.x
             ? blur3(p.dir_sigma.z)
             : vec3(blur(0, p.dir_sigma.z), blur(1, p.dir_sigma.w), blur(2, p.sigma_b.x));
    color = vec4(g * v, 1.0);
}
