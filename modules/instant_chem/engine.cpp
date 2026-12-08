// Uniforms of the instant film chemistry (modules/instant_chem/stage.glsl):
// [0] = (on = amount > 0 or cast ≠ 0, amount, 0, 0); [1] = (gain r, g, b of the cast, 0); [2] = (crop frame_w, frame_h, 0, 0).
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_instant_chem(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 3; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.instant_chem_amount, kMin_instant_chem_amount, kMax_instant_chem_amount);
    const float cast = std::clamp(s.instant_chem_cast, kMin_instant_chem_cast, kMax_instant_chem_cast);
    if (!(amount > 0.0f || cast != 0.0f)) return;
    // Cast: cool (+) takes red and adds green and blue, warm (−) the reverse; luminance stays 1
    const float r = std::exp(-0.12f * cast), g = std::exp(0.02f * cast), b = std::exp(0.05f * cast);
    const float y = 0.2126f * r + 0.7152f * g + 0.0722f * b;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[1][0] = r / y;
    v[1][1] = g / y;
    v[1][2] = b / y;
    v[2][0] = std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[2][1] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
}

}  // namespace nlg::preview
