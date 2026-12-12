// Uniforms of the Autochrome plate (modules/autochrome/stage.glsl): [0] = (on = amount > 0, amount, grain_um, kind);
// kind 0 … 2 rounded (0 random grains, 1 line screen, 2 grid screen).
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_autochrome(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float amount = std::clamp(s.autochrome_amount, kMin_autochrome_amount, kMax_autochrome_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.autochrome_grain_um, kMin_autochrome_grain_um, kMax_autochrome_grain_um);
    v[0][3] = static_cast<float>(std::lround(std::clamp(s.autochrome_kind, kMin_autochrome_kind, kMax_autochrome_kind)));
}

}  // namespace nlg::preview
