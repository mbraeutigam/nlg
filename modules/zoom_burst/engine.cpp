// Uniforms of the zoom burst (modules/zoom_burst/stage.glsl):
// [0] = (on = amount > 0, k = amount, center in uv of the scene image from the center in the image crop);
// [1] = (dolly 0 … 1, protect 0 … 0.9 (0 = off), half extent of the image crop in uv of the scene image).
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_zoom_burst(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.zoom_burst_amount, kMin_zoom_burst_amount, kMax_zoom_burst_amount);
    if (!(amount > 0.0f)) return;
    const float cx = std::clamp(s.zoom_burst_center_x, kMin_zoom_burst_center_x, kMax_zoom_burst_center_x);
    const float cy = std::clamp(s.zoom_burst_center_y, kMin_zoom_burst_center_y, kMax_zoom_burst_center_y);
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = 0.5f + (cx - 0.5f) * std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[0][3] = 0.5f + (cy - 0.5f) * std::clamp(frame.frame_h, 1e-3f, 1.0f);
    v[1][0] = std::clamp(s.zoom_burst_dolly, kMin_zoom_burst_dolly, kMax_zoom_burst_dolly);
    v[1][1] = std::clamp(s.zoom_burst_protect, kMin_zoom_burst_protect, kMax_zoom_burst_protect);
    v[1][2] = 0.5f * std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[1][3] = 0.5f * std::clamp(frame.frame_h, 1e-3f, 1.0f);
}

}  // namespace nlg::preview
