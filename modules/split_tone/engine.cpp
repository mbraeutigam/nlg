// Uniforms of the split toning (modules/split_tone/stage.glsl), formerly split_lo/split_hi in the core
// (FilmPass::update): [0] = (on = shadows > 0 ∨ highlights > 0, 0, 0, 0); [1] = (factor − 1 per channel in the shadows,
// midpoint); [2] = (factor − 1 per channel in the highlights, 2 + e). Also with black-and-white paper.
#include <algorithm>
#include <array>
#include <cmath>

#include "film/film_pass.h"
#include "film/hue.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr float kSplitBalanceStops = 1.0f;  // split toning: balance 1 shifts the midpoint by 1 stop
constexpr float kSplitBalanceShift = 1.5f;  // up to here only shifting the midpoint (shadow share 80 … 20 %)
constexpr float kSplitBalanceMax = 2.5f;    // fully one color (shadow share 100 or 0 %)
}  // namespace

void pack_split_tone(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 3; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    if (!(s.split_shadow > 0.0f || s.split_high > 0.0f)) return;
    // Hue as a half-saturated color with brightness 1, factor − 1 times strength
    auto tone = [](float hue, float amount, float* out) {
        const std::array<float, 3> c = hue_rgb(hue);
        float t[3], y = 0.0f;
        const float wy[3] = {0.2126f, 0.7152f, 0.0722f};
        for (int i = 0; i < 3; ++i) t[i] = 0.5f + 0.5f * c[i], y += wy[i] * t[i];
        for (int i = 0; i < 3; ++i) out[i] = std::clamp(amount, 0.0f, 1.0f) * (t[i] / y - 1.0f);
    };
    v[0][0] = 1.0f;
    tone(s.split_shadow_hue, s.split_shadow, v[1]);
    tone(s.split_high_hue, s.split_high, v[2]);
    // Balance b (−2.5 … +2.5, shadow share 50 − 20·b %): up to |b| = 1.5 it shifts the midpoint, above that the
    // toning additionally turns into a uniform one (|b| = 2.5: fully shadow or highlight color)
    const float b = std::clamp(s.split_balance, -kSplitBalanceMax, kSplitBalanceMax);
    const float e = std::clamp((std::fabs(b) - kSplitBalanceShift) / (kSplitBalanceMax - kSplitBalanceShift), 0.0f, 1.0f);
    v[1][3] = -kSplitBalanceStops * std::clamp(b, -kSplitBalanceShift, kSplitBalanceShift);
    v[2][3] = 2.0f + (b < 0.0f ? -e : e);  // w − 2: transition to uniform
}

}  // namespace nlg::preview
