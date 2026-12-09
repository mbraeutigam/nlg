// Uniforms of the anamorphic streak (modules/anamorphic/stage.glsl):
// [0] = (on = amount > 0, decay length L as a fraction of the image width, 0, 0);
// [1] = (tint in linear sRGB with brightness 1, times the share of the light 0.08 · amount, 0).
#include <algorithm>
#include <array>
#include <cmath>

#include "film/film_pass.h"
#include "film/hue.h"
#include "film/module.h"

namespace nlg::preview {

void pack_anamorphic(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.anamorphic_amount, kMin_anamorphic_amount, kMax_anamorphic_amount);
    if (!(amount > 0.0f)) return;
    const float sat = std::clamp(s.anamorphic_saturation, kMin_anamorphic_saturation, kMax_anamorphic_saturation);
    std::array<float, 3> c = hue_rgb(std::clamp(s.anamorphic_hue, kMin_anamorphic_hue, kMax_anamorphic_hue));
    const float y = std::max(0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2], 1e-3f);
    v[0][0] = 1.0f;
    v[0][1] = std::clamp(s.anamorphic_length, kMin_anamorphic_length, kMax_anamorphic_length);
    for (int i = 0; i < 3; ++i) v[1][i] = 0.08f * amount * (1.0f + sat * (c[i] / y - 1.0f));
}

}  // namespace nlg::preview
