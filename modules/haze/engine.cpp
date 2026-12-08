// Uniforms of the atmospheric haze (modules/haze/stage.glsl):
// [0] = (on = density > 0, horizon y_h in uv of the image crop, crop frame_h, 0);
// [1] = (airlight in linear sRGB: slightly blue white with Y = 0.18 · 2^airlight, 0);
// [2] = (β per channel = density · (550 / λ)^blue with λ = 610, 550, 465 nm, 0).
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_haze(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 3; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float density = std::clamp(s.haze_density, kMin_haze_density, kMax_haze_density);
    if (!(density > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = std::clamp(s.haze_horizon, kMin_haze_horizon, kMax_haze_horizon);
    v[0][2] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
    // Airlight: middle grey of the scene (Y 0.18 exposes the film to its middle grey at EV 0) times 2^airlight
    const float col[3] = {0.92f, 1.0f, 1.12f};
    const float y = 0.2126f * col[0] + 0.7152f * col[1] + 0.0722f * col[2];
    const float a = 0.18f * std::exp2(std::clamp(s.haze_airlight, kMin_haze_airlight, kMax_haze_airlight)) / y;
    const float k = std::clamp(s.haze_blue, kMin_haze_blue, kMax_haze_blue);
    const float lambda[3] = {610.0f, 550.0f, 465.0f};
    for (int c = 0; c < 3; ++c) {
        v[1][c] = a * col[c];
        v[2][c] = density * std::pow(550.0f / lambda[c], k);
    }
}

}  // namespace nlg::preview
