// Uniforms of the spirit duplicator copy (modules/spirit_copy/stage.glsl): [0] = (on = amount > 0, amount, run, fade).
// Same as modules/spirit_copy/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_spirit_copy(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 4; ++i) v[0][i] = 0.0f;
    const float amount = std::clamp(s.spirit_copy_amount, kMin_spirit_copy_amount, kMax_spirit_copy_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.spirit_copy_run, kMin_spirit_copy_run, kMax_spirit_copy_run);
    v[0][3] = std::clamp(s.spirit_copy_fade, kMin_spirit_copy_fade, kMax_spirit_copy_fade);
}

}  // namespace nlg::preview
