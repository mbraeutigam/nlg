// Uniforms of the dye transfer (modules/dye_transfer/stage.glsl): [0] = (on = amount > 0, amount, contrast,
// saturation). Same as modules/dye_transfer/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_dye_transfer(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float amount = std::clamp(s.dye_transfer_amount, kMin_dye_transfer_amount, kMax_dye_transfer_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.dye_transfer_contrast, kMin_dye_transfer_contrast, kMax_dye_transfer_contrast);
    v[0][3] = std::clamp(s.dye_transfer_saturation, kMin_dye_transfer_saturation, kMax_dye_transfer_saturation);
}

}  // namespace nlg::preview
