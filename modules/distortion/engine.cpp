// Uniforms of the radial distortion (modules/distortion/stage.glsl): [0] = (on = amount ≠ 0, k = 0.25 · amount, 0, 0).
// The fill scale depends on the aspect ratio of the scene image and is computed in the shader (lens_aspect()).
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_distortion(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float amount = std::clamp(s.distortion_amount, kMin_distortion_amount, kMax_distortion_amount);
    if (amount == 0.0f) return;
    v[0][0] = 1.0f;
    v[0][1] = 0.25f * amount;
}

}  // namespace nlg::preview
