// Denoising of the raw stage (docs/04 §3): noise model from NoiseProfile, variance stabilization, opponent colors,
// à-trous wavelets with soft threshold, edge-guided for the color (rule 5a). Mirror image of lab/nlglab/sources/denoise.py; the rules are stated there.
#pragma once

#include <array>
#include <cstddef>
#include <functional>
#include <map>
#include <optional>
#include <vector>

namespace nlg::develop {

struct NoiseModel {
    std::array<double, 3> s{}, o{};  // variance = s · x + o per color
};

// Smallest O of a model without S: below it x / √O overflows float (NaN image). Estimates from the image are ≥ 1e-24.
constexpr double kMinOffset = 1e-30;
// Largest S and O of a profile: variance S · x + O above 1 (x linear 0 … 1) is no camera; values beyond float
// (e.g. 7e38 in a broken file) gave non-finite images (docs/49 RAW-19)
constexpr double kMaxNoise = 1.0;

// From NoiseProfile (51041); nullopt without a profile or with an unusable profile (not finite, negative, above
// kMaxNoise, S = 0 with O < kMinOffset).
std::optional<NoiseModel> noise_model(const std::map<int, std::vector<double>>& tags, const int pattern[2][2]);

// Work memory of denoise: three float planes (12 B/pixel) on top of the image. At most 768 MB, i.e. ≈ 67 MP:
// 12–50 MP camera photos pass, larger images are refused before an 8 GB phone runs out of memory.
constexpr size_t kDenoiseMaxBytes = size_t(768) << 20;
inline bool denoise_fits(int width, int height) {
    return width >= 0 && height >= 0 && size_t(width) * size_t(height) * 3 * sizeof(float) <= kDenoiseMaxBytes;
}

// Median of value(j) (j = y · w + x) over every q-th row and column, q from the sample size of the denoiser (at least
// 262144 values; q = 1 for small images). Like numpy.median on [::q, ::q] of the lab.
double median_sampled(int w, int h, const std::function<float(size_t)>& value);

// rgb: H × W × 3, linear, also negative (noise around black), in place; clipped at 0 afterwards.
// model = nullopt: estimate the noise from the image. neutral: neutral color (AsShotNeutral) for rule 5d, nullptr = without.
// Throws std::bad_alloc if !denoise_fits(width, height) (callers check denoise_fits first for an error message).
void denoise(std::vector<float>& rgb, int width, int height, const std::optional<NoiseModel>& model,
             const std::array<double, 3>* neutral = nullptr);

// Times of the last denoising of this thread in ms (measurement on the device).
struct DenoiseTimings {
    double setup = 0;      // buffers, noise model, night weight
    double forward = 0;    // stabilize and opponent colors
    double plane[3] = {};  // Y, C1, C2 (including copying the plane)
    double inverse = 0;    // back to RGB
    // Breakdown across all three planes
    double smooth = 0;     // pure smoothing (level 0, color levels)
    double measure = 0;    // noise measure (medians)
    double threshold = 0;  // thresholds (level 0, edge-guided color levels)
    double fused = 0;      // brightness from level 1: smoothing and threshold in one pass
};
DenoiseTimings& last_denoise_timings();

}  // namespace nlg::develop
