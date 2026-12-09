// Uniforms of the solarization (modules/solarization/stage.glsl): [0] = (on = amount > 0, amount, turnover t, 0).
// t = log10(0.18 · h_white) + threshold · log10 2: film middle grey without the exposure correction (core.ev), so
// overexposing moves more of the scene beyond the turnover.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_solarization(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float amount = std::clamp(s.solarization_amount, kMin_solarization_amount, kMax_solarization_amount);
    if (!(amount > 0.0f)) return;
    const float threshold =
        std::clamp(s.solarization_threshold, kMin_solarization_threshold, kMax_solarization_threshold);
    const double h_white = frame.tables ? std::max(static_cast<double>(frame.tables->h_white), 1e-12) : 1.0;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = static_cast<float>(std::log10(0.18 * h_white) + threshold * std::log10(2.0));
}

}  // namespace nlg::preview
