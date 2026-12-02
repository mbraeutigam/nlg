// Uniforms of the misregistration (modules/misregister/stage.glsl):
// [0] = (on, 0, 0, 0), on = one of the four offsets ≠ 0; [1] = (red x, red y, blue x, blue y) as a fraction of the long
// side (36 mm).
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_misregister(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    v[1][0] = std::clamp(s.misreg_r_x_um, kMin_misregister_r_x_um, kMax_misregister_r_x_um) / 36000.0f;
    v[1][1] = std::clamp(s.misreg_r_y_um, kMin_misregister_r_y_um, kMax_misregister_r_y_um) / 36000.0f;
    v[1][2] = std::clamp(s.misreg_b_x_um, kMin_misregister_b_x_um, kMax_misregister_b_x_um) / 36000.0f;
    v[1][3] = std::clamp(s.misreg_b_y_um, kMin_misregister_b_y_um, kMax_misregister_b_y_um) / 36000.0f;
    const bool on = v[1][0] != 0.0f || v[1][1] != 0.0f || v[1][2] != 0.0f || v[1][3] != 0.0f;
    v[0][0] = on ? 1.0f : 0.0f;
    v[0][1] = v[0][2] = v[0][3] = 0.0f;
}

}  // namespace nlg::preview
