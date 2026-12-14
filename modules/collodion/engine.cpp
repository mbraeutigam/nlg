// Uniforms of the wet-plate collodion (modules/collodion/stage.glsl):
// [0] = (on = amount > 0, amount, ortho, edge); [1] = (crop frame_w, frame_h, factor of the longer
// exposure in low light, 0).
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"
#include "film/plate.h"

namespace nlg::preview {

void pack_collodion(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.collodion_amount, kMin_collodion_amount, kMax_collodion_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.collodion_ortho, kMin_collodion_ortho, kMax_collodion_ortho);
    v[0][3] = std::clamp(s.collodion_edge, kMin_collodion_edge, kMax_collodion_edge);
    v[1][0] = std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[1][1] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
    v[1][2] = plate_auto_exposure(s.collodion_auto_exposure, frame.inputs[kModule_collodion].v[kInput_collodion_dim_ev]);
}

}  // namespace nlg::preview
