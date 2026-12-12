// Uniforms of the three-colour separation (modules/trichrome/stage.glsl): [0] = (on, amount, 0, 0). On only with amount
// > 0, the multiple exposure not selected and at least two further frames bound in multi_exposure.sum (the burst of the
// capture, burst_frame_weights). Same as modules/trichrome/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"
#include "film/tables.h"

namespace nlg::preview {

void pack_trichrome(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 4; ++i) v[0][i] = 0.0f;
    const float amount = std::clamp(s.trichrome_amount, kMin_trichrome_amount, kMax_trichrome_amount);
    if (!(amount > 0.0f)) return;
    if (frame.tables->modules[kModule_multi_exposure].selected) return;  // the texture holds a multiple exposure
    const int frames = static_cast<int>(frame.inputs[kModule_multi_exposure].v[kInput_multi_exposure_count]);
    if (!frame.textures[kModuleTex_multi_exposure_sum].bound || frames < 2) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
}

}  // namespace nlg::preview
