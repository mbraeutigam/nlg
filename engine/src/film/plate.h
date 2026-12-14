#pragma once

// Early plates and papers with one emulsion (modules collodion and sequence kind 4): sensitivity weights and the longer
// exposure in low light. Like lab/nlglab/effects/plate.py; the weights as in shaders/film_common.glsl (PLATE_W_BLUE,
// PLATE_W_ORTHO).
#include <algorithm>
#include <array>
#include <cmath>

namespace nlg::preview {

using PlateWeights = std::array<double, 3>;  // on linear sRGB, sum 1
inline constexpr PlateWeights kPlateOrtho{0.02, 0.48, 0.50};

// ortho 0 (blue only) ... 1 (orthochromatic: blue and green)
inline PlateWeights plate_weights(float ortho) {
    constexpr PlateWeights kBlue{0.00, 0.12, 0.88};
    PlateWeights w{};
    for (size_t l = 0; l < 3; ++l) w[l] = kBlue[l] + (kPlateOrtho[l] - kBlue[l]) * ortho;
    return w;
}

constexpr double kDimStartEv = 1.5;  // missing light from which the exposure gets longer; warm daylight stays below
constexpr double kDimSlope = 1.25;
constexpr double kDimMaxEv = 1.7;  // longest exposure: the noise of a night photo stays believable

// Factor of the longer exposure (>= 1) for the control amount (0 ... 1) and the missing light dim in EV
inline float plate_auto_exposure(float amount, float dim) {
    if (!(amount > 0.0f) || !std::isfinite(dim)) return 1.0f;
    const double ev = std::clamp(kDimSlope * (double(dim) - kDimStartEv), 0.0, kDimMaxEv);
    return float(std::exp2(double(std::min(amount, 1.0f)) * ev));
}

}  // namespace nlg::preview
