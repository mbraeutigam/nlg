// Uniforms of the uneven development (modules/uneven_dev/stage.glsl):
// [0] = (on = mottle > 0 or surge > 0, mottle, surge, mottle size (µm));
// [1] = (crop frame_w, frame_h, 0, 0).
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_uneven_dev(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float mottle = std::clamp(s.uneven_dev_mottle, kMin_uneven_dev_mottle, kMax_uneven_dev_mottle);
    const float surge = std::clamp(s.uneven_dev_surge, kMin_uneven_dev_surge, kMax_uneven_dev_surge);
    if (!(mottle > 0.0f || surge > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = mottle;
    v[0][2] = surge;
    v[0][3] = 1000.0f * std::clamp(s.uneven_dev_scale_mm, kMin_uneven_dev_scale_mm, kMax_uneven_dev_scale_mm);
    v[1][0] = std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[1][1] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
}

}  // namespace nlg::preview
