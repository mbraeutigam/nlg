// Uniforms of the coma (modules/coma/stage.glsl): [0] = (on = amount > 0, k = amount · length / 3, 0, 0). The comet at
// d (equal-length axes from the image center) is 3k|d| long, so in the corner it is amount · length half diagonals long
// whatever the aspect ratio.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_coma(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float amount = std::clamp(s.coma_amount, kMin_coma_amount, kMax_coma_amount);
    if (!(amount > 0.0f)) return;
    const float length = std::clamp(s.coma_length, kMin_coma_length, kMax_coma_length);
    v[0][0] = 1.0f;
    v[0][1] = amount * length / 3.0f;
}

}  // namespace nlg::preview
