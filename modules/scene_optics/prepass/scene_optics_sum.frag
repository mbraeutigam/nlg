#version 450
// Light sources, one block whose kernels are all downscaled (bloom, docs/49 MOD-10): remainder of the light and the sum
// of the upscaled blurred levels in one pass, instead of a copy and one additive upscale pass per level. Same
// resampling as scene_optics_scale.frag (corner to corner, one bilinear tap per output pixel); the sum is formed in
// fp32 and written once (before: five fp16 blend steps). Tint and neutral share are linear, so they act on the sum.

layout(set = 0, binding = 0) uniform sampler2D src;     // scene light of the block (output size)
layout(set = 0, binding = 1) uniform sampler2D lv[5];   // blurred levels (downscaled)

layout(push_constant) uniform Params {
    vec4 copy;   // x factor, y share k of the mask, z threshold (Y), w 1 = remainder c − factor · m · c instead of factor · c
    vec4 gain;   // weights of the levels 0 … 3
    vec4 gain2;  // x weight of level 4, y number of levels (1 … 5)
    vec4 tint;   // rgb factor per channel (linear sRGB), w 1 = tint on
    vec4 white;  // xyz white of the scene light (XYZ, Y = 1), w neutral share (0 = off)
} p;

layout(location = 0) out vec4 color;

// sRGB (D65) ↔ XYZ, columns like film_common.glsl
const mat3 SRGB_TO_XYZ = mat3(0.4124, 0.2126, 0.0193, 0.3576, 0.7152, 0.1192, 0.1805, 0.0722, 0.9505);
const mat3 XYZ_TO_SRGB = mat3(3.2406, -0.9689, 0.0557, -1.5372, 1.8758, -0.2040, -0.4986, 0.0415, 1.0570);

void main() {
    const vec2 size = vec2(textureSize(src, 0));
    const vec2 s = gl_FragCoord.xy - 0.5;
    const vec3 c = textureLod(src, (s + 0.5) / size, 0.0).rgb;
    vec3 rest;
    if (p.copy.w > 0.5) {
        float m = 1.0;
        if (p.copy.y > 0.0) {
            float y = max(c.g, 1e-6);  // Y of the scene (XYZ)
            m = (1.0 - p.copy.y) + p.copy.y * max(y - p.copy.z, 0.0) / y;
        }
        rest = c - p.copy.x * m * c;
    } else {
        rest = p.copy.x * c;
    }
    const float g[5] = float[5](p.gain.x, p.gain.y, p.gain.z, p.gain.w, p.gain2.x);
    const int n = int(p.gain2.y);
    vec3 a = vec3(0.0);
    for (int k = 0; k < 5; ++k) {
        if (k >= n) break;
        const vec2 sz = vec2(textureSize(lv[k], 0));
        const vec2 q = s * (sz - 1.0) / max(size - 1.0, vec2(1.0));
        a += g[k] * textureLod(lv[k], (q + 0.5) / sz, 0.0).rgb;
    }
    if (p.white.w > 0.0) a = mix(a, a.y * p.white.xyz, p.white.w);
    if (p.tint.w > 0.5) a = SRGB_TO_XYZ * (p.tint.rgb * (XYZ_TO_SRGB * a));
    color = vec4(rest + a, 1.0);
}
