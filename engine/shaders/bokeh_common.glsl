// Shared part of the bokeh kernels (engine/src/develop/bokeh_gpu.cpp), mirror of bokeh.cpp render()/layer().
// Full resolution: img (RGB as float16, 2 words), pos (position in the layers), acc (color and coverage per channel as
// float16, 3 words). Downscaled grid of the layer (sw × sh): sm (RGB + coverage as float16, 2 words), flags
// (bit 0 further forward, bit 1 to be filled in), den/tmp (Gaussian, distances), outb (convolved color and coverage per channel as
// float16, 3 words).
layout(std430, binding = 0) buffer Img { uint img[]; };
layout(std430, binding = 1) buffer Pos { float pos[]; };
layout(std430, binding = 2) buffer Acc { uint acc[]; };
layout(std430, binding = 3) buffer Small { uint sm[]; };
layout(std430, binding = 4) buffer Flags { uint flags[]; };
layout(std430, binding = 5) buffer Den { float den[]; };
layout(std430, binding = 6) buffer Tmp { float tmp[]; };
layout(std430, binding = 7) buffer Out { uint outb[]; };
// Kernels from channel · KSTRIDE (at most 35 × 35: radius up to 16 plus margin), Gaussian weights from GAUSS_AT; the same numbers
// are in bokeh_gpu.cpp
layout(std430, binding = 8) buffer Prm { float prm[]; };
const int KSTRIDE = 1280, GAUSS_AT = 3840;

layout(push_constant) uniform P {
    int W, H;            // full resolution
    int x0, y0, x1, y1;  // rectangle of the layer at full resolution
    int f, sw, sh;       // downscale factor and grid of the layer
    int layer, ch, ksize, gr, plane;  // layer, (free), kernel size, Gaussian radius, Gaussian plane (0–2 color, 3 coverage)
    float rsq;           // (radius + 1)² for the fill strip
    int ident;           // bit ch set: channel ch stays unconvolved (circle of confusion under 0.5 px)
    int gy;              // first workgroup row of this dispatch (bands, docs/38 §13); 0 = whole dispatch
} p;

// Workgroup row and invocation row in the whole dispatch (with bands the dispatch covers only rows from p.gy on)
int wg_y() { return int(gl_WorkGroupID.y) + p.gy; }
int gid_y() { return int(gl_GlobalInvocationID.y) + 16 * p.gy; }

// Hard assignment (like lab layer_mask): entirely to the nearest layer, no soft transition (docs/39 §17.6)
float alpha_at(uint i) { return floor(pos[i] + 0.5) == float(p.layer) ? 1.0 : 0.0; }

vec3 img_rgb(uint i) {
    vec2 a = unpackHalf2x16(img[2u * i]), b = unpackHalf2x16(img[2u * i + 1u]);
    return vec3(a.x, a.y, b.x);
}

vec4 small_px(uint i) {
    vec2 a = unpackHalf2x16(sm[2u * i]), b = unpackHalf2x16(sm[2u * i + 1u]);
    return vec4(a.x, a.y, b.x, b.y);
}

void set_small(uint i, vec4 v) {
    sm[2u * i] = packHalf2x16(v.xy);
    sm[2u * i + 1u] = packHalf2x16(v.zw);
}

float small_plane(uint i, int plane) { return small_px(i)[plane]; }
