#version 450
// Viewfinder M1: one triangle over the whole area; screen coordinates → camera buffer via an affine mapping.
layout(push_constant) uniform Params {
    vec4 row0;  // u = row0.x·s + row0.y·t + row0.z
    vec4 row1;  // v = row1.x·s + row1.y·t + row1.z
} p;

layout(location = 0) out vec2 uv;

void main() {
    vec2 st = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2);  // (0,0) (2,0) (0,2)
    uv = vec2(dot(p.row0.xyz, vec3(st, 1.0)), dot(p.row1.xyz, vec3(st, 1.0)));
    gl_Position = vec4(st * 2.0 - 1.0, 0.0, 1.0);  // Vulkan: y = −1 at the top
}
