// Uniforms of the reticulation (modules/reticulation/stage.glsl):
// [0] = (on = amount > 0, amount, cell size (µm), 0).
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_reticulation(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float amount = std::clamp(s.reticulation_amount, kMin_reticulation_amount, kMax_reticulation_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.reticulation_cell_um, kMin_reticulation_cell_um, kMax_reticulation_cell_um);
}

}  // namespace nlg::preview
