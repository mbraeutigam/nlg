#version 450
// Viewfinder exposure meter (docs/22 §4): per grid cell the box mean of the linear luminance Y of the
// camera image (sRGB-encoded, like scene_xyz in film_common.glsl), from 4 × 4 samples.
layout(set = 0, binding = 0) uniform sampler2D camera;

layout(push_constant) uniform Params {
    vec4 row0, row1;  // uv mapping (viewfinder.vert)
    vec4 cell;        // xy: cell size in uv
} p;

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

vec3 srgb_to_linear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(0.04045, c));
}

void main() {
    vec3 s = vec3(0.0);
    for (int j = 0; j < 4; ++j)
        for (int i = 0; i < 4; ++i) {
            const vec2 o = (vec2(i, j) + 0.5) / 4.0 - 0.5;
            s += srgb_to_linear(texture(camera, uv + o * p.cell.xy).rgb);
        }
    s /= 16.0;
    // R: luminance (measurement); G, B, A: linear RGB of the cell for the camera calibration
    color = vec4(dot(s, vec3(0.2126, 0.7152, 0.0722)), s);
}
