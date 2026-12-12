// Uniforms of the instant image transfer (modules/image_transfer/stage.glsl): [0] = (on = amount > 0, amount, bleed,
// contact threshold t = 1 − 0.6 · dropout). Same as modules/image_transfer/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_image_transfer(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float amount = std::clamp(s.image_transfer_amount, kMin_image_transfer_amount, kMax_image_transfer_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.image_transfer_bleed, kMin_image_transfer_bleed, kMax_image_transfer_bleed);
    v[0][3] = 1.0f - 0.6f * std::clamp(s.image_transfer_dropout, kMin_image_transfer_dropout, kMax_image_transfer_dropout);
}

}  // namespace nlg::preview
