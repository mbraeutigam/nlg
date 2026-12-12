// Uniforms of the filed negative carrier (modules/carrier_border/stage.glsl): [0] = (on = amount > 0, amount, border
// width in µm on the film, rough), [1] = (crop frame_w, frame_h, 0, 0). Same as modules/carrier_border/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_carrier_border(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int k = 0; k < 2; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const float amount = std::clamp(s.carrier_border_amount, kMin_carrier_border_amount, kMax_carrier_border_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = 1000.0f * std::clamp(s.carrier_border_width_mm, kMin_carrier_border_width_mm, kMax_carrier_border_width_mm);
    v[0][3] = std::clamp(s.carrier_border_rough, kMin_carrier_border_rough, kMax_carrier_border_rough);
    v[1][0] = std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[1][1] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
}

}  // namespace nlg::preview
