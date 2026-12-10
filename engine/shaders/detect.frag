#version 450
// Image for the depth estimation (docs/49 VF-05): per pixel the box mean of 4 × 4 samples of the camera image over
// the cell of the pixel, in the encoded values (no linearisation; the model takes the image like a photo). One
// bilinear tap at a reduction of about 4 would alias fine structures.
layout(set = 0, binding = 0) uniform sampler2D camera;

layout(push_constant) uniform Params {
    vec4 row0, row1;  // uv mapping (viewfinder.vert)
    vec4 cell;        // xy: pixel size of the detect image in uv
} p;

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

void main() {
    vec3 s = vec3(0.0);
    for (int j = 0; j < 4; ++j)
        for (int i = 0; i < 4; ++i) {
            const vec2 o = (vec2(i, j) + 0.5) / 4.0 - 0.5;
            s += texture(camera, uv + o * p.cell.xy).rgb;
        }
    color = vec4(s / 16.0, 1.0);
}
