// Uniforms of the chromolithograph (modules/chromo_litho/stage.glsl): [0] = (on = amount > 0, amount, stones per ink
// rounded to 1 … 4, saturation). Same as modules/chromo_litho/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_chromo_litho(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float amount = std::clamp(s.chromo_litho_amount, kMin_chromo_litho_amount, kMax_chromo_litho_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::floor(std::clamp(s.chromo_litho_tones, kMin_chromo_litho_tones, kMax_chromo_litho_tones) + 0.5f);
    v[0][3] = std::clamp(s.chromo_litho_saturation, kMin_chromo_litho_saturation, kMax_chromo_litho_saturation);
}

}  // namespace nlg::preview
