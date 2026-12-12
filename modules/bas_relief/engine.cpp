// Uniforms of the bas-relief (modules/bas_relief/stage.glsl): [0] = (on = amount > 0, w = amount, shift in µm on the
// film along (cos, sin) of the angle). Same as modules/bas_relief/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_bas_relief(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 4; ++i) v[0][i] = 0.0f;
    const float amount = std::clamp(s.bas_relief_amount, kMin_bas_relief_amount, kMax_bas_relief_amount);
    if (!(amount > 0.0f)) return;
    const float um = 1000.0f * std::clamp(s.bas_relief_shift_mm, kMin_bas_relief_shift_mm, kMax_bas_relief_shift_mm);
    const float a = std::clamp(s.bas_relief_angle, kMin_bas_relief_angle, kMax_bas_relief_angle) * 3.14159265f / 180.0f;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = um * std::cos(a);
    v[0][3] = um * std::sin(a);
}

}  // namespace nlg::preview
