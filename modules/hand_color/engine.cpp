// Uniforms of the hand colouring (modules/hand_color/stage.glsl): [0] = (on = amount > 0, amount, saturation,
// bleed in µm on the film). Same as modules/hand_color/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_hand_color(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 4; ++i) v[0][i] = 0.0f;
    const float amount = std::clamp(s.hand_color_amount, kMin_hand_color_amount, kMax_hand_color_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.hand_color_saturation, kMin_hand_color_saturation, kMax_hand_color_saturation);
    v[0][3] = 1000.0f * std::clamp(s.hand_color_bleed_mm, kMin_hand_color_bleed_mm, kMax_hand_color_bleed_mm);
}

}  // namespace nlg::preview
