// Uniforms of the two-color film (modules/two_color/stage.glsl): [0] = (on = amount > 0, amount,
// b = kTwoColorBalanceD · balance, 0). Same as modules/two_color/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr float kTwoColorBalanceD = 0.15f;  // density shift of each dye at balance ±1
}  // namespace

void pack_two_color(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 4; ++i) v[0][i] = 0.0f;
    const float amount = std::clamp(s.two_color_amount, kMin_two_color_amount, kMax_two_color_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = kTwoColorBalanceD * std::clamp(s.two_color_balance, kMin_two_color_balance, kMax_two_color_balance);
}

}  // namespace nlg::preview
