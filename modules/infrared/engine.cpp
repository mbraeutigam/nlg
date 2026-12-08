// Uniforms of the color infrared film (modules/infrared/stage.glsl): [0] = (on = amount > 0, amount, foliage, 0).
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_infrared(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float amount = std::clamp(s.infrared_amount, kMin_infrared_amount, kMax_infrared_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.infrared_foliage, kMin_infrared_foliage, kMax_infrared_foliage);
}

}  // namespace nlg::preview
