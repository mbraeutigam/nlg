// Uniforms of the film scanner (modules/scanner/stage.glsl):
// [0] = (on = amount > 0, streak amplitude A = 0.04 · streaks · amount, read noise s = 0.005 · shadow_noise · amount, 0);
// [1] = (crop frame_w, frame_h, 0, 0).
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_scanner(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.scanner_amount, kMin_scanner_amount, kMax_scanner_amount);
    if (!(amount > 0.0f)) return;
    const float streaks = std::clamp(s.scanner_streaks, kMin_scanner_streaks, kMax_scanner_streaks);
    const float noise = std::clamp(s.scanner_shadow_noise, kMin_scanner_shadow_noise, kMax_scanner_shadow_noise);
    v[0][0] = 1.0f;
    v[0][1] = 0.04f * streaks * amount;
    v[0][2] = 0.005f * noise * amount;
    v[1][0] = std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[1][1] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
}

}  // namespace nlg::preview
