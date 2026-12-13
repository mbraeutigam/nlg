// Uniform of the metal toning (modules/metal_toning/stage.glsl): [0] = (on = amount > 0, amount · (e − 1) for r, g, b).
// e = density of the compound per density of converted silver; kind 0 … 3 selects the toner, a fractional kind mixes
// the two neighbouring toners linearly. Same table as modules/metal_toning/lab.py (README).
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr int kMetalToners = 4;  // gold, gold over sepia, copper, green
constexpr float kMetalTonerDensity[kMetalToners][3] = {
    {1.234f, 1.035f, 0.932f}, {0.255f, 0.909f, 1.401f}, {0.502f, 0.957f, 1.177f}, {1.378f, 1.018f, 1.401f}};
}  // namespace

void pack_metal_toning(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 4; ++i) v[0][i] = 0.0f;
    const float amount = std::clamp(s.metal_toning_amount, kMin_metal_toning_amount, kMax_metal_toning_amount);
    if (!(amount > 0.0f)) return;
    const float kind = std::clamp(s.metal_toning_kind, kMin_metal_toning_kind, kMax_metal_toning_kind);
    const int a = std::min(static_cast<int>(kind), kMetalToners - 2);
    const float w = kind - static_cast<float>(a);
    v[0][0] = 1.0f;
    for (int i = 0; i < 3; ++i) {
        const float e = kMetalTonerDensity[a][i];
        v[0][i + 1] = amount * (e + (kMetalTonerDensity[a + 1][i] - e) * w - 1.0f);
    }
}

}  // namespace nlg::preview
