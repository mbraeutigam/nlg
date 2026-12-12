// Uniforms of the daguerreotype (modules/daguerreotype/stage.glsl): [0] = (on = amount > 0, amount, tarnish, 0),
// [1] = (frame_w, frame_h, 0, 0). Same as modules/daguerreotype/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_daguerreotype(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int k = 0; k < 2; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const float amount = std::clamp(s.daguerreotype_amount, kMin_daguerreotype_amount, kMax_daguerreotype_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.daguerreotype_tarnish, kMin_daguerreotype_tarnish, kMax_daguerreotype_tarnish);
    v[1][0] = std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[1][1] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
}

}  // namespace nlg::preview
