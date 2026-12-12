// Uniforms of the paper texture (modules/paper_texture/stage.glsl), formerly age2.yz in the core (FilmPass::update):
// [0] = (on = strength > 0, strength 0 … 1, texture size (µm), kind 0 … 3 rounded).
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_paper_texture(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float amount = std::clamp(s.paper_texture, 0.0f, 1.0f);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.texture_um, kMin_paper_texture_size_um, kMax_paper_texture_size_um);
    v[0][3] = static_cast<float>(std::lround(std::clamp(s.paper_texture_kind, kMin_paper_texture_kind, kMax_paper_texture_kind)));
}

}  // namespace nlg::preview
