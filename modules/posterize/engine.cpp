// Uniforms of the tone separation (modules/posterize/stage.glsl): [0] = (on = amount > 0, amount, n = round(tones),
// σ = 0.06 + 0.2 · soft · L), [1] = (x0, dt = (x1 − x0) / n, L = density range / (n − 1), 0). Same as
// modules/posterize/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr float kPosterizeX0 = 0.15f;     // separations cut the density of the positive between x0 …
constexpr float kPosterizeX1 = 1.35f;     // … and x1 (middle grey at 0.74)
constexpr float kPosterizeRange = 1.8f;   // print density of the darkest tone
}  // namespace

void pack_posterize(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 2; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const float amount = std::clamp(s.posterize_amount, kMin_posterize_amount, kMax_posterize_amount);
    if (!(amount > 0.0f)) return;
    const int n = static_cast<int>(std::floor(std::clamp(s.posterize_tones, kMin_posterize_tones, kMax_posterize_tones) + 0.5f));
    const float soft = std::clamp(s.posterize_soft, kMin_posterize_soft, kMax_posterize_soft);
    const float level = kPosterizeRange / static_cast<float>(n - 1);
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = static_cast<float>(n);
    v[0][3] = 0.06f + 0.2f * soft * level;
    v[1][0] = kPosterizeX0;
    v[1][1] = (kPosterizeX1 - kPosterizeX0) / static_cast<float>(n);
    v[1][2] = level;
}

}  // namespace nlg::preview
