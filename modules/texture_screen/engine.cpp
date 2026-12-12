// Uniforms of the texture screen (modules/texture_screen/stage.glsl): [0] = (on = amount > 0, amount, kind 0 … 2,
// thread spacing in µm on the film). Same as modules/texture_screen/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_texture_screen(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 4; ++i) v[0][i] = 0.0f;
    const float amount = std::clamp(s.texture_screen_amount, kMin_texture_screen_amount, kMax_texture_screen_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.texture_screen_kind, kMin_texture_screen_kind, kMax_texture_screen_kind);
    v[0][3] = 1000.0f * std::clamp(s.texture_screen_pitch_mm, kMin_texture_screen_pitch_mm, kMax_texture_screen_pitch_mm);
}

}  // namespace nlg::preview
