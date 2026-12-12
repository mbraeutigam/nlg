// Uniforms of the opalotype (modules/opalotype/stage.glsl): [0] = (on = amount > 0, amount, soft, spread in µm on the
// film). Same as modules/opalotype/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_opalotype(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 4; ++i) v[0][i] = 0.0f;
    const float amount = std::clamp(s.opalotype_amount, kMin_opalotype_amount, kMax_opalotype_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.opalotype_soft, kMin_opalotype_soft, kMax_opalotype_soft);
    v[0][3] = 1000.0f * std::clamp(s.opalotype_spread_mm, kMin_opalotype_spread_mm, kMax_opalotype_spread_mm);
}

}  // namespace nlg::preview
