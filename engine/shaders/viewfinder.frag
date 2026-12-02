#version 450
// Viewfinder M1: pass the camera image through. The sampler does the YCbCr→RGB conversion (VkSamplerYcbcrConversion).
// From M2 the film chain goes in here (docs/08 §4).
layout(set = 0, binding = 0) uniform sampler2D camera;

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

void main() {
    color = vec4(texture(camera, uv).rgb, 1.0);
}
