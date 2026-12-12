// Uniforms of the photocopy (modules/photocopy/stage.glsl): [0] = (on = amount > 0, amount, contrast, streaks). Same as
// modules/photocopy/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_photocopy(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 4; ++i) v[0][i] = 0.0f;
    const float amount = std::clamp(s.photocopy_amount, kMin_photocopy_amount, kMax_photocopy_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.photocopy_contrast, kMin_photocopy_contrast, kMax_photocopy_contrast);
    v[0][3] = std::clamp(s.photocopy_streaks, kMin_photocopy_streaks, kMax_photocopy_streaks);
}

}  // namespace nlg::preview
