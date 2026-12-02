// ICC profiles (v4.3, matrix/TRC) for the output (docs/09 §5.1): sRGB and Display P3, computed from primaries and
// D65 white, adapted to D50 with Bradford for the PCS; tone curve like sRGB (parametric, type 3).
#pragma once

#include <array>
#include <cstdint>
#include <vector>

#include "util/mat3.h"

namespace nlg::develop {

enum class OutputSpace { Srgb = 0, DisplayP3 = 1 };

// Linear RGB of the space → XYZ (D65), from the primaries.
Mat3d rgb_to_xyz(OutputSpace space);

// Linear sRGB → linear RGB of the target space (same white point D65).
Mat3d srgb_to_space(OutputSpace space);

std::vector<uint8_t> icc_profile(OutputSpace space);

}  // namespace nlg::develop
