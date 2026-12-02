// Image geometry of the viewfinder: screen coordinates (0…1, top left) → coordinates in the camera buffer.
// Pure computation, without Vulkan; tested in tests/test_viewfinder.cpp.
#pragma once

#include <array>

namespace nlg::viewfinder {

// Affine mapping u = m[0]·s + m[1]·t + m[2], v = m[3]·s + m[4]·t + m[5].
using Affine = std::array<float, 6>;

struct Geometry {
    int buffer_width = 0;    // camera buffer, sensor orientation
    int buffer_height = 0;
    int screen_width = 0;    // output surface
    int screen_height = 0;
    int rotation_degrees = 0;  // clockwise rotation that makes the buffer image upright (0/90/180/270)
    bool mirror = false;       // front camera: mirror horizontally (after the rotation)
};

// Fills the surface (cropped centered, no margin), aspect ratio is preserved.
Affine fill_transform(const Geometry& g);

// Applies the mapping (for tests and statistics).
std::array<float, 2> apply(const Affine& m, float s, float t);

}  // namespace nlg::viewfinder
