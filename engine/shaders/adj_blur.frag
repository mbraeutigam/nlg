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

// Same σ in all layers (light sources, diffusion, bloom): one loop for all three, same weights and
// order as blur() per layer, so the same result with a third of the samples
vec3 blur3(float sigma) {
    ivec2 c = ivec2(gl_FragCoord.xy);
    if (sigma < 0.15) return texelFetch(src, c, 0).rgb;
    ivec2 size = textureSize(src, 0);
    int radius = int(4.0 * sigma + 0.5);
    ivec2 d = ivec2(p.dir_sigma.xy);
    vec3 sum = vec3(0.0);
    float wsum = 0.0;
    for (int k = -radius; k <= radius; ++k) {
        float w = exp(-0.5 * float(k * k) / (sigma * sigma));
        sum += w * texelFetch(src, clamp(c + d * k, ivec2(0), size - 1), 0).rgb;
        wsum += w;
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
