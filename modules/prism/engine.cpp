// Uniforms of the prism filter (modules/prism/stage.glsl):
// [0] = (on = amount > 0 and offset > 0, amount, edge 1 − 2 · coverage, dispersion);
// [1] = (offset · cos(angle), offset · sin(angle) as a fraction of the long side, crop frame_w, frame_h).
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_prism(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.prism_amount, kMin_prism_amount, kMax_prism_amount);
    const float offset = std::clamp(s.prism_offset, kMin_prism_offset, kMax_prism_offset);
    if (!(amount > 0.0f && offset > 0.0f)) return;
    const float a = std::clamp(s.prism_angle, kMin_prism_angle, kMax_prism_angle) * 3.14159265f / 180.0f;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = 1.0f - 2.0f * std::clamp(s.prism_coverage, kMin_prism_coverage, kMax_prism_coverage);
    v[0][3] = std::clamp(s.prism_dispersion, kMin_prism_dispersion, kMax_prism_dispersion);
    v[1][0] = offset * std::cos(a);
    v[1][1] = offset * std::sin(a);
    v[1][2] = std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[1][3] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
}

}  // namespace nlg::preview
