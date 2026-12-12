// Uniforms of the mordançage (modules/mordancage/stage.glsl): [0] = (on = amount > 0, amount, density x0 from which the
// gelatin lifts = 1.3 − 1.1 · lift, drift in µm on the film), [1] = (veil size in µm, 0, 0, 0). Same as
// modules/mordancage/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_mordancage(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.mordancage_amount, kMin_mordancage_amount, kMax_mordancage_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = 1.3f - 1.1f * std::clamp(s.mordancage_lift, kMin_mordancage_lift, kMax_mordancage_lift);
    v[0][3] = 1000.0f * std::clamp(s.mordancage_shift_mm, kMin_mordancage_shift_mm, kMax_mordancage_shift_mm);
    v[1][0] = 1000.0f * std::clamp(s.mordancage_veil_mm, kMin_mordancage_veil_mm, kMax_mordancage_veil_mm);
}

}  // namespace nlg::preview
