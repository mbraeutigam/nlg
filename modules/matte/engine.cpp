// Uniforms of matte (modules/matte/stage.glsl), formerly matte.x in the core (FilmPass::update):
// [0] = (on = m > 0, m = 0.04 · clamp(amount, 0, 1), 0, 0).
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr float kMatteBlack = 0.04f;  // matte 1: black at 0.04 linear (sRGB ≈ 56/255)
}

void pack_matte(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float m = kMatteBlack * std::clamp(s.matte, 0.0f, 1.0f);
    if (!(m > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = m;
}

}  // namespace nlg::preview
