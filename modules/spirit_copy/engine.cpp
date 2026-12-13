// Uniforms of the spirit duplicator copy (modules/spirit_copy/stage.glsl): [0] = (on = amount > 0, amount, run, fade),
// [1] = (cx, cy, c, 0): position along the sheet v = cx · px.x / width + cy · px.y / height + c from the EXIF
// orientation (input spirit_copy.orientation), over the whole image. Same as modules/spirit_copy/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_spirit_copy(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.spirit_copy_amount, kMin_spirit_copy_amount, kMax_spirit_copy_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.spirit_copy_run, kMin_spirit_copy_run, kMax_spirit_copy_run);
    v[0][3] = std::clamp(s.spirit_copy_fade, kMin_spirit_copy_fade, kMax_spirit_copy_fade);
    ModuleFrame whole = frame;  // the sheet is the whole image, not the crop of the viewfinder
    whole.frame_w = whole.frame_h = 1.0f;
    up_axis(whole, static_cast<int>(std::lround(frame.inputs[kModule_spirit_copy].v[kInput_spirit_copy_orientation])), v[1]);
    // up_axis is meant for the scene image, the shader uses the position in the output image: turned in the viewfinder
    const auto& m = frame.out_to_in;
    const float cx = v[1][0], cy = v[1][1];
    v[1][0] = cx * m[0] + cy * m[3];
    v[1][1] = cx * m[1] + cy * m[4];
    v[1][2] += cx * m[2] + cy * m[5];
}

}  // namespace nlg::preview
