#version 450
#extension GL_GOOGLE_include_directive : require
// Halation, steps 2 and 3: halo = 0.6 · G(σ/2) + 0.4 · G(σ) (mix of two Gaussian kernels, as in the lab).
// Pass 1 (horizontal): R → (R with σ₁, R with σ₂). Pass 2 (vertical): (R σ₁, G σ₂) → 0.6 R + 0.4 G.
// Kernel like scipy.ndimage.gaussian_filter: radius ⌊4σ + 0.5⌋, edge repeated; σ < 0.15 without blur.

layout(set = 0, binding = 0) uniform sampler2D src;

layout(push_constant) uniform Params {
    vec4 dir_sigma;  // xy direction (1,0) or (0,1); z σ₁; w σ₂ (in pixels of the small image)
    vec4 mode;       // x 0 = pass 1, 1 = pass 2
} p;

layout(location = 0) out vec4 color;

#include "gauss_blur.glsl"

float blur(int channel, float sigma) { return gauss_blur(src, ivec2(p.dir_sigma.xy), channel, sigma); }

void main() {
    if (p.mode.x < 0.5) {
        color = vec4(blur(0, p.dir_sigma.z), blur(0, p.dir_sigma.w), 0.0, 1.0);
    } else {
        color = vec4(0.6 * blur(0, p.dir_sigma.z) + 0.4 * blur(1, p.dir_sigma.w), 0.0, 0.0, 1.0);
    }
}
