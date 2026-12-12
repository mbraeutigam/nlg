// Uniforms of the radial distortion (modules/distortion/stage.glsl): [0] = (on = amount ≠ 0, k = 0.25 · amount, kind,
// th). kind 0 … 3 (rounded); th = |amount| · 80° in radians, the half-diagonal field angle of the scene for kind > 0
// (0 for kind 0, so the uniforms of kind 0 stay as before).
// The fill scale depends on the aspect ratio of the scene image and is computed in the shader (lens_aspect()).
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_distortion(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float amount = std::clamp(s.distortion_amount, kMin_distortion_amount, kMax_distortion_amount);
    if (amount == 0.0f) return;
    v[0][0] = 1.0f;
    v[0][1] = 0.25f * amount;
    const int kind = static_cast<int>(std::lround(std::clamp(s.distortion_kind, kMin_distortion_kind, kMax_distortion_kind)));
    if (kind == 0) return;
    v[0][2] = static_cast<float>(kind);
    v[0][3] = std::fabs(amount) * 80.0f * 3.14159265f / 180.0f;
}

}  // namespace nlg::preview
