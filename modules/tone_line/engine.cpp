// Uniforms of the tone line (modules/tone_line/stage.glsl): [0] = (on = amount > 0, amount, line width in µm on the
// film, threshold in EV), [1] = (paper white = white of the scene light with Y = 1, 0). Same as
// modules/tone_line/lab.py.
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"
#include "film/tables.h"

namespace nlg::preview {

void pack_tone_line(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.tone_line_amount, kMin_tone_line_amount, kMax_tone_line_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = 1000.0f * std::clamp(s.tone_line_width_mm, kMin_tone_line_width_mm, kMax_tone_line_width_mm);
    v[0][3] = std::clamp(s.tone_line_threshold, kMin_tone_line_threshold, kMax_tone_line_threshold);
    // White of the scene light as in haze: from the pack; D65 for the viewfinder (camera image already balanced) and
    // without a pack
    const bool d65 = frame.camera_input || !frame.tables;
    const float wy = d65 ? 1.0f : std::max(frame.tables->scene_white_xyz[1], 1e-6f);
    v[1][0] = d65 ? 0.95047f : frame.tables->scene_white_xyz[0] / wy;
    v[1][1] = 1.0f;
    v[1][2] = d65 ? 1.08883f : frame.tables->scene_white_xyz[2] / wy;
}

}  // namespace nlg::preview
