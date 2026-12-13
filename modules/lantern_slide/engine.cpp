// Uniforms of the glass lantern slide (modules/lantern_slide/stage.glsl): [0] = (on = amount > 0, amount, mask_mm,
// tape_mm), [1] = (crop frame_w, frame_h, corner, 0). Same as modules/lantern_slide/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_lantern_slide(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int k = 0; k < 2; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const float amount = std::clamp(s.lantern_slide_amount, kMin_lantern_slide_amount, kMax_lantern_slide_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.lantern_slide_mask_mm, kMin_lantern_slide_mask_mm, kMax_lantern_slide_mask_mm);
    v[0][3] = std::clamp(s.lantern_slide_tape_mm, kMin_lantern_slide_tape_mm, kMax_lantern_slide_tape_mm);
    v[1][0] = std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[1][1] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
    v[1][2] = std::clamp(s.lantern_slide_corner, kMin_lantern_slide_corner, kMax_lantern_slide_corner);
}

}  // namespace nlg::preview
