// Hue (degrees) → fully saturated color in linear sRGB (HSV with S = V = 1), without normalization.
#pragma once

#include <array>
#include <cmath>

namespace nlg::preview {

inline std::array<float, 3> hue_rgb(float deg) {
    const float h = std::fmod(std::fmod(deg, 360.0f) + 360.0f, 360.0f) / 60.0f;
    const float x = 1.0f - std::fabs(std::fmod(h, 2.0f) - 1.0f);
    return h < 1 ? std::array<float, 3>{1, x, 0} : h < 2 ? std::array<float, 3>{x, 1, 0}
         : h < 3 ? std::array<float, 3>{0, 1, x} : h < 4 ? std::array<float, 3>{0, x, 1}
         : h < 5 ? std::array<float, 3>{x, 0, 1} : std::array<float, 3>{1, 0, x};
}

}  // namespace nlg::preview
