// Uniforms of the lith print (modules/lith/stage.glsl): [0] = (on = amount > 0, amount, contrast, warmth).
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_lith(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float amount = std::clamp(s.lith_amount, kMin_lith_amount, kMax_lith_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.lith_contrast, kMin_lith_contrast, kMax_lith_contrast);
    v[0][3] = std::clamp(s.lith_warmth, kMin_lith_warmth, kMax_lith_warmth);
}

}  // namespace nlg::preview
