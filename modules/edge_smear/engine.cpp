// Uniforms of the vaseline edge (modules/edge_smear/stage.glsl): [0] = (on = amount > 0, amount, clear, streak length
// in µm on the film), [1] = (cos, sin of the angle, frame_w, frame_h of the image crop), [2] = (loss of the tinted edge
// glass per channel of linear sRGB = 0.8 · colour · (1 − hue colour), 0). Same as modules/edge_smear/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_edge_smear(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 3; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.edge_smear_amount, kMin_edge_smear_amount, kMax_edge_smear_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.edge_smear_clear, kMin_edge_smear_clear, kMax_edge_smear_clear);
    v[0][3] = 1000.0f * std::clamp(s.edge_smear_length_mm, kMin_edge_smear_length_mm, kMax_edge_smear_length_mm);
    const float a = std::clamp(s.edge_smear_angle, kMin_edge_smear_angle, kMax_edge_smear_angle) * 3.14159265f / 180.0f;
    v[1][0] = std::cos(a);
    v[1][1] = std::sin(a);
    v[1][2] = std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[1][3] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
    // Hue colour (HSV with full saturation and value): clamp(|fract(h + (1, 2/3, 1/3)) · 6 − 3| − 1, 0, 1)
    const float color = std::clamp(s.edge_smear_color, kMin_edge_smear_color, kMax_edge_smear_color);
    const float h = std::clamp(s.edge_smear_hue, kMin_edge_smear_hue, kMax_edge_smear_hue) / 360.0f;
    const float off[3] = {1.0f, 2.0f / 3.0f, 1.0f / 3.0f};
    for (int c = 0; c < 3; ++c) {
        const float x = h + off[c];
        const float hue = std::clamp(std::fabs((x - std::floor(x)) * 6.0f - 3.0f) - 1.0f, 0.0f, 1.0f);
        v[2][c] = 0.8f * color * (1.0f - hue);
    }
}

}  // namespace nlg::preview
