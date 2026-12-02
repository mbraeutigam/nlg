#include "viewfinder/transform.h"

#include <algorithm>

namespace nlg::viewfinder {

std::array<float, 2> apply(const Affine& m, float s, float t) {
    return {m[0] * s + m[1] * t + m[2], m[3] * s + m[4] * t + m[5]};
}

Affine fill_transform(const Geometry& g) {
    const int rot = ((g.rotation_degrees % 360) + 360) % 360;
    const bool swap = rot == 90 || rot == 270;
    // Dimensions of the upright-rotated buffer image
    const float bw = static_cast<float>(swap ? g.buffer_height : g.buffer_width);
    const float bh = static_cast<float>(swap ? g.buffer_width : g.buffer_height);
    const float sw = static_cast<float>(std::max(g.screen_width, 1));
    const float sh = static_cast<float>(std::max(g.screen_height, 1));

    // Visible share of the rotated image: it covers the surface, the overhang is cut off centered.
    float fx = 1.0f, fy = 1.0f;
    if (bw * sh > bh * sw) {
        fx = (bh * sw) / (bw * sh);  // image wider than the surface
    } else {
        fy = (bw * sh) / (bh * sw);  // image taller than the surface
    }

    // Screen (s, t) → rotated image (a, b)
    float as = fx, ac = 0.5f - 0.5f * fx;  // a = as·s + ac
    const float bt = fy, bc = 0.5f - 0.5f * fy;  // b = bt·t + bc
    if (g.mirror) {
        as = -as;
        ac = 1.0f - ac;
    }

    // Rotated image (a, b) → buffer (u, v); clockwise rotation by rot
    // 0: (a, b)   90: (b, 1−a)   180: (1−a, 1−b)   270: (1−b, a)
    switch (rot) {
        case 90: return {0.0f, bt, bc, -as, 0.0f, 1.0f - ac};
        case 180: return {-as, 0.0f, 1.0f - ac, 0.0f, -bt, 1.0f - bc};
        case 270: return {0.0f, -bt, 1.0f - bc, as, 0.0f, ac};
        default: return {as, 0.0f, ac, 0.0f, bt, bc};
    }
}

}  // namespace nlg::viewfinder
